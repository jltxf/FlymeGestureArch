package com.flyme.gesturearch

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object ShizukuBridge {
    private const val REQ_CODE = 20261
    private var initialized = false
    private var permissionListener: Shizuku.OnRequestPermissionResultListener? = null
    @Volatile var binderReady = false
        private set

    fun init() {
        if (initialized) return
        initialized = true
        Shizuku.addBinderReceivedListenerSticky {
            binderReady = true
            EventHub.log("Shizuku", "INFO", "已收到 Shizuku Binder")
        }
        Shizuku.addBinderDeadListener {
            binderReady = false
            EventHub.log("Shizuku", "WARN", "Shizuku 服务已断开")
        }
    }

    fun isBinderAlive(): Boolean = runCatching {
        Shizuku.pingBinder() && !Shizuku.isPreV11()
    }.getOrDefault(false)

    fun isPermissionGranted(): Boolean = runCatching {
        isBinderAlive() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun hasShizukuReady(): Boolean = binderReady && isPermissionGranted()

    fun requestPermission(@Suppress("UNUSED_PARAMETER") activity: Activity) {
        if (!isBinderAlive()) {
            EventHub.log("Shizuku", "WARN", "未检测到 Shizuku 服务，请先启动 Shizuku Manager（root 或无线调试授权）")
            return
        }
        if (isPermissionGranted()) {
            EventHub.log("Shizuku", "INFO", "Shizuku 权限已授予")
            return
        }
        val listener = permissionListener ?: Shizuku.OnRequestPermissionResultListener { code, result ->
            val granted = result == PackageManager.PERMISSION_GRANTED
            EventHub.log("Shizuku", if (granted) "INFO" else "WARN",
                "Shizuku 授权请求($code)结果：${if (granted) "已允许" else "被拒绝"}")
        }.also {
            permissionListener = it
            Shizuku.addRequestPermissionResultListener(it)
        }
        @Suppress("UNUSED_VARIABLE") val unused = listener
        runCatching { Shizuku.requestPermission(REQ_CODE) }
            .onFailure { EventHub.log("Shizuku", "ERROR", "请求权限失败：${it.message}") }
    }

    /** 通过 Shizuku 以 shell 身份创建进程（无需 root） */
    fun newProcess(command: Array<String>): IRemoteProcess? {
        return try {
            if (!isPermissionGranted()) return null
            val binder = Shizuku.getBinder() ?: return null
            val service = IShizukuService.Stub.asInterface(binder)
            service.newProcess(
                command,
                arrayOf("PATH=/system/bin:/system/xbin:/vendor/bin"),
                "/"
            )
        } catch (e: Throwable) {
            // 授权状态切换瞬间、Shizuku 服务重启或 binder 断开时可能抛异常，
            // 不能让它在主线程/后台线程里直接终止进程
            EventHub.log("Shizuku", "WARN", "创建 shell 进程失败：${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String)

    fun execShell(command: String, timeoutMs: Long = 6_000L): ShellResult {
        val proc = newProcess(arrayOf("/system/bin/sh", "-c", command))
            ?: return ShellResult(-1, "", "Shizuku 未授权")
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val latch = CountDownLatch(1)
        val outThread = Thread { copy(readPfd(proc.getInputStream()), out); latch.countDown() }.apply { isDaemon = true; start() }
        val errThread = Thread { copy(readPfd(proc.getErrorStream()), err) }.apply { isDaemon = true; start() }
        return try {
            val finished = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) runCatching { proc.destroy() }
            outThread.join(1_000)
            errThread.join(1_000)
            val code = when {
                !finished -> -2
                else -> runCatching {
                    // stdout 先于进程回收到达 EOF，此时 exitValue() 可能抛 IllegalThreadStateException，
                    // 会把已成功执行的 input keyevent 等命令误判成 exit=-1；改用 waitFor() 取真实退出码
                    if (proc.alive()) proc.waitFor() else proc.exitValue()
                }.getOrElse {
                    runCatching {
                        Thread.sleep(30)
                        proc.waitFor()
                    }.getOrDefault(-1)
                }
            }
            ShellResult(code, out.toString("UTF-8").trim(), err.toString("UTF-8").trim())
        } catch (e: Exception) {
            runCatching { proc.destroy() }
            ShellResult(-3, "", e.message ?: "执行失败")
        }
    }

    /** 通过 Shizuku shell 读取当前前台包名，仅用于诊断日志（轮盘组不区分应用） */
    fun currentForegroundPackage(): String? {
        if (!isPermissionGranted()) return null
        val r = execShell(
            "dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | head -n 2",
            3_000L
        )
        val out = r.stdout.ifBlank { return null }
        return Regex("([a-zA-Z0-9_.]+)/[a-zA-Z0-9_.$]+").find(out)
            ?.groupValues?.getOrNull(1)
            ?.takeIf { it.contains('.') }
    }

    /** 检查 Shizuku shell 是否可用；不再执行 pm grant（app 不需要 READ_LOGS，且改权限可能重启应用进程） */
    fun ensureLogAccess(context: Context): String {
        if (!isPermissionGranted()) return "Shizuku 未授权"
        return try {
            val id = execShell("id")
            val shellIdentity = id.stdout.ifBlank { "shell" }
            val appHasReadLogs = context.checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED
            val msg = "Shizuku 身份：$shellIdentity；app 日志权限：${if (appHasReadLogs) "已授予" else "未授予（由 Shizuku shell 直接读 logcat）"}"
            EventHub.log("Shizuku", "INFO", msg)
            msg
        } catch (e: Throwable) {
            val msg = "检查 Shizuku 失败：${e.javaClass.simpleName}: ${e.message}"
            EventHub.log("Shizuku", "WARN", msg)
            msg
        }
    }

    /** 打开 logcat 实时流，任务脚本中三个 Logcat Entry 均由此读取 */
    fun openLogcat(buffers: String): IRemoteProcess? {
        val bufferArgs = buffers.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .flatMap { listOf("-b", it) }
            .ifEmpty { listOf("-b", "main", "-b", "system", "-b", "crash", "-b", "events") }
        // -T 0：只从当前时刻开始读新日志，避免启动监听时回放历史手势触发误显示
        val cmd = mutableListOf("/system/bin/logcat", "-v", "time", "-T", "0")
        cmd.addAll(bufferArgs)
        return newProcess(cmd.toTypedArray())
    }

    data class GestureRule(val tag: String, val message: String, val xRegex: String)

    /** 抓取近期系统日志中的手势相关行，用于现场核对 Flyme 的日志标签与格式 */
    fun captureGestureLogLines(lines: Int = 800): List<String> {
        if (!isPermissionGranted()) return listOf("Shizuku 未授权，无法读取 logcat")
        val buffers = listOf("main", "system", "crash", "events", "kernel")
            .flatMap { listOf("-b", it) }
        val r = execShell("/system/bin/logcat -d -t $lines -v time ${buffers.joinToString(" ")}", 12_000L)
        val raw = (r.stdout + "\n" + r.stderr).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val hits = raw.filter { line ->
            line.contains("SystemGesture", true) ||
                line.contains("OneHanded", true) ||
                line.contains("MzPhoneWindowManager", true) ||
                (line.contains("Gesture", true) && line.contains("ACTION_DOWN", true))
        }.toList()
        if (hits.isNotEmpty()) return hits
        val samples = r.stdout.lineSequence().map { "样例：${it.trim()}" }.toList().takeLast(12)
        return listOf("（未在最近 $lines 行日志中找到 SystemGesture / OneHanded 相关记录；exit=${r.exitCode}）") + samples
    }

    /**
     * 录制一小段 logcat，抓取 Flyme 原生小窗菜单点击应用时的真实启动日志。
     * 用户先点此按钮，再滑出原生小窗菜单并点一个应用，即可拿到系统实际使用的 Intent/窗口参数。
     */
    fun recordSmallWindowLaunch(seconds: Int = 15): List<String> {
        if (!isPermissionGranted()) return listOf("Shizuku 未授权，无法录制 logcat")
        val proc = openLogcat("main,system,events") ?: return listOf("启动 logcat 失败")
        val hits = ArrayList<String>()
        val stopper = Thread({
            try { Thread.sleep(seconds * 1_000L) } catch (_: InterruptedException) { }
            runCatching { proc.destroy() }
        }, "flyme-smallwindow-record-stop").apply { isDaemon = true; start() }
        try {
            BufferedReader(InputStreamReader(readPfd(proc.getInputStream()), StandardCharsets.UTF_8))
                .use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val s = line.orEmpty().trim()
                        // 不再因命中数提前 break：必须录满整个时间窗，才能覆盖到真正点击应用的时刻
                        if (isSmallWindowLine(s)) hits.add(s)
                    }
                }
        } catch (e: Exception) {
            hits.add("录制中断：${e.message}")
        } finally {
            stopper.interrupt()
            runCatching { proc.destroy() }
        }
        return hits
    }

    /** 小窗菜单展开时会瞬间刷出上百行图标加载/暗层绘制噪声，必须排除，否则淹没真正的启动行 */
    private val SMALL_WINDOW_NOISE = listOf(
        "loadappicon", "updateapplist", "windowmodedim", "viewroot_draw_event",
        "gesturescope", "systemgesture-", "interceptmotionbeforequeueing",
        "notifygesture", "com.flyme.gesturearch.debug"
    )

    private fun isSmallWindowLine(line: String): Boolean {
        val l = line.lowercase()
        if (SMALL_WINDOW_NOISE.any { l.contains(it) }) return false
        return l.contains("windowmode") || l.contains("smallwindow") || l.contains("small window") ||
            l.contains("windowingmode") || l.contains("freeform") || l.contains("startactivity") ||
            l.contains("start u0") || l.contains("start u ") || l.contains("starting activity") ||
            (l.contains("activitymanager") && l.contains("start"))
    }

    /**
     * 以指定窗口模式启动应用。
     * Flyme 原生小窗日志实证：WindowModeSlidGesture 选中应用 -> ActivityTaskManager START u0
     * -> windowingMode=11（isWindowMode=true）/ WindowModeClient setFreeWindowShowing: 11。
     * 因此优先直接以 11 启动，而非猜测 Flyme 私有 Intent extra。
     */
    fun launchInWindowMode(component: String, windowMode: Int): String {
        if (!isPermissionGranted()) return "Shizuku 未授权，无法以小窗启动"
        val cmd = "am start --windowingMode $windowMode -n $component"
        val r = execShell(cmd, 6_000L)
        val out = (r.stdout + "\n" + r.stderr).trim()
        val ok = r.exitCode == 0 && !out.contains("Error:", ignoreCase = true) &&
            !out.contains("Unknown option", ignoreCase = true)
        EventHub.log("小窗", if (ok) "INFO" else "WARN",
            "执行：$cmd -> exit=${r.exitCode}\n${out.take(400)}")
        return if (ok) "已以窗口模式 $windowMode 启动" else "窗口模式 $windowMode 启动失败：${out.take(180)}"
    }

    /** 从历史日志中自动识别「左右判定」规则（tag + 关键字 + 坐标正则） */
    fun detectSideRule(): GestureRule? {
        val lines = captureGestureLogLines(1_200)
        for (line in lines) {
            if (!line.contains("ACTION_DOWN", true) && !line.contains("PreTrigger", true)) continue
            if (!line.contains("x=", true) && !line.contains("x:")) continue
            val idx = line.indexOf(": ")
            if (idx <= 16) continue
            val head = line.substring(0, idx)
            val tag = head.substringAfterLast(' ').trim()
            val message = line.substring(idx + 2).trim()
            val xPart = message.substringBefore("x=")
            val keyword = xPart.take(160).trim()
            if (tag.isNotEmpty() && keyword.length >= 12) {
                return GestureRule(tag, keyword, "x=(-?\\d+)")
            }
        }
        return null
    }

    /**
     * 点击增强按钮后主动取消 Flyme 原生手势面板。
     * 无障碍悬浮窗会消费点击事件，原生面板收不到「点空白」事件，因此需主动补发取消信号。
     */
    fun closeFlymeGesture(method: String, screenW: Int, screenH: Int): String {
        if (method == "NONE") return "未启用"
        if (!isPermissionGranted()) return "Shizuku 未授权，无法取消系统手势"
        val tapX = (screenW * 0.5f).toInt()
        val tapY = (screenH * 0.15f).toInt()
        val sendBroadcast = {
            val r = execShell("am broadcast -a com.flyme.ACTION_STOP_ONE_HANDED", 3_000L)
            "广播(${r.exitCode})"
        }
        val tapBlank = {
            val r = execShell("input tap $tapX $tapY", 3_000L)
            "空白触摸($tapX,$tapY exit=${r.exitCode})"
        }
        return when (method) {
            "BROADCAST_TAP" -> "${sendBroadcast()} + ${tapBlank()}"
            "BROADCAST" -> sendBroadcast()
            "TAP" -> tapBlank()
            "BACK" -> {
                val r = execShell("input keyevent 4", 3_000L)
                "返回键(exit=${r.exitCode})"
            }
            else -> "未启用"
        }
    }

    private fun copy(input: InputStream?, output: ByteArrayOutputStream) {
        if (input == null) return
        val buf = ByteArray(4096)
        try {
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
                if (output.size() > 2 * 1024 * 1024) break
            }
        } catch (_: Exception) {
        } finally {
            runCatching { input.close() }
        }
    }

    /**
     * 把 Shizuku 进程返回的管道包成输入流。
     * 必须使用 AutoCloseInputStream 持有 ParcelFileDescriptor：若只取 fd 再包 FileInputStream，
     * ParcelFileDescriptor 被 GC 回收时会由终结器关闭底层 fd，导致读取线程随机收到
     * "read interrupted by close() on another thread" / EBADF，logcat 断流漏掉手势日志。
     */
    fun readPfd(pfd: ParcelFileDescriptor): InputStream = ParcelFileDescriptor.AutoCloseInputStream(pfd)

    fun toString(bytes: ByteArray): String = String(bytes, StandardCharsets.UTF_8)
}
