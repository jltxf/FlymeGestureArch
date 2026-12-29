package com.flyme.gesturearch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import moe.shizuku.server.IRemoteProcess
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/** 常驻前台服务：通过 Shizuku 以 shell 权限实时读取 logcat，替代 Tasker 的 Logcat Entry 事件 */
class LogcatMonitorService : Service() {
    private var readerThread: Thread? = null
    private var foregroundTicker: Thread? = null
    private var activeProcess: IRemoteProcess? = null
    private var stopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        stopped = false
        isRunning = true
        startForeground(NOTIFICATION_ID, buildNotification())
        EventHub.log("服务", "INFO", "日志监听服务已启动")
        startReader()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // 通知栏「停止」属于用户主动停止：清除下次进入 App 自动恢复监听的标记
            SettingsStore.setAutoStartMonitor(false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (readerThread?.isAlive != true) startReader()
        return START_STICKY
    }

    private fun startReader() {
        readerThread?.interrupt()
        foregroundTicker?.interrupt()
        // 通过 Shizuku shell 读取前台包名，仅用于诊断日志（无需无障碍服务）
        foregroundTicker = Thread({
            while (!stopped) {
                try {
                    if (ShizukuBridge.isPermissionGranted()) {
                        val pkg = ShizukuBridge.currentForegroundPackage()
                        if (!pkg.isNullOrBlank()) GestureCoordinator.setForegroundPackage(pkg)
                    }
                } catch (_: Exception) { }
                try { Thread.sleep(2_000L) } catch (_: InterruptedException) { break }
            }
        }, "flyme-foreground-ticker").apply { isDaemon = true }
        foregroundTicker?.start()
        readerThread = Thread({
            var backoffMs = 1_000L
            // 仅服务启动后的首条流需要 600ms 保护窗避免回放旧日志；自动重连时不再屏蔽，防止漏掉手势
            var firstConnection = true
            while (!stopped) {
                val settings = SettingsStore.get()
                if (!ShizukuBridge.isPermissionGranted()) {
                    EventHub.log("Shizuku", "WARN", "等待 Shizuku 授权以读取 logcat...")
                    sleepInterruptible(2_000L)
                    continue
                }
                val proc = try {
                    ShizukuBridge.openLogcat(settings.logBuffers)
                } catch (e: Exception) {
                    EventHub.log("logcat", "ERROR", "启动 logcat 失败：${e.message}")
                    null
                }
                if (proc == null) {
                    sleepInterruptible(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(10_000L)
                    continue
                }
                activeProcess = proc
                backoffMs = 1_000L
                val isFirstConnection = firstConnection
                firstConnection = false
                EventHub.log("logcat", "INFO", "开始监听缓冲区 [${settings.logBuffers}]（宽松匹配=${settings.logLooseMatch}）")
                val errThread = Thread({
                    runCatching {
                        BufferedReader(InputStreamReader(ShizukuBridge.readPfd(proc.getErrorStream()), StandardCharsets.UTF_8))
                            .use { err ->
                                var line: String? = null
                                while (!stopped && err.readLine().also { line = it } != null) {
                                    EventHub.log("logcat", "WARN", "stderr: ${line.orEmpty().take(220)}")
                                }
                            }
                    }
                }, "flyme-logcat-stderr").apply { isDaemon = true; start() }
                var reader: BufferedReader? = null
                try {
                    val pfd = proc.getInputStream()
                    reader = BufferedReader(InputStreamReader(ShizukuBridge.readPfd(pfd), StandardCharsets.UTF_8))
                    var totalLines = 0
                    var windowLines = 0
                    var lastRawLogMs = 0L
                    var lastMatchKey = ""
                    var lastMatchMs = 0L
                    var lastHeartbeatMs = System.currentTimeMillis()
                    val readerStartMs = lastHeartbeatMs
                    while (!stopped && !Thread.currentThread().isInterrupted) {
                        val line = reader!!.readLine() ?: break
                        totalLines++
                        windowLines++
                        val now = System.currentTimeMillis()
                        if (now - lastHeartbeatMs >= 10_000L) {
                            EventHub.log("logcat", "INFO", "已接收 $totalLines 行（近 10 秒 $windowLines 行），流保持正常")
                            windowLines = 0
                            lastHeartbeatMs = now
                        }
                        val parsed = parseLogcatLine(line) ?: continue
                        val (tag, message) = parsed
                        val kind = GestureCoordinator.matchLogKind(tag, message, settings)
                        if (kind != null && isFirstConnection && now - readerStartMs < 600L) {
                            // 仅启动瞬间忽略可能残留的历史回放，防止刚点「启动日志监听」就误弹
                            EventHub.log("logcat", "DEBUG", "启动保护窗内忽略 [$tag] ${message.take(160)}")
                        } else if (kind != null) {
                            // 短时间内完全相同的命中日志只打印一次，避免 mIsEnteringRecents 等
                            // 连发日志把实时日志刷花；匹配处理仍然每次照常执行
                            val matchKey = "$kind|$tag|${message.take(240)}"
                            if (matchKey != lastMatchKey || now - lastMatchMs >= 400L) {
                                lastMatchKey = matchKey
                                lastMatchMs = now
                                EventHub.log("logcat", "MATCH", "[${kind.name}] [$tag] ${message.take(240)}")
                            }
                            // 每次触发时读取当前方向下的屏幕宽度，横屏时左右侧判定阈值才正确
                            val (screenW, _) = screenSize()
                            GestureCoordinator.onLogEntry(tag, message, settings, screenW)
                        } else if (isGestureRelated(tag, message) && now - lastRawLogMs >= 250L) {
                            lastRawLogMs = now
                            EventHub.log("logcat", "RAW", "[$tag] ${message.take(240)}")
                        }
                        // 抬手触发系统手势后给面板退出监测一次补充探测机会（不作为直接退出信号）
                        if (tag.contains("WindowModeGestureListener") &&
                            message.contains("notifyGestureTriggered") &&
                            message.contains("supportGesture = [6]") &&
                            message.contains("ACTION_UP")
                        ) {
                            GestureCoordinator.onGestureTriggered()
                        }
                    }
                    EventHub.log("logcat", "WARN", "logcat 输出已结束（共 $totalLines 行），准备重连")
                } catch (e: Exception) {
                    if (!stopped) EventHub.log("logcat", "WARN", "logcat 流中断：${e.message}")
                } finally {
                    // 显式关闭 reader（AutoCloseInputStream 会一并关闭底层 ParcelFileDescriptor），避免 fd 泄漏
                    runCatching { reader?.close() }
                    errThread.interrupt()
                    runCatching { proc.destroy() }
                    activeProcess = null
                }
                if (!stopped) sleepInterruptible(400L)
            }
        }, "flyme-logcat-reader").apply { isDaemon = true }
        readerThread?.start()
    }

    private fun isGestureRelated(tag: String, message: String): Boolean {
        val t = tag.lowercase()
        val m = message.lowercase()
        return t.contains("gesture") || t.contains("onehanded") || t.contains("mzphonewindowmanager") ||
            m.contains("action_one_handed") || (m.contains("gesture") && m.contains("action_down"))
    }

    private fun parseLogcatLine(line: String): Pair<String, String>? {
        val idx = line.indexOf(": ")
        if (idx <= 10) return null
        val head = line.substring(0, idx)
        // 标准格式：12-24 01:45:16.776 I/SystemGesture-BottomPressDetect( 2857): message
        val slash = head.indexOf('/')
        val tag = if (slash > 0 && slash < head.length - 1) {
            val end = head.indexOf('(', slash)
            (if (end > slash) head.substring(slash + 1, end) else head.substring(slash + 1)).trim()
        } else {
            head.substringAfterLast(' ').trim()
        }
        if (tag.isEmpty() || tag.length > 64 || tag.any { it.isWhitespace() }) return null
        return tag to line.substring(idx + 2).trim()
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }

    private fun sleepInterruptible(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) { }
    }

    private fun buildNotification(): Notification {
        val channelId = "flyme_gesture_arch_monitor"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(NotificationChannel(
                    channelId, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW
                ).apply { description = getString(R.string.channel_desc) })
            }
        }
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, LogcatMonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openIntent = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Flyme 手势拱形增强")
            .setContentText("Shizuku 正在监听手势日志")
            .setContentIntent(openIntent)
            .addAction(0, "停止", stopIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopped = true
        isRunning = false
        readerThread?.interrupt()
        foregroundTicker?.interrupt()
        runCatching { activeProcess?.destroy() }
        GestureCoordinator.onMonitorStopped()
        EventHub.log("服务", "INFO", "日志监听服务已停止")
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 20261
        private const val ACTION_STOP = "com.flyme.gesturearch.STOP_MONITOR"

        @Volatile var isRunning = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, LogcatMonitorService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LogcatMonitorService::class.java))
        }

        /** 用户点击「启动日志监听」：记住意图，下次进入 App 在 Shizuku 已授权时自动恢复 */
        fun startByUser(context: Context) {
            SettingsStore.setAutoStartMonitor(true)
            start(context)
        }

        /** 用户点击「停止监听」：清除自动恢复标记并停止服务 */
        fun stopByUser(context: Context) {
            SettingsStore.setAutoStartMonitor(false)
            stop(context)
        }
    }
}
