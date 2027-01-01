package com.flyme.gesturearch

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 可视化编辑轮盘：与「轮盘预览」一样直接以悬浮窗覆盖在屏幕上（不切换页面），
 * 按真实轮盘几何位置绘制三列同心圆图标：
 * - 第 3 列（内侧）与第 1 列（外侧）有剩余容量时在下一个空位显示＋号，第 1 列为空时也显示＋号，满员后不再显示；
 * - 点击＋号添加、点击图标编辑（进入动作设置页），返回后恢复悬浮编辑层；
 * - 右下角绿色 ✓ 完成并关闭悬浮窗（系统返回键同样可关闭）。
 * 无悬浮窗通道（未授予悬浮窗权限且无障碍未开启）时降级为页面内编辑，保证仍可用。
 */
object WheelVisualEditor {

    private var hostView: View? = null
    private var hostWm: WindowManager? = null

    @Volatile
    var isShowing = false
        private set

    private fun dp(c: Context, v: Float): Int = (v * c.resources.displayMetrics.density).roundToInt()

    /** 关闭编辑悬浮窗（重复调用安全） */
    fun dismiss() {
        val v = hostView
        val wm = hostWm
        hostView = null
        hostWm = null
        isShowing = false
        if (v != null && wm != null) runCatching { wm.removeViewImmediate(v) }
    }

    private fun statusBarHeight(c: Context): Int {
        val id = c.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) c.resources.getDimensionPixelSize(id) else dp(c, 28f)
    }

    /** 与轮盘预览一致：用悬浮窗在真实手势弧位置显示可编辑轮盘 */
    fun open(activity: MainActivity) {
        dismiss()
        val host = OverlayController.resolveHostSimple()
        if (host == null) {
            EventHub.log("轮盘编辑", "WARN", "没有可用的悬浮窗通道，临时降级为页面编辑")
            openAsPage(activity)
            return
        }
        val (hostCtx, wm, windowType) = host
        val (screenW, screenH) = OverlayController.screenSize(hostCtx)

        val root = FrameLayout(hostCtx).apply {
            setBackgroundColor(Color.argb(190, 8, 10, 14))
        }
        val canvasView = WheelCanvasView(
            hostCtx,
            realGeometry = true,
            onIcon = { zone, idx -> openSetup(activity, zone, idx, false) },
            onPlus = { zone ->
                val list = SettingsStore.get().buttonsFor(GestureSide.LEFT, zone)
                openSetup(activity, zone, list.size, true)
            },
            onDelete = { zone, idx -> deleteIcon(activity, zone, idx) }
        )
        root.addView(canvasView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val topInset = statusBarHeight(hostCtx) + dp(hostCtx, 14f)
        val header = LinearLayout(hostCtx).apply {
            orientation = LinearLayout.VERTICAL
            // 右侧留出 ✓ 按钮的位置，提示文字不被遮挡
            setPadding(dp(hostCtx, 22f), topInset, dp(hostCtx, 96f), 0)
        }
        header.addView(TextView(hostCtx).apply {
            text = "编辑轮盘内容"
            textSize = 20f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setShadowLayer(4f, 0f, 2f, Color.argb(180, 0, 0, 0))
        })
        header.addView(TextView(hostCtx).apply {
            text = "点击 ＋ 添加图标 · 点击图标编辑 · 长按图标删除 · 点击右上角 ✓ 完成（返回键取消）"
            textSize = 12f
            setTextColor(Color.argb(215, 255, 255, 255))
            setPadding(0, dp(hostCtx, 4f), 0, 0)
            setShadowLayer(4f, 0f, 2f, Color.argb(180, 0, 0, 0))
        })
        root.addView(header, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.TOP or Gravity.START })

        val done = AppUi.circleButton(hostCtx, 60f, AppUi.TEAL, "✓", AppUi.WHITE) {
            root.post { dismiss() }
        }
        root.addView(done, FrameLayout.LayoutParams(
            dp(hostCtx, 60f), dp(hostCtx, 60f)
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(0, topInset, dp(hostCtx, 20f), 0)
        })

        val lp = WindowManager.LayoutParams(
            screenW, screenH, windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        val added = runCatching { wm.addView(root, lp) }
        if (added.isFailure) {
            EventHub.log("轮盘编辑", "ERROR", "添加编辑悬浮窗失败：${added.exceptionOrNull()?.message}")
            openAsPage(activity)
            return
        }
        hostView = root
        hostWm = wm
        isShowing = true
        EventHub.log("轮盘编辑", "INFO", "以悬浮窗打开编辑轮盘（与轮盘预览同位置）")
    }

    /** 点击＋号或已有图标：先收起悬浮编辑层，再进入动作设置页面；返回时恢复悬浮编辑层 */
    private fun openSetup(activity: MainActivity, zone: ArcZone, index: Int, create: Boolean) {
        val action = {
            dismiss()
            ActionSetupPages.openActionSetup(
                activity, GestureSide.LEFT, zone, index, create,
                onReturn = { restoreAfterSetup(activity) }
            )
        }
        val host = hostView
        if (host != null) host.post(action) else action()
    }

    private fun restoreAfterSetup(activity: MainActivity) {
        if (activity.isFinishing || activity.isDestroyed) return
        activity.closeCustomPage()
        open(activity)
    }

    /** 长按已有图标（＋号除外）：删除该图标并刷新编辑画布 */
    private fun deleteIcon(activity: MainActivity, zone: ArcZone, index: Int) {
        val s = SettingsStore.get()
        val list = s.buttonsFor(GestureSide.LEFT, zone)
        if (index !in list.indices) return
        val removed = list.removeAt(index)
        SettingsStore.save()
        EventHub.log("轮盘编辑", "INFO", "长按删除图标「${removed.label}」（${zone.display} 第 ${index + 1} 个）")
        Toast.makeText(activity, "已删除「${removed.label}」", Toast.LENGTH_SHORT).show()
        if (isShowing) {
            val host = hostView
            if (host != null) host.post { open(activity) } else open(activity)
        } else {
            openAsPage(activity)
        }
    }

    /** 无悬浮窗通道时的降级：在应用内页面显示同样的编辑画布 */
    private fun openAsPage(activity: MainActivity) {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AppUi.BG)
            setPadding(dp(activity, 20f), dp(activity, 8f), dp(activity, 20f), dp(activity, 16f))
        }
        val top = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(AppUi.circleButton(activity, 40f, AppUi.CARD, "←", AppUi.ACCENT) {
            activity.closeCustomPage()
        })
        top.addView(TextView(activity).apply {
            text = "编辑轮盘内容"
            textSize = 22f
            setTextColor(AppUi.TEXT)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(activity, 12f), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(AppUi.circleButton(activity, 48f, AppUi.TEAL, "✓", AppUi.WHITE) {
            OverlayController.dismiss()
            activity.closeCustomPage()
        })
        root.addView(top)
        root.addView(TextView(activity).apply {
            text = "点击＋添加图标 · 点击图标编辑 · 长按图标删除 · 满员后不再显示＋号"
            textSize = 12f
            setTextColor(AppUi.SUB)
            setPadding(dp(activity, 4f), dp(activity, 6f), 0, dp(activity, 6f))
        })

        val frame = FrameLayout(activity)
        root.addView(frame, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val canvasView = WheelCanvasView(
            activity,
            realGeometry = false,
            onIcon = { zone, idx ->
                ActionSetupPages.openActionSetup(
                    activity, GestureSide.LEFT, zone, idx, false,
                    onReturn = { openAsPage(activity) }
                )
            },
            onPlus = { zone ->
                val s = SettingsStore.get()
                val list = s.buttonsFor(GestureSide.LEFT, zone)
                ActionSetupPages.openActionSetup(
                    activity, GestureSide.LEFT, zone, list.size, true,
                    onReturn = { openAsPage(activity) }
                )
            },
            onDelete = { zone, idx -> deleteIcon(activity, zone, idx) }
        )
        frame.addView(canvasView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        activity.showCustomPage(root)
    }

    /** 轮盘预览画布：按真实三列同心圆几何绘制图标与＋号空位 */
    private class WheelCanvasView(
        context: Context,
        private val realGeometry: Boolean,
        private val onIcon: (ArcZone, Int) -> Unit,
        private val onPlus: (ArcZone) -> Unit,
        private val onDelete: (ArcZone, Int) -> Unit
    ) : View(context) {

        private val side = GestureSide.LEFT
        private val settings = SettingsStore.get()
        private val density = context.resources.displayMetrics.density
        private val screenW: Int
        private val screenH: Int
        private val innerList = settings.buttonsFor(side, ArcZone.INNER)
        private val outerList = settings.buttonsFor(side, ArcZone.OUTER)
        private val innerCap: Int
        private val outerCap: Int
        private val iconSlots: List<ArcLayout.Slot>
        private val allSlots: List<ArcLayout.Slot>
        private val plusInner: ArcLayout.Slot?
        private val plusOuter: ArcLayout.Slot?
        private val iconRadius: Float

        private var scale = 1f
        private var tx = 0f
        private var ty = 0f
        private val iconCache = HashMap<String, Drawable?>()

        // 长按删除：按下时记录目标图标，500ms 未抬起且位移未超阈值即删除
        private val longPressHandler = Handler(Looper.getMainLooper())
        private var downX = 0f
        private var downY = 0f
        private var downIcon: Pair<ArcZone, Int>? = null
        private var longPressFired = false
        private val longPressRunnable = Runnable {
            val target = downIcon ?: return@Runnable
            longPressFired = true
            downIcon = null
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onDelete(target.first, target.second)
        }

        private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(settings.backgroundAlpha, 60, 42, 40)
        }
        private val ringStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(150, 255, 255, 255)
        }
        private val plusFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 252, 222, 218)
        }
        private val plusStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = AppUi.ACCENT
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(10f, 8f), 0f)
        }
        private val plusText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AppUi.ACCENT
            textAlign = Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        private val emojiText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
        }

        init {
            val size = OverlayController.screenSize(context)
            screenW = size.first
            screenH = size.second
            val caps = ArcLayout.ringCapacities(settings, screenW, screenH, density)
            innerCap = caps.firstOrNull() ?: 0
            outerCap = caps.drop(1).sum()
            iconSlots = ArcLayout.computeDualArcSlots(
                settings, side, screenW, screenH, density, innerList.size, outerList.size
            )
            allSlots = ArcLayout.ringSlots(settings, side, screenW, screenH, density)
            iconRadius = ICON_DIAMETER_DP * density / 2f
            plusInner = nextPlusSlot(ArcZone.INNER, innerList.size, innerCap)
            plusOuter = nextPlusSlot(ArcZone.OUTER, outerList.size, outerCap)
        }

        private fun samePoint(a: android.graphics.PointF, b: android.graphics.PointF): Boolean =
            abs(a.x - b.x) < 1f && abs(a.y - b.y) < 1f

        /** 下一个空位：优先最内环，取角度最接近中点（第 4 个系统图标射线）的空槽 */
        private fun nextPlusSlot(zone: ArcZone, count: Int, cap: Int): ArcLayout.Slot? {
            if (count >= cap) return null
            val used = iconSlots.filter { it.zone == zone }
            val free = allSlots.filter { s ->
                s.zone == zone && used.none { samePoint(it.center, s.center) }
            }
            if (free.isEmpty()) return null
            val minRing = free.minOf { it.ringIndex }
            val ringFree = free.filter { it.ringIndex == minRing }
            val geo = ArcLayout.defaultGeometry(settings, screenW, screenH)
            val mid = (geo.startAngle + geo.endAngle) / 2f
            return ringFree.minByOrNull { s ->
                val a = Math.toDegrees(
                    atan2((s.center.y - geo.cy).toDouble(), (s.center.x - geo.cx).toDouble())
                ).toFloat()
                abs(a - mid)
            }
        }

        private fun computeFit() {
            val pad = 6f * density
            val minX = allSlots.minOf { it.center.x } - iconRadius
            val maxX = allSlots.maxOf { it.center.x } + iconRadius
            val minY = allSlots.minOf { it.center.y } - iconRadius
            val maxY = allSlots.maxOf { it.center.y } + iconRadius
            val bw = (maxX - minX).coerceAtLeast(1f)
            val bh = (maxY - minY).coerceAtLeast(1f)
            val sx = (width - 2f * pad) / bw
            val sy = (height - 2f * pad) / bh
            scale = min(sx, sy).coerceAtLeast(0.05f)
            tx = (width - bw * scale) / 2f - minX * scale
            ty = (height - bh * scale) / 2f - minY * scale
        }

        /** 悬浮窗模式按屏幕真实坐标绘制（与轮盘预览位置完全一致），页面降级模式自适应缩放 */
        private fun applyTransform() {
            if (realGeometry) {
                scale = 1f
                val loc = IntArray(2)
                getLocationOnScreen(loc)
                tx = -loc[0].toFloat()
                ty = -loc[1].toFloat()
            } else {
                computeFit()
            }
        }

        private fun sx(x: Float): Float = tx + x * scale
        private fun sy(y: Float): Float = ty + y * scale

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width == 0 || height == 0 || allSlots.isEmpty()) return
            applyTransform()
            val r = iconRadius * scale
            ringStroke.strokeWidth = 1.5f * density * scale
            plusStroke.strokeWidth = 1.6f * density * scale
            plusStroke.pathEffect = android.graphics.DashPathEffect(
                floatArrayOf(6f * scale, 4f * scale), 0f
            )
            plusText.textSize = r * 1.15f
            emojiText.textSize = r * 1.05f

            for (slot in iconSlots) {
                val list = if (slot.zone == ArcZone.INNER) innerList else outerList
                val action = list.getOrNull(slot.actionIndex) ?: continue
                val cx = sx(slot.center.x)
                val cy = sy(slot.center.y)
                canvas.drawCircle(cx, cy, r, circlePaint)
                val appIcon = if (action.iconPackage.isNotBlank()) loadIcon(action.iconPackage) else null
                val lineIcon = if (appIcon == null && action.iconRes.isNotBlank())
                    ActionIcons.drawable(context, action.iconRes, android.graphics.Color.WHITE) else null
                if (appIcon != null) {
                    val pad = r * 0.16f
                    val iconR = r - pad
                    // 应用 APP 图标按圆形裁剪绘制，保持与悬浮窗轮盘一致的圆形外观
                    val save = canvas.save()
                    val clip = Path().apply { addCircle(cx, cy, iconR, Path.Direction.CW) }
                    canvas.clipPath(clip)
                    appIcon.setBounds(
                        (cx - iconR).roundToInt(), (cy - iconR).roundToInt(),
                        (cx + iconR).roundToInt(), (cy + iconR).roundToInt()
                    )
                    appIcon.draw(canvas)
                    canvas.restoreToCount(save)
                } else if (lineIcon != null) {
                    val ir = r * 0.62f
                    lineIcon.setBounds(
                        (cx - ir).roundToInt(), (cy - ir).roundToInt(),
                        (cx + ir).roundToInt(), (cy + ir).roundToInt()
                    )
                    lineIcon.draw(canvas)
                } else {
                    val glyph = action.icon.ifBlank { "✦" }
                    val baseY = cy - (emojiText.descent() + emojiText.ascent()) / 2f
                    canvas.drawText(glyph, cx, baseY, emojiText)
                }
                canvas.drawCircle(cx, cy, r, ringStroke)
            }
            for (slot in listOfNotNull(plusInner, plusOuter)) {
                val cx = sx(slot.center.x)
                val cy = sy(slot.center.y)
                canvas.drawCircle(cx, cy, r, plusFill)
                canvas.drawCircle(cx, cy, r, plusStroke)
                val baseY = cy - (plusText.descent() + plusText.ascent()) / 2f
                canvas.drawText("+", cx, baseY, plusText)
            }
        }

        private fun loadIcon(pkg: String): Drawable? {
            if (iconCache.containsKey(pkg)) return iconCache[pkg]
            val d = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
            iconCache[pkg] = d
            return d
        }

        /** 命中＋号空位：返回所属列（先判断＋号，长按＋号不删除） */
        private fun hitPlus(x: Float, y: Float): ArcZone? {
            val r = iconRadius * scale * 1.15f
            for (slot in listOfNotNull(plusInner, plusOuter)) {
                val dx = x - sx(slot.center.x)
                val dy = y - sy(slot.center.y)
                if (dx * dx + dy * dy <= r * r) return slot.zone
            }
            return null
        }

        /** 命中已绘制图标：返回（列, 索引） */
        private fun hitIcon(x: Float, y: Float): Pair<ArcZone, Int>? {
            val r = iconRadius * scale * 1.15f
            for (slot in iconSlots) {
                val list = if (slot.zone == ArcZone.INNER) innerList else outerList
                if (slot.actionIndex >= list.size) continue
                val dx = x - sx(slot.center.x)
                val dy = y - sy(slot.center.y)
                if (dx * dx + dy * dy <= r * r) return slot.zone to slot.actionIndex
            }
            return null
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    applyTransform()
                    longPressFired = false
                    downX = event.x
                    downY = event.y
                    // ＋号位不参与长按删除，只有已绘制图标才武装长按
                    downIcon = if (hitPlus(event.x, event.y) != null) null else hitIcon(event.x, event.y)
                    downIcon?.let {
                        longPressHandler.removeCallbacks(longPressRunnable)
                        longPressHandler.postDelayed(longPressRunnable, 500L)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!longPressFired && downIcon != null) {
                        val slop = 16f * density
                        if (abs(event.x - downX) > slop || abs(event.y - downY) > slop) {
                            longPressHandler.removeCallbacks(longPressRunnable)
                            downIcon = null
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    longPressHandler.removeCallbacks(longPressRunnable)
                    downIcon = null
                    if (!longPressFired) {
                        applyTransform()
                        val plus = hitPlus(event.x, event.y)
                        if (plus != null) {
                            onPlus(plus)
                        } else {
                            hitIcon(event.x, event.y)?.let { onIcon(it.first, it.second) }
                        }
                    }
                    longPressFired = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressHandler.removeCallbacks(longPressRunnable)
                    downIcon = null
                    longPressFired = false
                }
            }
            return true
        }
    }
}
