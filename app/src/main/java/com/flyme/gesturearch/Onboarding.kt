package com.flyme.gesturearch

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/**
 * 首次打开 App 的权限引导 + 首次几何校准（强制流程）：
 * ① Shizuku 授权 → ② 悬浮窗权限 → ③ 应用列表权限（获取应用使用情况）→ ④ 无障碍（必需）
 * → ⑤ 启动日志监听 → ⑥ 唤起 Flyme 原生手势，读取系统实际画出的图标数量与位置，记录运行态几何。
 *
 * 校准只写几何参数，不改变日志判定主链路。
 */
object Onboarding {
    private class StepUi(
        val card: LinearLayout,
        val mark: TextView,
        val status: TextView,
        val action: Button,
        val extra: Button? = null
    )

    private val steps = ArrayList<StepUi>()
    private var geometryText: TextView? = null
    private var finishButton: Button? = null
    private var autoArmed = false
    private var calibrationMessage = "尚未开始：完成前 5 步后会自动开启持续校准"
    private var calibrationOk = false
    private var host: Activity? = null
    private var onFinish: (() -> Unit)? = null

    fun build(activity: MainActivity, onDone: () -> Unit): View {
        host = activity
        onFinish = onDone
        steps.clear()
        autoArmed = false
        calibrationOk = false
        calibrationMessage = "尚未开始：完成前 5 步后会自动提示唤出手势"

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AppUi.BG)
            setPadding(dp(activity, 20f), dp(activity, 12f), dp(activity, 20f), dp(activity, 24f))
        }
        box.addView(AppUi.pageTitle(activity, "首次使用引导"))
        box.addView(card(activity, "权限与首次校准").apply {
            addView(label(activity,
                "请按顺序完成全部权限（应用列表与无障碍均为必需），随后唤出一次 Flyme 原生手势，本 App 会读取系统实际画出的图标数量与位置，记住圆心、半径与弧度。", 12f))
            addView(label(activity,
                "手势出现、左右与方向切换由系统日志判定；无障碍用于绘制前采样系统图标几何，并兜底探测原生面板退出（只收起、不重绘）。", 12f))
        })

        // ① Shizuku
        val s1 = stepCard(activity, 1, "授权 Shizuku（读取系统日志）",
            "Shizuku 以 shell 身份读取 logcat，无需 root。若未启动请先打开 Shizuku Manager。")
        s1.action.text = "授权 Shizuku"
        s1.action.setOnClickListener {
            ShizukuBridge.requestPermission(activity)
            Toast.makeText(activity, "若未弹出授权框，请先启动 Shizuku Manager", Toast.LENGTH_LONG).show()
            activity.window.decorView.postDelayed({ refresh() }, 1_200L)
        }
        steps.add(s1); box.addView(s1.card)

        // ② 悬浮窗权限
        val s2 = stepCard(activity, 2, "开启「显示在其他应用上层」权限",
            "辅助图标使用独立悬浮窗绘制，透明间隙不拦截下层 Flyme 原生面板。")
        s2.action.text = "开启悬浮窗权限"
        s2.action.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 23) {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${activity.packageName}")))
            }
        }
        steps.add(s2); box.addView(s2.card)

        // ③ 应用列表权限（获取应用使用情况，必需）
        val s3 = stepCard(activity, 3, "开启应用列表权限（获取应用使用情况，必需）",
            "用于读取已安装应用列表并在轮盘组管理页选择应用图标；请在系统设置中为本应用打开「允许使用应用使用情况」。")
        s3.action.text = "开启应用列表权限"
        s3.action.setOnClickListener {
            activity.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            activity.window.decorView.postDelayed({ refresh() }, 800L)
        }
        s3.extra?.visibility = View.GONE
        steps.add(s3); box.addView(s3.card)

        // ④ 无障碍（强制要求，不提供跳过）
        val s4 = stepCard(activity, 4, "开启无障碍服务（必需）",
            "首次与横竖屏切换时读取系统手势画出的图标节点，在绘制轮盘组之前采样圆心、半径与弧度；轮盘显示后兜底探测原生面板退出并同步收起；同时作为悬浮窗绘制回退通道。必须开启。")
        s4.action.text = "开启无障碍"
        s4.action.setOnClickListener {
            activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            activity.window.decorView.postDelayed({ refresh() }, 800L)
        }
        s4.extra?.visibility = View.GONE
        steps.add(s4); box.addView(s4.card)

        // ⑤ 日志监听
        val s5 = stepCard(activity, 5, "启动日志监听",
            "监听 BottomPressDetect / ACTION_STOP_ONE_HANDED / 空白触摸三条日志规则。")
        s5.action.text = "启动日志监听"
        s5.action.setOnClickListener {
            if (!ShizukuBridge.isPermissionGranted()) {
                Toast.makeText(activity, "请先完成 Shizuku 授权", Toast.LENGTH_SHORT).show()
                ShizukuBridge.requestPermission(activity)
            } else {
                LogcatMonitorService.startByUser(activity)
                activity.window.decorView.postDelayed({ refresh() }, 500L)
            }
        }
        s5.extra?.visibility = View.GONE
        steps.add(s5); box.addView(s5.card)

        // ⑥ 首次唤起系统手势并校准：读取真实图标数量与几何
        val s6 = stepCard(activity, 6, "唤起系统手势，首次校准",
            "从屏幕左下/右下角滑出 Flyme 原生手势，本 App 读取系统实际画出的图标数量与位置，记录运行态几何；之后连续同方向直接沿用，横竖屏变化才会重新采样。")
        s6.action.text = "开启持续校准"
        s6.action.setOnClickListener { startCalibration(activity) }
        s6.extra?.visibility = View.GONE
        steps.add(s6); box.addView(s6.card)

        val geoCard = card(activity, "当前拱形几何")
        geometryText = label(activity, "", 12f)
        geoCard.addView(geometryText)
        box.addView(geoCard)

        val finish = primaryButton(activity, "完成引导，开始使用") {
            ArcCalibrator.cancel()
            SettingsStore.markOnboardingDone()
            Toast.makeText(activity, "引导完成，可随时在「拱形与按钮」页重新校准", Toast.LENGTH_SHORT).show()
            onFinish?.invoke()
        }
        finish.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 48f)
        ).apply { setMargins(0, dp(activity, 10f), 0, 0) }
        finishButton = finish
        box.addView(finish)

        refresh()
        return ScrollView(activity).apply { setBackgroundColor(AppUi.BG); addView(box) }
    }

    private fun stepCard(
        activity: MainActivity, index: Int, title: String, desc: String
    ): StepUi {
        val card = card(activity)
        val mark = TextView(activity).apply {
            text = "○"
            textSize = 16f
            setTextColor(AppUi.ACCENT)
            setPadding(0, 0, dp(activity, 8f), 0)
        }
        card.addView(row(activity, mark, TextView(activity).apply {
            text = "$index. $title"
            textSize = 17f
            setTextColor(AppUi.TEXT)
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }))
        val status = label(activity, "检测中…", 12f, AppUi.ACCENT).apply {
            setPadding(0, dp(activity, 6f), 0, dp(activity, 6f))
        }
        card.addView(status)
        card.addView(label(activity, desc, 12f))
        fun pill(): Button = Button(activity).apply {
            textSize = 12f
            isAllCaps = false
            setTextColor(AppUi.ACCENT)
            background = AppUi.rounded(activity, AppUi.FILL, AppUi.PILL_RADIUS)
            minWidth = 0; minimumWidth = 0
            minHeight = 0; minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(0, dp(activity, 40f), 1f)
                .apply { setMargins(dp(activity, 4f), dp(activity, 8f), dp(activity, 4f), 0) }
        }
        val btn = pill()
        val extra = pill()
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btn)
            addView(extra)
        }
        card.addView(row)
        return StepUi(card, mark, status, btn, extra)
    }

    fun startCalibration(activity: Activity) {
        calibrationOk = false
        calibrationMessage = "校准中：请从屏幕左下/右下角唤出 Flyme 原生手势，保持系统图标不动（持续尝试，不会超时）…"
        refresh()
        ArcCalibrator.start { result ->
            calibrationOk = result.ok
            calibrationMessage = if (result.ok) "✓ ${result.message}"
            else "未校准成功：${result.message}"
            refresh()
        }
    }

    /** 由主界面 1.5 秒轮询调用，实时反映权限状态 */
    fun refresh() {
        val activity = host ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val shizukuOk = ShizukuBridge.isPermissionGranted()
        val overlayOk = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(activity)
        val usageOk = isUsageAccessEnabled(activity)
        val a11yOk = isAccessibilityEnabled(activity)
        val monitorOk = LogcatMonitorService.isRunning

        updateStep(steps.getOrNull(0), shizukuOk,
            if (shizukuOk) "✓ 已授权，可用 shell 读取系统日志"
            else "○ 未授权（请先启动 Shizuku Manager 并允许本应用）")
        updateStep(steps.getOrNull(1), overlayOk,
            if (overlayOk) "✓ 已授予悬浮窗权限" else "○ 未授予，辅助按钮无法显示")
        updateStep(steps.getOrNull(2), usageOk,
            if (usageOk) "✓ 已授予应用列表权限" else "○ 未授予（必需，用于读取已安装应用列表）")
        updateStep(steps.getOrNull(3), a11yOk,
            if (a11yOk) "✓ 已开启（必需），可绘制前采样系统图标几何"
            else "○ 未开启（必需，不可跳过）")
        updateStep(steps.getOrNull(4), monitorOk,
            if (monitorOk) "✓ 日志监听运行中" else "○ 未启动日志监听")
        if (ArcCalibrator.isPending && !calibrationOk) {
            calibrationMessage = "校准中｜${ArcCalibrator.statusText}"
        }
        updateStep(steps.getOrNull(5), calibrationOk, calibrationMessage)
        steps.getOrNull(5)?.action?.text =
            if (ArcCalibrator.isPending) "校准中（持续监听手势）…" else "开启持续校准"

        val s = SettingsStore.get()
        val geo = ArcLayout.defaultGeometry(s,
            OverlayController.screenSize(activity).first, OverlayController.screenSize(activity).second)
        geometryText?.text = buildString {
            append("系统图标数量：${s.systemIconCount.takeIf { it > 0 } ?: "尚未首次校准（默认 7）"}\n")
            append("圆心比例：(${s.arcCenterXRatio.toString().take(7)}, ${s.arcCenterYRatio.toString().take(7)})\n")
            append("外弧基准半径：${geo.radius.roundToInt()}px（短边比例 ${s.arcRadiusRatio.toString().take(7)}）\n")
            append("角度：${geo.startAngle.roundToInt()}° ~ ${geo.endAngle.roundToInt()}°\n")
            append("状态：${if (s.calibrated) "已自动对齐（${s.calibratedNodeCount} 个系统图标）" else "默认几何（唤出一次手势会自动实测对齐）"}")
        }
        val allReady = shizukuOk && overlayOk && usageOk && a11yOk && monitorOk
        finishButton?.isEnabled = allReady
        finishButton?.text = if (allReady) "完成引导，开始使用" else "请先完成全部必需权限与首次校准"

        // 全部必需权限齐备后自动进入第 6 步等待首次校准，无需再点一次按钮
        if (!autoArmed && !calibrationOk && allReady) {
            autoArmed = true
            startCalibration(activity)
        }
    }

    private fun updateStep(step: StepUi?, done: Boolean, status: String) {
        if (step == null) return
        step.status.text = status
        step.status.setTextColor(if (done) AppUi.TEAL else AppUi.ACCENT)
        step.mark.text = if (done) "✓" else "○"
        step.mark.setTextColor(if (done) AppUi.TEAL else AppUi.ACCENT)
        step.action.isEnabled = !done || step.extra != null
    }

    fun detach() {
        host = null
        onFinish = null
        geometryText = null
        finishButton = null
    }
}

private fun isAccessibilityEnabled(context: Context): Boolean {
    val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
    val enabled = am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC)
    return enabled.any { it.resolveInfo.serviceInfo.packageName == context.packageName }
}

/** 应用列表权限（Usage Access / android:get_usage_stats）是否已授予 */
internal fun isUsageAccessEnabled(context: Context): Boolean {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
    return try {
        appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
        ) == AppOpsManager.MODE_ALLOWED
    } catch (_: Throwable) {
        false
    }
}

