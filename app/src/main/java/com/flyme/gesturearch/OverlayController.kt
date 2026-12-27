package com.flyme.gesturearch

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * 拱形快捷按钮绘制控制器：
 * - 默认通道：SYSTEM_ALERT_WINDOW / TYPE_APPLICATION_OVERLAY（标准悬浮窗权限）
 * - 回退通道：无障碍服务 / TYPE_ACCESSIBILITY_OVERLAY（当悬浮窗权限未授予或设置里切换时）
 *
 * 每个按钮一个紧贴按钮大小的独立窗口，按钮间隙和拱形空白完全不在本应用窗口范围内，
 * 触摸直接落到下层 Flyme 原生手势面板，使其能正常响应「点击空白」。
 * 所有窗口操作统一在主线程同步执行，避免残留与闪烁。
 */
private data class OverlayWindow(val view: View, val lp: WindowManager.LayoutParams)
private data class RenderItem(
    val center: PointF,
    val action: QuickAction?,
    val slot: ArcLayout.Slot?,
    val isPlus: Boolean
)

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
                              detectedCenters: List<PointF>?, preview: Boolean = false) {
        val settings = SettingsStore.get()
        if (!settings.enabled) return
        val host = resolveHostSimple()
        if (host == null) {
            EventHub.log("悬浮窗", "ERROR",
                "无可用绘制通道：请开启「显示在其他应用上层」权限，或开启无障碍服务作为回退")
            return
        }
        val (hostContext, wm, windowType) = host
        val (screenW, screenH) = screenSize(hostContext)
        val density = hostContext.resources.displayMetrics.density
        val items = buildRenderItems(settings, side, screenW, screenH, density, actions, detectedCenters, preview)
        if (items.isEmpty()) return
        dismissInternal()
        lastSide = side
        lastWm = wm
        lastWindowType = windowType
        val diameter = (settings.buttonDiameterDp * density).roundToInt()
        val winW = diameter + (16f * density).roundToInt()
        val labelH = 0   // 辅助按钮固定只显示图标，不再提供文字标签选项
        val winH = diameter + labelH + (8f * density).roundToInt()

        // 先构建并添加全部窗口（先保持 INVISIBLE），全部成功后再统一显示，避免逐个窗口出现造成闪动
        val pending = ArrayList<OverlayWindow>()
        for (item in items) {
            val btn = if (item.isPlus) {
                buildPlusView(hostContext, item.slot, side, diameter, labelH, settings)
            } else {
                buildButtonView(hostContext, item.action!!, diameter, labelH, settings)
            }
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
                pending.add(OverlayWindow(btn, lp))
            } else {
                EventHub.log("悬浮窗", "ERROR", "添加增强按钮失败：${added.exceptionOrNull()?.message}")
                pending.forEach { runCatching { wm.removeViewImmediate(it.view) } }
                isShowing = false
                return
            }
        }
        overlays.addAll(pending)
        isShowing = true
        for (item in pending) {
            val btn = item.view
            btn.visibility = View.VISIBLE
            if (settings.animationDurationMs > 0L) {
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
        val plusCount = items.count { it.isPlus }
        EventHub.log("悬浮窗", "INFO",
            "[$channel] 显示 ${side.display} 按钮 ×${items.size}（含 + 号 $plusCount），模式 ${settings.layoutMode}")
    }

    private fun buildRenderItems(
        settings: AppSettings, side: GestureSide, screenW: Int, screenH: Int, density: Float,
        fallbackActions: List<QuickAction>, detectedCenters: List<PointF>?, preview: Boolean = false
    ): List<RenderItem> {
        if (!settings.plusMode) {
            val enabled = fallbackActions.filter { it.enabled }.take(settings.buttonCount)
            val positions = ArcLayout.computePositions(
                settings, side, screenW, screenH, density, enabled.size, detectedCenters
            )
            return enabled.mapIndexed { i, a ->
                RenderItem(positions[i], a, null, false)
            }
        }
        // 「按应用区分轮盘组」已关闭：plusMode 下恒定使用统一的内/外弧按钮组
        val inner = settings.buttonsFor(side, ArcZone.INNER).filter { it.enabled }
        val outer = settings.buttonsFor(side, ArcZone.OUTER).filter { it.enabled }
        // 轮盘组预览只显示已添加图标，不显示＋号入口（＋号入口移到轮盘组管理页）
        val slots = ArcLayout.computeDualArcSlots(
            settings, side, screenW, screenH, density, inner.size, outer.size, includePlus = !preview
        )
        val shownInner = slots.count { it.zone == ArcZone.INNER && !it.isPlus }
        val shownOuter = slots.count { it.zone == ArcZone.OUTER && !it.isPlus }
        if (shownInner < inner.size || shownOuter < outer.size) {
            EventHub.log("悬浮窗", "WARN",
                "屏幕安全区不足：内弧 $shownInner/${inner.size}、外弧 $shownOuter/${outer.size} 个可绘制，建议调小辅助图标直径")
        } else {
            EventHub.log("悬浮窗", "DEBUG",
                "轮盘槽位（直径 ${settings.buttonDiameterDp}dp）：内弧 $shownInner/${inner.size}、外弧 $shownOuter/${outer.size}")
        }
        return slots.mapNotNull { slot ->
            val list = if (slot.zone == ArcZone.INNER) inner else outer
            if (slot.isPlus) {
                RenderItem(slot.center, null, slot, true)
            } else {
                val action = list.getOrNull(slot.actionIndex) ?: return@mapNotNull null
                RenderItem(slot.center, action, slot, false)
            }
        }
    }

    private fun buildPlusView(
        context: Context, slot: ArcLayout.Slot?, side: GestureSide,
        diameter: Int, labelH: Int, settings: AppSettings
    ): View {
        val density = context.resources.displayMetrics.density
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
        }
        val circle = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(diameter, diameter)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(220, 245, 235, 230))
                setStroke((1.5f * density).roundToInt(), Color.argb(200, 180, 90, 80))
            }
        }
        circle.addView(TextView(context).apply {
            text = "＋"
            textSize = minOf(26f, diameter / density * 0.46f)
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(160, 70, 60))
        }, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER
        ))
        container.addView(circle)
        if (labelH > 0) {
            container.addView(TextView(context).apply {
                text = "添加"
                textSize = 10f
                gravity = Gravity.CENTER_HORIZONTAL
                setTextColor(Color.WHITE)
                setShadowLayer(2f, 0f, 1f, Color.BLACK)
                maxLines = 1
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, labelH))
        }
        container.setOnTouchListener { _, ev ->
            when (ev.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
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
            GestureCoordinator.onActionClicked("添加图标")
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("edit_zone", (slot?.zone ?: ArcZone.INNER).name)
                putExtra("edit_side", side.name)
                putExtra("edit_index", slot?.actionIndex ?: 0)
                putExtra("edit_create", true)
            }
            EventHub.log("悬浮窗", "INFO",
                "＋号 -> 打开动作设置（${slot?.zone?.display ?: ArcZone.INNER.display}，位置 ${slot?.actionIndex ?: 0}）")
            runCatching { context.startActivity(intent) }
                .onFailure { EventHub.log("悬浮窗", "ERROR", "打开动作设置失败：${it.message}") }
        }
        return container
    }

    /** 默认立即移除全部按钮窗口，窗口操作统一在主线程执行 */
    fun dismiss(immediate: Boolean = true) {
        runOnMain { dismissInternal(immediate) }
    }

    private fun dismissInternal(immediate: Boolean = true) {
        if (overlays.isEmpty()) return
        val current = overlays.toList()
        overlays.clear()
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
        container.setOnTouchListener { _, ev ->
            when (ev.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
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
            GestureCoordinator.onActionClicked(action.label)
            val effective = if (action.smallWindow &&
                (action.type == ActionType.OPEN_APP || action.type == ActionType.OPEN_APP_SMALL_WINDOW)) {
                action.copyAction().apply { type = ActionType.OPEN_APP_SMALL_WINDOW }
            } else action
            ActionExecutor.execute(context, effective)
        }
        container.setOnLongClickListener {
            if (action.longPressType == ActionType.NONE) return@setOnLongClickListener false
            GestureCoordinator.onActionClicked(action.label)
            ActionExecutor.execute(context, QuickAction(
                action.label, action.icon, action.longPressType, action.longPressValue, true
            ))
            true
        }
        return container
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
