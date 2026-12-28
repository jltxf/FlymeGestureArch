package com.flyme.gesturearch

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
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
 * 首次打开 App 的权限引导 + 拱形自动微调：
 * ① Shizuku 授权 → ② 悬浮窗权限 → ③ 启动日志监听 → ④ 无障碍（校准/回退，可跳过）
 * → ⑤ 要求唤起 Flyme 原生手势，读取 7 个系统图标实际位置自动拟合圆心、半径与角度。
 *
 * 校准仅写几何参数，不改变 Tasker 三条日志判定主链路。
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
    private var skipA11y = false
    private var autoArmed = false
    private var calibrationMessage = "尚未开始：完成前 3 步后会自动开启持续校准"
    private var calibrationOk = false
    private var host: Activity? = null
    private var onFinish: (() -> Unit)? = null

    fun build(activity: MainActivity, onDone: () -> Unit): View {
        host = activity
        onFinish = onDone
        steps.clear()
        skipA11y = false
        autoArmed = false
        calibrationOk = false
        calibrationMessage = "尚未开始：完成前 3 步后会自动提示唤出手势"

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AppUi.BG)
            setPadding(dp(activity, 20f), dp(activity, 12f), dp(activity, 20f), dp(activity, 24f))
        }
        box.addView(AppUi.pageTitle(activity, "首次使用引导"))
        box.addView(card(activity, "权限与自动校准").apply {
            addView(label(activity,
                "按顺序完成权限设置，随后唤出一次 Flyme 原生手势，本 App 会自动读取 7 个系统图标的位置，校准拱形圆心、半径与角度并对齐同心圆。", 12f))
            addView(label(activity,
                "手势出现/消失仍完全由 Tasker 三条日志规则判定；无障碍仅用于自动校准与可选回退绘制。", 12f))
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

        // ③ 日志监听
        val s3 = stepCard(activity, 3, "启动日志监听",
            "监听 BottomPressDetect / ACTION_STOP_ONE_HANDED / 空白触摸三条日志规则。")
        s3.action.text = "启动日志监听"
        s3.action.setOnClickListener {
            if (!ShizukuBridge.isPermissionGranted()) {
                Toast.makeText(activity, "请先完成 Shizuku 授权", Toast.LENGTH_SHORT).show()
                ShizukuBridge.requestPermission(activity)
            } else {
                LogcatMonitorService.startByUser(activity)
                activity.window.decorView.postDelayed({ refresh() }, 500L)
            }
        }
        steps.add(s3); box.addView(s3.card)

        // ④ 无障碍（推荐用于实时校准，可跳过）
        val s4 = stepCard(activity, 4, "开启无障碍（推荐，用于自动校准）",
            "实时读取系统手势 7 个图标节点完成自动对齐，同时作为悬浮窗权限之外的回退绘制通道；不想开启可跳过，改用 Shell 读取界面节点。")
        s4.action.text = "开启无障碍"
        s4.action.setOnClickListener { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        s4.extra?.text = "跳过"
        s4.extra?.setOnClickListener { skipA11y = true; refresh() }
        steps.add(s4); box.addView(s4.card)

        // ⑤ 唤起系统手势并自动微调
        val s5 = stepCard(activity, 5, "唤起系统手势，自动微调拱形",
            "从屏幕左下/右下角滑出 Flyme 原生手势（7 个系统图标），保持不动，本 App 将自动拟合圆心、半径与角度。")
        s5.action.text = "开启持续校准"
        s5.action.setOnClickListener { startCalibration(activity) }
        s5.extra?.text = "使用默认参数"
        s5.extra?.setOnClickListener {
            ArcCalibrator.cancel()
            calibrationOk = true
            calibrationMessage = "已保留当前几何参数（唤出系统手势时会自动对齐），也可在「拱形与按钮」页重新校准"
            refresh()
        }
        steps.add(s5); box.addView(s5.card)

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
        calibrationMessage = "校准中：请从屏幕左下/右下角唤出 Flyme 原生手势，保持七个图标不动（持续尝试，不会超时）…"
        refresh()
        ArcCalibrator.start { result ->
            calibrationOk = result.ok
            calibrationMessage = if (result.ok) "✓ ${result.message}（已按新几何重绘）"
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
        val monitorOk = LogcatMonitorService.isRunning
        val a11yOk = isAccessibilityEnabled(activity)

        updateStep(steps.getOrNull(0), shizukuOk,
            if (shizukuOk) "✓ 已授权，可用 shell 读取系统日志"
            else "○ 未授权（请先启动 Shizuku Manager 并允许本应用）")
        updateStep(steps.getOrNull(1), overlayOk,
            if (overlayOk) "✓ 已授予悬浮窗权限" else "○ 未授予，辅助按钮无法显示")
        updateStep(steps.getOrNull(2), monitorOk,
            if (monitorOk) "✓ 日志监听运行中" else "○ 未启动日志监听")
        updateStep(steps.getOrNull(3), a11yOk || skipA11y,
            when {
                a11yOk -> "✓ 已开启，可实时读取原生按钮节点"
                skipA11y -> "○ 已跳过，将改用 Shell 读取界面节点"
                else -> "○ 未开启（推荐，可跳过）"
            })
        steps.getOrNull(3)?.extra?.visibility = if (a11yOk) View.GONE else View.VISIBLE
        if (ArcCalibrator.isPending && !calibrationOk) {
            calibrationMessage = "校准中｜${ArcCalibrator.statusText}"
        }
        val step5Ok = calibrationOk
        updateStep(steps.getOrNull(4), step5Ok, calibrationMessage)
        steps.getOrNull(4)?.action?.text =
            if (ArcCalibrator.isPending) "校准中（持续监听手势）…" else "开启持续校准"

        val s = SettingsStore.get()
        val geo = ArcLayout.defaultGeometry(s,
            OverlayController.screenSize(activity).first, OverlayController.screenSize(activity).second)
        geometryText?.text = buildString {
            append("圆心比例：(${s.arcCenterXRatio.toString().take(7)}, ${s.arcCenterYRatio.toString().take(7)})\n")
            append("外弧基准半径：${geo.radius.roundToInt()}px（屏宽比例 ${s.arcRadiusRatio.toString().take(7)}）\n")
            append("角度：${geo.startAngle.roundToInt()}° ~ ${geo.endAngle.roundToInt()}°\n")
            append("状态：${if (s.calibrated) "已自动对齐（${s.calibratedNodeCount} 个系统图标）" else "默认几何（唤出一次手势会自动实测对齐）"}")
        }
        finishButton?.text = if (shizukuOk && overlayOk && monitorOk && (step5Ok || !ArcCalibrator.isPending))
            "完成引导，开始使用" else "跳过剩余引导，进入主界面"

        // 前 3 步齐备后自动进入第 5 步等待校准，无需再点一次按钮
        if (!autoArmed && !calibrationOk && shizukuOk && overlayOk && monitorOk) {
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

