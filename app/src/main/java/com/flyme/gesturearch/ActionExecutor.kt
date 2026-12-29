package com.flyme.gesturearch

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.net.URLEncoder

object ActionExecutor {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun execute(context: Context, action: QuickAction) {
        val settings = SettingsStore.get()
        val runLog = settings.iconRunLog
        if (runLog) {
            EventHub.log("图标", "INFO",
                "准备执行「${action.label}」（${action.type.name}）参数=${action.value.take(120)}")
        }
        val startMs = System.currentTimeMillis()
        Thread {
            if (settings.closeSystemGestureOnAction) {
                val (w, h) = realScreenSize(context)
                val msg = ShizukuBridge.closeFlymeGesture(settings.closeSystemGestureMethod, w, h)
                EventHub.log("手势", "INFO", "点击后取消Flyme系统手势：$msg")
                // Flyme 退出手势面板需要一点时间，紧接着注入的 HOME/最近任务等按键可能被吞掉
                Thread.sleep(150)
            }
            val result = runAction(context, action)
            val elapsed = System.currentTimeMillis() - startMs
            mainHandler.post {
                if (runLog) {
                    val failed = result.isBlank() && action.type == ActionType.NONE ||
                        result.startsWith("执行失败") || result.startsWith("命令失败") ||
                        result.startsWith("失败") || result.startsWith("找不到") ||
                        result.startsWith("未填写") || result.startsWith("未获取") ||
                        result.startsWith("无法解析") || result.startsWith("冻结失败") ||
                        result.startsWith("按键失败") || result.startsWith("勿扰失败") ||
                        result.startsWith("快捷方式失败")
                    EventHub.log("图标",
                        if (failed) "WARN" else "INFO",
                        "「${action.label}」执行${if (failed) "失败" else "完成"}（${elapsed}ms）：" +
                            result.ifBlank { "无动作（ActionType.NONE）" })
                }
                // Toast 提示默认关闭；结果始终写入「图标」运行日志，便于排查点击不可用
                if (settings.actionToast && result.isNotBlank()) {
                    Toast.makeText(context, result, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /** 对齐 Flyme 原生小窗：优先 windowingMode=11，被拒时回退标准 freeform=5 */
    private fun launchSmallWindow(context: Context, pkg: String, settings: AppSettings): String {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return "找不到应用：$pkg"
        val component = intent.component?.flattenToString()
            ?: return "无法解析 $pkg 的启动 Activity"
        val primary = ShizukuBridge.launchInWindowMode(component, settings.smallWindowMode)
        if (primary.startsWith("已以窗口模式")) return "$primary（Flyme 小窗）"
        val fallback = ShizukuBridge.launchInWindowMode(component, 5)
        return if (fallback.startsWith("已以窗口模式")) {
            "$fallback（Flyme 私有模式 ${settings.smallWindowMode} 被拒，回退标准 freeform）"
        } else "$primary；$fallback"
    }

    private fun realScreenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }

    private fun runAction(context: Context, a: QuickAction): String {
        val arg = a.value.trim()
        val settings = SettingsStore.get()
        return try {
            when (a.type) {
                ActionType.OPEN_APP -> {
                    if (arg.isBlank()) return "未填写应用包名"
                    if (settings.openAppInSmallWindow) return launchSmallWindow(context, arg, settings)
                    val intent = context.packageManager.getLaunchIntentForPackage(arg)
                        ?: return "找不到应用：$arg"
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    "已启动 ${a.label}"
                }
                ActionType.OPEN_APP_SMALL_WINDOW -> {
                    if (arg.isBlank()) return "未填写应用包名"
                    launchSmallWindow(context, arg, settings)
                }
                ActionType.ACTIVITY -> {
                    if (arg.isBlank()) return "未填写启动命令或 Intent"
                    if (arg.startsWith("am ") || arg.startsWith("cmd ")) {
                        val cmd = if (settings.openAppInSmallWindow &&
                            arg.startsWith("am start") && !arg.contains("--windowingMode")) {
                            arg.replaceFirst(Regex("^am start\\b"),
                                "am start --windowingMode ${settings.smallWindowMode}")
                        } else arg
                        val r = ShizukuBridge.execShell(cmd)
                        if (r.exitCode != 0) "命令失败：${r.stderr.ifBlank { r.stdout }}" else "已执行 ${a.label}"
                    } else {
                        val intent = if (arg.contains("://")) Intent.parseUri(arg, Intent.URI_INTENT_SCHEME)
                        else Intent(arg)
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        "已执行 ${a.label}"
                    }
                }
                ActionType.SHELL -> {
                    if (arg.isBlank()) return "未填写 Shell 命令"
                    val r = ShizukuBridge.execShell(arg)
                    "Shell(${r.exitCode})：${(r.stdout + r.stderr).trim().take(120)}".ifBlank { "已执行 ${a.label}" }
                }
                ActionType.KEY_EVENT -> {
                    val key = arg.ifBlank { "4" }
                    val r = ShizukuBridge.execShell("input keyevent $key")
                    if (r.exitCode == 0) "已发送按键 $key"
                    else "按键失败(exit=${r.exitCode})：${(r.stderr.ifBlank { r.stdout }).ifBlank { "无输出" }}"
                }
                ActionType.SEARCH -> {
                    val q = URLEncoder.encode(arg.ifBlank { a.label }, "UTF-8")
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.baidu.com/s?wd=$q"))
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    "搜索：$arg"
                }
                ActionType.CLIPBOARD -> {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    if (arg.isBlank() || arg == "读取剪贴板并显示") {
                        val text = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                        "剪贴板：${text.take(120)}"
                    } else {
                        cm.setPrimaryClip(ClipData.newPlainText(a.label, arg))
                        "已复制：${arg.take(80)}"
                    }
                }
                ActionType.PIN -> {
                    val text = arg.ifBlank { a.label }
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Pin", text))
                    if (context is AccessibilityService) {
                        OverlayController.showPinnedNote(context, text)
                    }
                    "已固定便签：${text.take(80)}"
                }
                ActionType.SCREEN_TEXT -> {
                    val text = if (context is AccessibilityService) dumpScreenText(context) else ""
                    if (text.isBlank()) "未读取到屏幕文字" else {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("屏幕文字", text))
                        "已提取屏幕文字：${text.take(80)}"
                    }
                }
                ActionType.SCREEN_SEARCH -> {
                    val q = URLEncoder.encode(arg.ifBlank { a.label }, "UTF-8")
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.baidu.com/s?wd=$q"))
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    "屏幕搜索：$arg"
                }
                ActionType.OTHER_LINK -> {
                    if (arg.isBlank()) return "未填写链接或 Intent URI（请在动作设置中填写）"
                    val intent = if (arg.contains("://")) Intent.parseUri(arg, Intent.URI_INTENT_SCHEME)
                    else Intent(Intent.ACTION_VIEW, Uri.parse(arg))
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(intent)
                        "已打开链接：${arg.take(80)}"
                    } catch (e: android.content.ActivityNotFoundException) {
                        "没有可处理该链接的应用：${arg.take(80)}"
                    }
                }
                ActionType.OTHER_SHORTCUT -> {
                    if (arg.startsWith("am ") || arg.startsWith("cmd ")) {
                        val r = ShizukuBridge.execShell(arg)
                        if (r.exitCode != 0) "快捷方式失败：${r.stderr.ifBlank { r.stdout }}" else "已执行快捷方式"
                    } else {
                        val intent = context.packageManager.getLaunchIntentForPackage(arg)
                            ?: Intent.parseUri(arg, Intent.URI_INTENT_SCHEME)
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        "已执行快捷方式：${arg.take(60)}"
                    }
                }
                ActionType.FREEZE_APP -> {
                    if (arg.isBlank()) "未填写应用包名"
                    else {
                        val r = ShizukuBridge.execShell("am force-stop $arg")
                        if (r.exitCode == 0) "已冻结 $arg" else "冻结失败：${r.stderr.ifBlank { r.stdout }}"
                    }
                }
                ActionType.FREEFORM_FOREGROUND -> {
                    val pkg = arg.ifBlank { GestureCoordinator.foregroundPackage ?: ShizukuBridge.currentForegroundPackage() }
                    if (pkg.isNullOrBlank()) "未获取到前台应用包名"
                    else launchSmallWindow(context, pkg, settings)
                }
                ActionType.SIDE_APP_INDEX -> {
                    val intent = Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra("side_app_index", true)
                    }
                    context.startActivity(intent)
                    "已打开侧边应用索引"
                }
                ActionType.RECENT_APP -> {
                    val r = ShizukuBridge.execShell("input keyevent 187")
                    if (r.exitCode == 0) "已打开最近任务"
                    else "失败(exit=${r.exitCode})：${(r.stderr.ifBlank { r.stdout }).ifBlank { "无输出" }}"
                }
                ActionType.SCREENSHOT -> {
                    val r = ShizukuBridge.execShell("input keyevent 120")
                    if (r.exitCode == 0) "已截图"
                    else "失败(exit=${r.exitCode})：${(r.stderr.ifBlank { r.stdout }).ifBlank { "无输出" }}"
                }
                ActionType.LOCK_SCREEN -> {
                    val r = ShizukuBridge.execShell("input keyevent 26")
                    if (r.exitCode == 0) "已锁屏"
                    else "失败(exit=${r.exitCode})：${(r.stderr.ifBlank { r.stdout }).ifBlank { "无输出" }}"
                }
                ActionType.TEMP_DND -> {
                    val minutes = arg.toIntOrNull()?.coerceIn(1, 240) ?: 10
                    val r = ShizukuBridge.execShell("cmd notification set_dnd priority")
                    mainHandler.postDelayed({
                        ShizukuBridge.execShell("cmd notification set_dnd off")
                    }, minutes * 60_000L)
                    if (r.exitCode == 0) "已开启勿扰 $minutes 分钟" else "勿扰失败：${r.stderr.ifBlank { r.stdout }}"
                }
                ActionType.PAUSE_GESTURE -> {
                    val s = SettingsStore.get()
                    s.enabled = false
                    SettingsStore.save()
                    OverlayController.dismiss(immediate = true)
                    "已暂停手势增强，可在 App 内重新开启"
                }
                ActionType.NONE -> ""
            }
        } catch (e: Exception) {
            EventHub.log("动作", "ERROR", "执行「${a.label}」失败：${e.message}")
            "执行失败：${e.message}"
        }
    }

    private fun dumpScreenText(service: AccessibilityService): String {
        val root = service.rootInActiveWindow ?: return ""
        val sb = StringBuilder()
        fun walk(node: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || sb.length > 4000) return
            val t = node.text?.toString()
            val d = node.contentDescription?.toString()
            if (!t.isNullOrBlank()) sb.append(t).append('\n')
            else if (!d.isNullOrBlank()) sb.append(d).append('\n')
            for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
        return sb.toString().trim()
    }
}
