package com.flyme.gesturearch

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 拱形快捷按钮绘制控制器：
 * - 默认通道：SYSTEM_ALERT_WINDOW / TYPE_APPLICATION_OVERLAY（标准悬浮窗权限）
 * - 回退通道：无障碍服务 / TYPE_ACCESSIBILITY_OVERLAY（当悬浮窗权限未授予或设置里切换时）
 *
 * 每个按钮一个紧贴按钮大小的独立窗口，按钮间隙和拱形空白完全不在本应用窗口范围内，
 * 触摸直接落到下层 Flyme 原生手势面板，使其能正常响应「点击空白」。
 * 所有窗口操作统一在主线程同步执行，避免残留与闪烁。
 */
private class CenterHolder(var center: PointF)
private data class OverlayWindow(
    val view: View, val lp: WindowManager.LayoutParams, val centerHolder: CenterHolder
)
private data class RenderItem(val center: PointF, val action: QuickAction)

object OverlayController {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val overlays = mutableListOf<OverlayWindow>()
    private var lastWm: WindowManager? = null
    private var lastWindowType = 0
    private var fallbackService: AccessibilityService? = null
    private var pinned: Pair<View, WindowManager.LayoutParams>? = null

    @Volatile var isShowing = false
        private set
    @Volatile var lastSide: GestureSide? = null
        private set
    @Volatile var buttonPressed = false
        private set
    @Volatile var lastButtonDownMs = 0L
        private set
    private var lastActions: List<QuickAction> = emptyList()
    private var lastDetectedCenters: List<PointF>? = null
    private var lastPreview = false
    /** 当前已绘制的按钮中心与动作，供系统拦截触摸时按日志坐标命中 */
    @Volatile private var renderedItems: List<RenderItem> = emptyList()

    fun registerFallbackService(service: AccessibilityService?) {
        fallbackService = service
    }

    /** 当前实际使用的绘制通道（供状态页展示） */
    fun currentChannel(): String = when (lastWindowType) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY -> "悬浮窗权限"
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY -> "无障碍悬浮窗"
        else -> if (SettingsStore.get().overlayMode == "ALERT_WINDOW") "悬浮窗权限" else "无障碍悬浮窗"
    }

    fun screenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }

    /** 返回当前可用的窗口宿主；悬浮窗权限优先，未授予时回退无障碍通道 */
    internal fun resolveHostSimple(): Triple<Context, WindowManager, Int>? {
        val mode = SettingsStore.get().overlayMode
        val appCtx = App.appContext
        if (mode == "ALERT_WINDOW" && Settings.canDrawOverlays(appCtx)) {
            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val type = if (Build.VERSION.SDK_INT >= 26)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE
            return Triple(appCtx, wm, type)
        }
        val svc = fallbackService
        if (svc != null) {
            val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            return Triple(svc, wm, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        }
        return null
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block()
        else mainHandler.post(block)
    }

    fun show(context: Context, side: GestureSide, actions: List<QuickAction>,
             detectedCenters: List<PointF>?, preview: Boolean = false) {
        runOnMain { showInternal(context, side, actions, detectedCenters, preview) }
    }

    private fun showInternal(context: Context, side: GestureSide, actions: List<QuickAction>,
                              detectedCenters: List<PointF>?, preview: Boolean = false,
                              skipIntro: Boolean = false) {
        val settings = SettingsStore.get()
        if (!settings.enabled) return
        lastActions = actions
        lastDetectedCenters = detectedCenters
        lastPreview = preview
        val host = resolveHostSimple()
        if (host == null) {
            EventHub.log("悬浮窗", "ERROR",
                "无可用绘制通道：请开启「显示在其他应用上层」权限，或开启无障碍服务作为回退")
            return
        }
        val (hostContext, wm, windowType) = host
        val (screenW, screenH) = screenSize(hostContext)
        val density = hostContext.resources.displayMetrics.density
        // 首次绘制优先直接采用已记忆的弧度/圆心/半径，不再用错位兜底先画一次
        if (ArcLayout.liveGeometry == null) {
            ArcLayout.liveGeometry = ArcMemory.remembered(screenW, screenH)
        }
        val items = buildRenderItems(settings, side, screenW, screenH, density, actions, detectedCenters)
        if (items.isEmpty()) return
        dismissInternal()
        lastSide = side
        lastWm = wm
        lastWindowType = windowType
        val diameter = (ICON_DIAMETER_DP * density).roundToInt()
        val winW = diameter + (16f * density).roundToInt()
        val labelH = 0   // 辅助按钮固定只显示图标，不再提供文字标签选项
        val winH = diameter + labelH + (8f * density).roundToInt()

        // 先构建并添加全部窗口（先保持 INVISIBLE），全部成功后再统一显示，避免逐个窗口出现造成闪动
        val pending = ArrayList<OverlayWindow>()
        for (item in items) {
            val centerHolder = CenterHolder(item.center)
            val btn = buildButtonView(hostContext, wm, windowType, centerHolder, item.action, diameter, labelH, settings)
            btn.visibility = View.INVISIBLE
            val lp = WindowManager.LayoutParams(
                winW, winH, windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (item.center.x - winW / 2f).roundToInt()
                y = (item.center.y - diameter / 2f).roundToInt()
            }
            val added = runCatching { wm.addView(btn, lp) }
            if (added.isSuccess) {
                pending.add(OverlayWindow(btn, lp, centerHolder))
            } else {
                EventHub.log("悬浮窗", "ERROR", "添加增强按钮失败：${added.exceptionOrNull()?.message}")
                pending.forEach { runCatching { wm.removeViewImmediate(it.view) } }
                isShowing = false
                return
            }
        }
        overlays.addAll(pending)
        renderedItems = items
        isShowing = true
        for (item in pending) {
            val btn = item.view
            btn.visibility = View.VISIBLE
            if (!skipIntro && settings.animationDurationMs > 0L) {
                btn.alpha = 0f
                btn.scaleX = 0.9f
                btn.scaleY = 0.9f
                btn.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(settings.animationDurationMs).start()
            } else {
                btn.alpha = 1f
                btn.scaleX = 1f
                btn.scaleY = 1f
            }
        }
        val channel = if (windowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            "悬浮窗权限" else "无障碍悬浮窗"
        EventHub.log("悬浮窗", "INFO",
            "[$channel] ${if (preview) "预览" else "显示"} ${side.display} 按钮 ×${items.size}（三列同心圆，以系统第 4 个图标为基点，无＋号），模式 ${settings.layoutMode}")
    }

    private fun buildRenderItems(
        settings: AppSettings, side: GestureSide, screenW: Int, screenH: Int, density: Float,
        fallbackActions: List<QuickAction>, detectedCenters: List<PointF>?
    ): List<RenderItem> {
        // 每次绘制轮盘时先按最近采样的系统手势图标节点实时计算圆心/半径/弧度，
        // 再由 ArcLayout 按既定间隔推导列一/列三/扩张环，横竖屏与不同屏幕比例共用同一套算法
        ArcCalibrator.syncFromCache(screenW, screenH, density)
        if (!settings.plusMode) {
            val enabled = fallbackActions.filter { it.enabled }.take(settings.buttonCount)
            val positions = ArcLayout.computePositions(
                settings, side, screenW, screenH, density, enabled.size, detectedCenters
            )
            return enabled.mapIndexed { i, a -> RenderItem(positions[i], a) }
        }
        // 「按应用区分轮盘组」已关闭：恒定使用统一的一级/二级轮盘图标组
        val inner = settings.buttonsFor(side, ArcZone.INNER).filter { it.enabled }
        val outer = settings.buttonsFor(side, ArcZone.OUTER).filter { it.enabled }
        // 实际显示与预览都只画已添加图标：＋号入口只在「轮盘组管理」页
        val slots = ArcLayout.computeDualArcSlots(
            settings, side, screenW, screenH, density, inner.size, outer.size
        )
        val shownInner = slots.count { it.zone == ArcZone.INNER }
        val shownOuter = slots.count { it.zone == ArcZone.OUTER }
        if (shownInner < inner.size || shownOuter < outer.size) {
            EventHub.log("悬浮窗", "WARN",
                "三列槽位不足：第 3 列 $shownInner/${inner.size}、第 1 列 $shownOuter/${outer.size} 个可绘制；" +
                        ArcLayout.describeGeometry(settings, screenW, screenH, density))
        } else {
            EventHub.log("悬浮窗", "DEBUG",
                "三列槽位（图标直径固定 ${ICON_DIAMETER_DP}dp）：第 3 列 $shownInner/${inner.size}、第 1 列 $shownOuter/${outer.size}；" +
                        ArcLayout.describeGeometry(settings, screenW, screenH, density))
        }
        return slots.mapNotNull { slot ->
            val list = if (slot.zone == ArcZone.INNER) inner else outer
            val action = list.getOrNull(slot.actionIndex) ?: return@mapNotNull null
            RenderItem(slot.center, action)
        }
    }

    /** 几何参数确有变化后，已显示的增强按钮原地移动窗口位置（不移除/重建窗口，杜绝消失再显示） */
    fun refreshGeometry() {
        runOnMain {
            val side = lastSide ?: return@runOnMain
            if (!isShowing) return@runOnMain
            val settings = SettingsStore.get()
            val (screenW, screenH) = screenSize(App.appContext)
            val density = App.appContext.resources.displayMetrics.density
            val items = buildRenderItems(settings, side, screenW, screenH, density, lastActions, lastDetectedCenters)
            if (items.isEmpty()) return@runOnMain
            val wm = lastWm
            if (wm != null && items.size == overlays.size) {
                val diameter = (ICON_DIAMETER_DP * density).roundToInt()
                val winW = diameter + (16f * density).roundToInt()
                for (i in items.indices) {
                    val ow = overlays[i]
                    ow.lp.x = (items[i].center.x - winW / 2f).roundToInt()
                    ow.lp.y = (items[i].center.y - diameter / 2f).roundToInt()
                    ow.centerHolder.center = items[i].center
                    runCatching { wm.updateViewLayout(ow.view, ow.lp) }
                }
                renderedItems = items
                EventHub.log("悬浮窗", "DEBUG", "几何更新：${items.size} 个按钮原地移动，不重建窗口")
                return@runOnMain
            }
            showInternal(App.appContext, side, lastActions, lastDetectedCenters, lastPreview, skipIntro = true)
        }
    }

    /** 默认立即移除全部按钮窗口，窗口操作统一在主线程执行 */
    fun dismiss(immediate: Boolean = true) {
        runOnMain { dismissInternal(immediate) }
    }

    private fun dismissInternal(immediate: Boolean = true) {
        if (overlays.isEmpty()) return
        val current = overlays.toList()
        overlays.clear()
        renderedItems = emptyList()
        isShowing = false
        lastSide = null
        val wm = lastWm
            ?: (current.first().view.context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
        val duration = if (immediate) 0L else SettingsStore.get().animationDurationMs
        for (item in current) {
            val view = item.view
            if (duration <= 0L || wm == null) {
                runCatching { view.animate().cancel() }
                runCatching { wm?.removeViewImmediate(view) }
            } else {
                view.animate().alpha(0f).setDuration(duration)
                    .withEndAction { runCatching { wm.removeViewImmediate(view) } }.start()
                mainHandler.postDelayed({ runCatching { wm.removeViewImmediate(view) } }, duration + 200)
            }
        }
    }

    private fun buildButtonView(
        context: Context,
        wm: WindowManager,
        windowType: Int,
        centerHolder: CenterHolder,
        action: QuickAction,
        diameter: Int,
        labelH: Int,
        settings: AppSettings
    ): View {
        val density = context.resources.displayMetrics.density
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
        }
        val iconPadding = (settings.iconPaddingDp * density).roundToInt()
        val circle = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(diameter, diameter)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(settings.backgroundAlpha, 60, 42, 40))
                setStroke((1.5f * density).roundToInt(), Color.argb(140, 255, 255, 255))
            }
        }
        val appIcon = if (action.iconPackage.isNotBlank()) runCatching {
            context.packageManager.getApplicationIcon(action.iconPackage)
        }.getOrNull() else null
        if (appIcon != null) {
            circle.addView(ImageView(context).apply { setImageDrawable(appIcon) }, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER
            ).apply { setMargins(iconPadding / 2, iconPadding / 2, iconPadding / 2, iconPadding / 2) })
        } else if (action.iconRes.isNotBlank() && ActionIcons.res(action.iconRes) != 0) {
            val inner = (diameter * 0.62f).roundToInt()
            circle.addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = action.label
                ActionIcons.apply(this, action.iconRes, Color.WHITE)
            }, FrameLayout.LayoutParams(inner, inner, Gravity.CENTER))
        } else {
            val icon = TextView(context).apply {
                text = action.icon.ifBlank { "✦" }
                textSize = minOf(18f, diameter / density * 0.42f)
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
            }
            circle.addView(icon, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER
            ).apply { setMargins(iconPadding / 3, iconPadding / 3, iconPadding / 3, iconPadding / 3) })
        }
        container.addView(circle)

        if (labelH > 0) {
            val label = TextView(context).apply {
                text = action.label
                textSize = 10f
                gravity = Gravity.CENTER_HORIZONTAL
                setTextColor(Color.WHITE)
                setShadowLayer(2f, 0f, 1f, Color.BLACK)
                maxLines = 1
            }
            container.addView(label, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, labelH
            ))
        }
        var longPressFeedbackFired = false
        container.setOnTouchListener { _, ev ->
            when (ev.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    longPressFeedbackFired = false
                    buttonPressed = true
                    lastButtonDownMs = System.currentTimeMillis()
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    val downAt = lastButtonDownMs
                    mainHandler.postDelayed({
                        if (lastButtonDownMs == downAt) buttonPressed = false
                    }, 150)
                }
            }
            false
        }
        container.setOnClickListener {
            triggerAction(action, centerHolder.center, context, playFeedback = !longPressFeedbackFired)
        }
        container.setOnLongClickListener {
            longPressFeedbackFired = true
            playTapFeedback(context, wm, windowType, centerHolder.center, diameter)
            if (action.longPressType == ActionType.NONE) {
                if (SettingsStore.get().iconRunLog) {
                    EventHub.log("图标", "DEBUG", "长按「${action.label}」未配置长按动作")
                }
                return@setOnLongClickListener false
            }
            triggerAction(
                QuickAction(action.label, action.icon, action.longPressType, action.longPressValue, true),
                centerHolder.center, context, playFeedback = false, source = "长按"
            )
            true
        }
        return container
    }

    /**
     * 系统手势面板显示期间，Flyme 会拦截部分落在轮盘内环的触摸（logcat 中
     * interceptMotionBeforeQueueing result=[1]、mActionNotpassToUser=true），
     * 悬浮窗 View 收不到 ACTION_DOWN/UP。此时用系统日志里的 MotionEvent 坐标命中已绘制的按钮。
     */
    fun hitTest(x: Float, y: Float): Pair<PointF, QuickAction>? {
        if (!isShowing || lastPreview) return null
        val density = App.appContext.resources.displayMetrics.density
        val radius = ICON_DIAMETER_DP * density / 2f + 6f * density
        val maxDist2 = radius * radius
        var best: RenderItem? = null
        var bestDist2 = Float.MAX_VALUE
        for (item in renderedItems) {
            val dx = item.center.x - x
            val dy = item.center.y - y
            val d2 = dx * dx + dy * dy
            if (d2 <= maxDist2 && d2 < bestDist2) {
                bestDist2 = d2
                best = item
            }
        }
        return best?.let { it.center to it.action }
    }

    /** 点击未命中时的诊断描述：已绘制图标数、命中半径与最近图标距离，便于排查“点击图标没反应” */
    fun describeNearest(x: Float, y: Float): String {
        val density = App.appContext.resources.displayMetrics.density
        val radius = ICON_DIAMETER_DP * density / 2f + 6f * density
        var nearest: RenderItem? = null
        var bestDist = Float.MAX_VALUE
        for (item in renderedItems) {
            val d = sqrt((item.center.x - x).toDouble() * (item.center.x - x) +
                (item.center.y - y).toDouble() * (item.center.y - y)).toFloat()
            if (d < bestDist) {
                bestDist = d
                nearest = item
            }
        }
        val near = nearest?.let {
            "最近「${it.action.label}」中心(${it.center.x.roundToInt()},${it.center.y.roundToInt()}) 距离 ${bestDist.roundToInt()}px"
        } ?: "无已绘制图标"
        return "已绘制 ${renderedItems.size} 个，命中半径 ${radius.roundToInt()}px，$near"
    }

    /** 按钮点击的统一执行入口：白圈+震动反馈、收起轮盘、执行动作 */
    fun triggerAction(
        action: QuickAction, center: PointF, context: Context,
        playFeedback: Boolean = true, source: String = "悬浮窗点击"
    ) {
        if (SettingsStore.get().iconRunLog) {
            EventHub.log("图标", "INFO",
                "点击「${action.label}」来源=$source 坐标(${center.x.roundToInt()},${center.y.roundToInt()}) " +
                    "动作=${action.type.name} 参数=${action.value.take(80)} " +
                    "反馈=${if (playFeedback) "白圈+震动" else "无"}")
        }
        if (playFeedback) {
            val wm = lastWm
            val type = lastWindowType
            if (wm != null && type != 0) {
                val diameter = (ICON_DIAMETER_DP * context.resources.displayMetrics.density).roundToInt()
                playTapFeedback(context, wm, type, center, diameter)
            }
        }
        GestureCoordinator.onActionClicked(action.label)
        val effective = if (action.smallWindow &&
            (action.type == ActionType.OPEN_APP || action.type == ActionType.OPEN_APP_SMALL_WINDOW)) {
            action.copyAction().apply { type = ActionType.OPEN_APP_SMALL_WINDOW }
        } else action
        ActionExecutor.execute(context, effective)
    }

    /** 点击图标反馈：白圈从图标边缘放大淡出 + 短促震动；独立非触摸窗口，按钮收起后动画继续播完 */
    private fun playTapFeedback(
        context: Context,
        wm: WindowManager,
        windowType: Int,
        center: PointF,
        diameter: Int
    ) {
        vibrateTap(context)
        runCatching {
            val density = context.resources.displayMetrics.density
            val startRadius = diameter * 0.5f - 1.5f * density
            // 白圈最大直径 = 图标直径 + 约 1mm（半径各多出约 3.15dp）
            val endRadius = diameter * 0.5f + 3.15f * density
            val size = (endRadius * 2f + 4f * density).roundToInt()
            val ripple = TapRippleView(context, startRadius.coerceAtLeast(0f), endRadius)
            val lp = WindowManager.LayoutParams(
                size, size, windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (center.x - size / 2f).roundToInt()
                y = (center.y - size / 2f).roundToInt()
            }
            wm.addView(ripple, lp)
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 280L
                interpolator = DecelerateInterpolator(1.4f)
                addUpdateListener { ripple.progress = it.animatedValue as Float }
                addListener(object : AnimatorListenerAdapter() {
                    private var removed = false
                    private fun removeOnce() {
                        if (removed) return
                        removed = true
                        mainHandler.post { runCatching { wm.removeViewImmediate(ripple) } }
                    }
                    override fun onAnimationEnd(animation: Animator) = removeOnce()
                    override fun onAnimationCancel(animation: Animator) = removeOnce()
                })
            }
            anim.start()
        }.onFailure { EventHub.log("悬浮窗", "DEBUG", "点击反馈动画失败：${it.message}") }
    }

    private fun vibrateTap(context: Context) {
        runCatching {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator == null || !vibrator.hasVibrator()) return
            vibrator.vibrate(VibrationEffect.createOneShot(20L, 150))
        }.onFailure { /* 无马达或权限受限时静默忽略 */ }
    }

    /** 点击后的白圈扩散视图：从图标边缘放大到「图标 + 约 1mm」直径，同时变细并淡出 */
    private class TapRippleView(
        context: Context,
        private val startRadius: Float,
        private val endRadius: Float
    ) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeCap = Paint.Cap.ROUND
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }

        var progress: Float = 0f
            set(value) {
                field = value.coerceIn(0f, 1f)
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            val t = progress
            if (t <= 0f || t >= 1f) return
            val eased = 1f - (1f - t) * (1f - t)
            val radius = startRadius + (endRadius - startRadius) * eased
            val cx = width / 2f
            val cy = height / 2f
            // 贴着图标边缘的柔和白光，随扩散快速消失
            glowPaint.alpha = ((1f - t) * 110f).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, radius * 0.92f, glowPaint)
            // 主白圈：由粗变细并向外淡出
            ringPaint.alpha = ((1f - t) * 235f).toInt().coerceIn(0, 255)
            ringPaint.strokeWidth = (2.8f - 1.6f * t) * density
            canvas.drawCircle(cx, cy, radius, ringPaint)
        }
    }

    fun showPinnedNote(context: Context, text: String) {
        mainHandler.post {
            val host = resolveHostSimple() ?: return@post
            val (hostContext, wm, windowType) = host
            pinned?.let { runCatching {
                (it.first.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(it.first)
            } }
            val density = hostContext.resources.displayMetrics.density
            val (w, h) = screenSize(hostContext)
            val tv = TextView(hostContext).apply {
                this.text = "📌 $text\n（点击关闭）"
                setTextColor(Color.WHITE)
                textSize = 13f
                setPadding((16f * density).roundToInt(), (12f * density).roundToInt(),
                    (16f * density).roundToInt(), (12f * density).roundToInt())
                background = GradientDrawable().apply {
                    cornerRadius = 12f * density
                    setColor(Color.argb(235, 96, 70, 62))
                    setStroke((1f * density).roundToInt(), Color.argb(160, 96, 165, 250))
                }
                setOnClickListener {
                    runCatching { wm.removeView(this) }
                    pinned = null
                }
            }
            val lp = WindowManager.LayoutParams(
                (w * 0.7f).roundToInt(), WindowManager.LayoutParams.WRAP_CONTENT, windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (w * 0.15f).roundToInt()
                y = (h * 0.12f).roundToInt()
            }
            runCatching {
                wm.addView(tv, lp)
                pinned = tv to lp
            }.onFailure { EventHub.log("便签", "ERROR", "显示便签失败：${it.message}") }
        }
    }
}
