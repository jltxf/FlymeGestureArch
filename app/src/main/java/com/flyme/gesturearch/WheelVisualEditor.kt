package com.flyme.gesturearch

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 可视化编辑轮盘：以左侧轮盘预览画布展示三列同心圆图标，
 * 第 3 列（内侧）与第 1 列（外侧）有剩余容量时在下一个空位显示＋号，
 * 第 1 列为空时也会显示一个＋号，满员后不再显示。底部绿色 ✓ 完成返回。
 */
object WheelVisualEditor {

    private fun dp(c: Context, v: Float): Int = (v * c.resources.displayMetrics.density).roundToInt()

    fun open(activity: MainActivity) {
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
        })
        root.addView(top)
        root.addView(TextView(activity).apply {
            text = "点击＋添加图标 · 点击图标编辑 · 满员后不再显示＋号"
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
            onIcon = { zone, idx ->
                ActionSetupPages.openActionSetup(
                    activity, GestureSide.LEFT, zone, idx, false,
                    onReturn = { open(activity) }
                )
            },
            onPlus = { zone ->
                val s = SettingsStore.get()
                val list = s.buttonsFor(GestureSide.LEFT, zone)
                ActionSetupPages.openActionSetup(
                    activity, GestureSide.LEFT, zone, list.size, true,
                    onReturn = { open(activity) }
                )
            }
        )
        frame.addView(canvasView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(activity, 10f), 0, 0)
        }
        footer.addView(AppUi.circleButton(activity, 72f, AppUi.TEAL, "✓", AppUi.WHITE) {
            OverlayController.dismiss()
            activity.closeCustomPage()
        })
        root.addView(footer)
        activity.showCustomPage(root)
    }

    /** 轮盘预览画布：按真实三列同心圆几何绘制图标与＋号空位 */
    private class WheelCanvasView(
        context: Context,
        private val onIcon: (ArcZone, Int) -> Unit,
        private val onPlus: (ArcZone) -> Unit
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

        private fun sx(x: Float): Float = tx + x * scale
        private fun sy(y: Float): Float = ty + y * scale

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width == 0 || height == 0 || allSlots.isEmpty()) return
            computeFit()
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
                if (appIcon != null) {
                    val pad = r * 0.16f
                    appIcon.setBounds(
                        (cx - r + pad).roundToInt(), (cy - r + pad).roundToInt(),
                        (cx + r - pad).roundToInt(), (cy + r - pad).roundToInt()
                    )
                    appIcon.draw(canvas)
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

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP) {
                val r = iconRadius * scale * 1.15f
                // 先判断＋号
                for (slot in listOfNotNull(plusInner, plusOuter)) {
                    val dx = event.x - sx(slot.center.x)
                    val dy = event.y - sy(slot.center.y)
                    if (dx * dx + dy * dy <= r * r) {
                        onPlus(slot.zone)
                        return true
                    }
                }
                for (slot in iconSlots) {
                    val list = if (slot.zone == ArcZone.INNER) innerList else outerList
                    if (slot.actionIndex >= list.size) continue
                    val dx = event.x - sx(slot.center.x)
                    val dy = event.y - sy(slot.center.y)
                    if (dx * dx + dy * dy <= r * r) {
                        onIcon(slot.zone, slot.actionIndex)
                        return true
                    }
                }
            }
            return true
        }
    }
}
