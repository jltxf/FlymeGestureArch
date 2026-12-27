package com.flyme.gesturearch

import android.graphics.PointF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 由 Tasker 脚本「显示原位置」的 6 个坐标拟合得到的拱形：
 * 圆心 (-67.4, 2193.4)，半径 673.7，角度 -79.7° ~ -10.6°（以 1080x2340 为基准）。
 * 右侧为左侧沿屏幕竖轴镜像，左右对称排列。
 * 当无障碍读到 Flyme 实际快捷按钮节点时，可实时重新拟合圆心/半径/角度，适配不同机型与分辨率。
 */
object ArcLayout {

    data class ArcGeometry(val cx: Float, val cy: Float, val radius: Float,
                           val startAngle: Float, val endAngle: Float)

    /** 从原生按钮中心点拟合得到的校准结果（含残差，便于判断是否可信） */
    data class CalibrationResult(
        val geometry: ArcGeometry,
        val pointCount: Int,
        val maxResidualPx: Float
    )

    /** 单个辅助手势槽位：inner=区域3，outer=区域1；isPlus 为「+」新增入口 */
    data class Slot(
        val center: PointF,
        val zone: ArcZone,
        val ringIndex: Int,
        val isPlus: Boolean,
        val actionIndex: Int
    )

    /** 外弧角度跨度：0 表示与系统图标弧同角度范围，保证三条弧平行分层 */
    private fun effectiveSweep(settings: AppSettings): Float =
        if (settings.outerSweepAngle <= 0f)
            (settings.arcEndAngle - settings.arcStartAngle).coerceAtLeast(30f)
        else settings.outerSweepAngle.coerceIn(30f, 180f)

    /** 原生系统图标弧半径（Tasker 标定 + 用户径向微调） */
    private fun nativeRadius(settings: AppSettings, radius: Float, density: Float): Float =
        max(80f * density, radius + settings.arcOffsetDp * density)

    /**
     * 布局基准格：Tasker 六点标定 / GestureEVO itemDiameter 对应的 56dp + 10dp 间隙。
     * 槽位中心只由它决定，与实际绘制的「辅助图标直径」(固定 ICON_DIAMETER_DP) 解耦：
     * 图标大小不会挪动整条弧、不会改变环间距与每环容量，也就不会出现辅助图标与系统图标交错误位。
     */
    private const val LAYOUT_BASE_DP = 56f

    private fun layoutCell(settings: AppSettings, density: Float): Float =
        (LAYOUT_BASE_DP + settings.outerGapDp) * density

    /** 内外弧相对原生图标弧的间距（固定布局格，至少 0.4 格） */
    private fun arcGap(settings: AppSettings, density: Float): Float =
        layoutCell(settings, density) * settings.dualArcGapRings.coerceIn(0.4f, 3f)

    /** 外弧每环半径步进（固定布局格 × 1.3，不随图标直径变化） */
    private fun layoutStep(settings: AppSettings, density: Float): Float =
        LAYOUT_BASE_DP * density * settings.outerRadiusStep

    /**
     * 某个半径上、屏幕安全区允许的角度区间（角落象限 -90°~0°，统一为左侧坐标系）。
     * 内弧半径比原生弧小、圆心又在屏幕外（cx<0），靠近垂直方向的槽位极易越出左边缘；
     * 以前靠「越界返回 null → continue 丢弃槽位」处理，导致内弧配置 3 个只画 2 个，且 actionIndex 错位。
     */
    private fun screenAngleRange(
        geo: ArcGeometry, radius: Float, screenW: Int, screenH: Int,
        half: Float, margin: Float
    ): Pair<Float, Float> {
        val pad = 2f                 // 额外余量，避免贴边时浮点误差被判越界
        val xMin = half + margin + pad
        val xMax = screenW - half - margin - pad
        val yMin = half + margin + pad
        val yMax = screenH - half - margin - pad
        val loX = ((xMin - geo.cx) / radius).toDouble().coerceIn(-1.0, 1.0)
        val hiX = ((xMax - geo.cx) / radius).toDouble().coerceIn(-1.0, 1.0)
        // [-180°,0°] 上 cos 单调递增：cos(a) >= loX 等价于 a >= -acos(loX)
        var low = -Math.toDegrees(acos(loX)).toFloat()
        var high = -Math.toDegrees(acos(hiX)).toFloat()
        // [-90°,0°] 上 sin 单调递增
        val loY = ((yMin - geo.cy) / radius).toDouble().coerceIn(-1.0, 1.0)
        val hiY = ((yMax - geo.cy) / radius).toDouble().coerceIn(-1.0, 1.0)
        low = maxOf(low, Math.toDegrees(asin(loY)).toFloat(), -90f)
        high = minOf(high, Math.toDegrees(asin(hiY)).toFloat(), 0f)
        return if (high <= low) low to low else low to high
    }

    /** 把期望的角度窗口裁剪到屏幕安全区，返回 (起始角, 张角)；仅内弧使用，保证固定数量的槽位一个不丢 */
    private fun ringWindow(
        geo: ArcGeometry, radius: Float, wantedStart: Float, wantedSweep: Float,
        screenW: Int, screenH: Int, half: Float, margin: Float
    ): Pair<Float, Float> {
        val (lo, hi) = screenAngleRange(geo, radius, screenW, screenH, half, margin)
        val start = wantedStart.coerceIn(lo, hi)
        val end = (wantedStart + wantedSweep).coerceIn(lo, hi)
        return start to (end - start).coerceAtLeast(0f)
    }

    /** 外弧张角起点（跟随系统图标弧中心） */
    private fun outerWantedStart(geo: ArcGeometry, sweep: Float): Float {
        val innerSpan = (geo.endAngle - geo.startAngle).coerceAtLeast(30f)
        return geo.startAngle + innerSpan / 2f - sweep / 2f
    }

    /**
     * 外弧全部可用槽位：每环按完整张角均匀取点，只剔除越界点、不重新铺开角度。
     * 若按各环裁剪后的角度窗口重新均分，外侧几环的起点/张角会与内弧、原生弧不同，
     * 三条弧不再平行，视觉上就是「辅助图标错位」。配置页容量与实际绘制共用此函数。
     */
    private fun outerSlotCenters(
        settings: AppSettings, side: GestureSide, screenW: Int, screenH: Int, density: Float
    ): List<Slot> {
        // 越界判据同样按固定布局格，保证可用槽位数不随绘制尺寸变化、已配置图标不被挪位
        val half = LAYOUT_BASE_DP * density / 2f
        val margin = 6f * density
        val cell = layoutCell(settings, density)
        val geo = defaultGeometry(settings, screenW, screenH)
        val base = nativeRadius(settings, geo.radius, density) + arcGap(settings, density)
        val sweep = effectiveSweep(settings)
        val outerStart = outerWantedStart(geo, sweep)
        val step = layoutStep(settings, density)
        val result = ArrayList<Slot>()
        var reverse = false
        for (ringIdx in 0 until settings.outerMaxRings.coerceIn(1, 6)) {
            val radius = base + ringIdx * step
            val ratio = (cell / (2f * radius)).coerceIn(0f, 1f).toDouble()
            val itemAngle = Math.toDegrees(2.0 * asin(ratio)).toFloat()
            val cap = if (itemAngle <= 0f) 0 else floor(sweep / itemAngle).toInt()
            for (i in 0 until cap) {
                val k = if (reverse) cap - 1 - i else i
                val angle = outerStart + sweep * ((k + 0.5f) / cap)
                val center = polarToScreen(geo.cx, geo.cy, radius, angle, side, screenW, screenH, half, margin)
                if (center != null) result.add(Slot(center, ArcZone.OUTER, ringIdx + 1, false, 0))
            }
            reverse = !reverse
        }
        return result
    }

    /** 按 GestureEVO BaseActionView.Ring 公式计算外弧每环容量（与实际可绘制槽位严格一致） */
    fun outerRingCapacities(settings: AppSettings, screenW: Int, screenH: Int, density: Float): List<Int> {
        val slots = outerSlotCenters(settings, GestureSide.LEFT, screenW, screenH, density)
        return (1..settings.outerMaxRings.coerceIn(1, 6)).map { r -> slots.count { it.ringIndex == r } }
    }

    /**
     * 双弧动态槽位（以 Tasker 标定的「原生六键弧」为中间基准，辅助图标分布在其上下两侧）：
     * - 区域3（INNER）：原生弧靠圆心一侧（屏幕下方），最多 innerMaxCount（默认3）个，未满时末尾附一个「+」
     * - 区域1（OUTER）：原生弧远离圆心一侧（屏幕上方），按 GestureEVO Ring 公式逐环扩展
     *   （半径步进 固定布局格*1.3，奇偶环反序），最多 outerMaxRings（默认4）环，未满时末尾附一个「+」
     * 槽位几何与图标直径解耦：直径固定为 ICON_DIAMETER_DP，位置由固定布局格决定。
     */
    fun computeDualArcSlots(
        settings: AppSettings,
        side: GestureSide,
        screenW: Int,
        screenH: Int,
        density: Float,
        innerCount: Int,
        outerCount: Int,
        includePlus: Boolean = true
    ): List<Slot> {
        val diameter = ICON_DIAMETER_DP * density
        val half = diameter / 2f
        val margin = 6f * density
        val geo = defaultGeometry(settings, screenW, screenH)
        val native = nativeRadius(settings, geo.radius, density)
        val gapPx = arcGap(settings, density)
        // 内弧/外弧分别放在原生六键弧的两侧，各隔开一个按钮格，避免与系统图标重叠
        val innerRadius = max(80f * density, native - gapPx)
        val innerSpan = (geo.endAngle - geo.startAngle).coerceAtLeast(30f)
        // 内弧先按屏幕安全区收缩角度窗口，再均匀铺开槽位：不丢弃任何已配置图标
        val layoutHalf = LAYOUT_BASE_DP * density / 2f
        val (innerStart, innerSafeSpan) = ringWindow(
            geo, innerRadius, geo.startAngle, innerSpan, screenW, screenH, layoutHalf, margin
        )
        val result = ArrayList<Slot>()

        // ① 区域3：内弧（原生弧靠圆心一侧），最多 3 个
        val innerMax = settings.innerMaxCount.coerceIn(1, 6)
        val innerVisible = innerCount.coerceIn(0, innerMax)
        val innerSlots = innerVisible + if (includePlus && innerVisible < innerMax) 1 else 0
        var innerActionIdx = 0
        for (i in 0 until innerSlots) {
            val isPlus = includePlus && i == innerVisible
            val t = if (innerSlots == 1) 0.5f else i.toFloat() / (innerSlots - 1)
            val angle = innerStart + innerSafeSpan * t
            // 内弧槽位用夹紧而非丢弃，保证 actionIndex 与配置列表严格一一对应
            val center = polarToScreenClamped(
                geo.cx, geo.cy, innerRadius, angle, side, screenW, screenH, half, margin
            )
            result.add(Slot(center, ArcZone.INNER, 0, isPlus, if (isPlus) innerVisible else innerActionIdx))
            if (!isPlus) innerActionIdx++
        }

        // ② 区域1：外弧（原生弧远离圆心一侧），GestureEVO Ring 动态容量 + 最多 4 环
        // 槽位中心由固定布局格决定，与辅助图标直径解耦，避免尺寸差异导致各环错位
        val safe = outerSlotCenters(settings, side, screenW, screenH, density)
        val outerVisible = outerCount.coerceIn(0, safe.size)
        val outerSlots = outerVisible + if (includePlus && outerVisible < safe.size) 1 else 0
        for (i in 0 until minOf(outerSlots, safe.size)) {
            val s = safe[i]
            result.add(Slot(s.center, ArcZone.OUTER, s.ringIndex, includePlus && i == outerVisible, i))
        }
        return result
    }

    /** 越界返回 null，避免多个点被裁剪到同一屏幕边缘而重叠 */
    private fun polarToScreen(
        cx: Float, cy: Float, radius: Float, angleDeg: Float,
        side: GestureSide, screenW: Int, screenH: Int, half: Float, margin: Float
    ): PointF? {
        val rad = angleDeg.toDouble() * PI / 180.0
        var x = cx + radius * cos(rad).toFloat()
        val y = cy + radius * sin(rad).toFloat()
        if (side == GestureSide.RIGHT) x = screenW - x
        if (x < half + margin || x > screenW - half - margin ||
            y < half + margin || y > screenH - half - margin) return null
        return PointF(x, y)
    }

    /** 内弧专用：屏幕安全区夹紧，绝不因越界丢弃槽位 */
    private fun polarToScreenClamped(
        cx: Float, cy: Float, radius: Float, angleDeg: Float,
        side: GestureSide, screenW: Int, screenH: Int, half: Float, margin: Float
    ): PointF {
        val rad = angleDeg.toDouble() * PI / 180.0
        var x = cx + radius * cos(rad).toFloat()
        val y = cy + radius * sin(rad).toFloat()
        if (side == GestureSide.RIGHT) x = screenW - x
        return PointF(
            x.coerceIn(half + margin, screenW - half - margin),
            y.coerceIn(half + margin, screenH - half - margin)
        )
    }

    fun defaultGeometry(settings: AppSettings, screenW: Int, screenH: Int): ArcGeometry = ArcGeometry(
        cx = screenW * settings.arcCenterXRatio,
        cy = screenH * settings.arcCenterYRatio,
        radius = screenW * settings.arcRadiusRatio,
        startAngle = settings.arcStartAngle,
        endAngle = settings.arcEndAngle
    )

    /** 根据无障碍检测到的 Flyme 按钮中心点重新拟合拱形（统一转换到左侧坐标系） */
    fun calibrate(settings: AppSettings, screenW: Int, screenH: Int,
                  detectedCenters: List<PointF>, side: GestureSide): ArcGeometry {
        val leftPoints = detectedCenters.map { p ->
            PointF(if (side == GestureSide.RIGHT) screenW - p.x else p.x, p.y)
        }
        if (leftPoints.size < 3) return defaultGeometry(settings, screenW, screenH)
        val fit = fitCircle(leftPoints) ?: return defaultGeometry(settings, screenW, screenH)
        val angles = leftPoints.map { Math.toDegrees(atan2Safe(it.y - fit.second, it.x - fit.first)).toFloat() }
        // 过滤异常离群点
        val sorted = angles.sorted()
        val a0 = sorted.first()
        val a1 = sorted.last()
        if (a1 - a0 < 20f || a1 - a0 > 160f) return defaultGeometry(settings, screenW, screenH)
        return ArcGeometry(fit.first, fit.second, fit.third, a0, a1)
    }

    fun computePositions(
        settings: AppSettings,
        side: GestureSide,
        screenW: Int,
        screenH: Int,
        density: Float,
        count: Int,
        detectedCenters: List<PointF>? = null
    ): List<PointF> {
        val n = count.coerceIn(1, 8)
        val diameter = ICON_DIAMETER_DP * density
        val half = diameter / 2f
        val margin = 8f * density

        if (settings.layoutMode == "GRID") {
            return gridPositions(settings, side, screenW, screenH, density, n, half)
        }

        // 纯日志模型：不再依赖无障碍节点拟合，直接使用 Tasker 六点标定拱形
        val geo = defaultGeometry(settings, screenW, screenH)

        val radius = nativeRadius(settings, geo.radius, density)
        val positions = ArrayList<PointF>(n)
        for (i in 0 until n) {
            val t = if (n == 1) 0.5f else i.toFloat() / (n - 1)
            val angle = geo.startAngle + (geo.endAngle - geo.startAngle) * t
            val rad = angle.toDouble() * PI / 180.0
            var x = geo.cx + radius * cos(rad).toFloat()
            val y = geo.cy + radius * sin(rad).toFloat()
            if (side == GestureSide.RIGHT) x = screenW - x
            positions.add(PointF(
                x.coerceIn(half + margin, screenW - half - margin),
                y.coerceIn(half + margin, screenH - half - margin)
            ))
        }
        return positions
    }

    /** 参考 GestureEVO WheelGridGeometry：矩形网格模式，可设置列数 */
    private fun gridPositions(
        settings: AppSettings, side: GestureSide,
        screenW: Int, screenH: Int, density: Float, count: Int, half: Float
    ): List<PointF> {
        val diameter = ICON_DIAMETER_DP * density
        val gap = 12f * density
        val cell = diameter + gap
        val columns = settings.gridColumns.coerceIn(1, 8).coerceAtMost(count)
        val rows = ceil(count.toFloat() / columns).toInt()
        val gridW = diameter + (columns - 1) * cell
        val gridH = diameter + (rows - 1) * cell
        val margin = 18f * density
        val left = if (side == GestureSide.LEFT) margin else screenW - margin - gridW
        val bottom = screenH - margin - gridH
        val result = ArrayList<PointF>(count)
        for (i in 0 until count) {
            val col = i % columns
            val row = i / columns
            val x = if (side == GestureSide.LEFT) left + col * cell + half
                    else left + (columns - 1 - col) * cell + half
            val y = bottom + (rows - 1 - row) * cell + half
            result.add(PointF(x.coerceIn(half, screenW - half), y.coerceIn(half, screenH - half)))
        }
        return result
    }

    private fun atan2Safe(y: Float, x: Float): Double = kotlin.math.atan2(y.toDouble(), x.toDouble())

    /** 带 Tasker 先验约束的校准结果 */
    data class PriorFitResult(
        val geometry: ArcGeometry,
        val pointCount: Int,
        val maxResidualPx: Float,
        val mode: String
    )

    /**
     * 以 Tasker 六点标定为先验校准：
     * 短弧上只有 4~6 个点时，无约束最小二乘圆拟合对噪声极敏感（半径/圆心会发散），
     * 因此先用先验圆弧筛选真实原生按钮点，再决定采用自由拟合，还是保留先验圆心/半径仅微调角度。
     * 仅用于校准圆心/半径/角度，不参与手势出现与消失的判定。
     */
    fun fitWithTaskerPrior(
        detectedCenters: List<PointF>,
        side: GestureSide,
        screenW: Int,
        screenH: Int,
        settings: AppSettings
    ): PriorFitResult? {
        if (detectedCenters.size < 4) return null
        val pts = detectedCenters.map { p ->
            PointF(if (side == GestureSide.RIGHT) screenW - p.x else p.x, p.y)
        }
        val prior = defaultGeometry(settings, screenW, screenH)
        val inliers = ArrayList<PointF>()
        var maxDev = 0f
        for (p in pts) {
            val dx = p.x - prior.cx
            val dy = p.y - prior.cy
            val r = sqrt(dx.toDouble() * dx + dy.toDouble() * dy).toFloat()
            val dev = abs(r - prior.radius)
            val angle = Math.toDegrees(atan2Safe(dy, dx)).toFloat()
            val withinAngle = angle >= prior.startAngle - 25f && angle <= prior.endAngle + 30f
            if (withinAngle && dev <= prior.radius * 0.28f) {
                inliers.add(p)
                maxDev = maxOf(maxDev, dev)
            }
        }
        if (inliers.size < 4) return null
        val free = fitCircle(inliers)
        val useFree = free != null &&
                free.third in prior.radius * 0.55f..prior.radius * 1.5f &&
                abs(free.first - prior.cx) <= screenW * 0.45f &&
                abs(free.second - prior.cy) <= screenH * 0.45f
        if (useFree && free != null) {
            val angles = inliers.map { Math.toDegrees(atan2Safe(it.y - free.second, it.x - free.first)).toFloat() }
            val a0 = angles.minOrNull() ?: return null
            val a1 = angles.maxOrNull() ?: return null
            val residual = inliers.maxOf { p ->
                val dx = p.x - free.first; val dy = p.y - free.second
                abs(sqrt(dx.toDouble() * dx + dy.toDouble() * dy) - free.third).toFloat()
            }
            return PriorFitResult(ArcGeometry(free.first, free.second, free.third, a0, a1),
                inliers.size, residual, "自由拟合")
        }
        // 4~6 个点常只是弧的一段，用局部角度覆盖全局角度会把整条弧挤偏；
        // 只有采到足够多的点、跨度接近标定弧且偏差很小时才允许微调角度。
        val angles = inliers.map { Math.toDegrees(atan2Safe(it.y - prior.cy, it.x - prior.cx)).toFloat() }
        val a0 = angles.minOrNull() ?: return null
        val a1 = angles.maxOrNull() ?: return null
        val priorSpan = prior.endAngle - prior.startAngle
        val canTuneAngles = inliers.size >= 5 &&
                (a1 - a0) >= priorSpan * 0.8f &&
                maxDev <= prior.radius * 0.15f
        if (canTuneAngles) {
            return PriorFitResult(ArcGeometry(prior.cx, prior.cy, prior.radius, a0, a1),
                inliers.size, maxDev, "先验约束（微调角度）")
        }
        // 短弧无法可靠定位圆心，但实测点的径向信息足以微调「外弧基准半径」：
        // 只有偏差在 2%~15% 之间才采用，避免个别误检点把整条弧拉偏。
        val meanRadius = inliers.map { p ->
            val dx = p.x - prior.cx; val dy = p.y - prior.cy
            sqrt(dx.toDouble() * dx + dy.toDouble() * dy).toFloat()
        }.average().toFloat()
        val delta = abs(meanRadius - prior.radius)
        return if (delta >= prior.radius * 0.02f && delta <= prior.radius * 0.15f) {
            PriorFitResult(ArcGeometry(prior.cx, prior.cy, meanRadius, prior.startAngle, prior.endAngle),
                inliers.size, maxDev, "先验约束（基准半径微调）")
        } else {
            PriorFitResult(prior, inliers.size, maxDev, "先验校验（保留 Tasker 标定）")
        }
    }

    /**
     * 从原生手势按钮中心点拟合拱形（统一镜像到左侧坐标系），带离群点剔除与几何合理性校验。
     * 仅用于校准圆心/半径/角度，不参与手势出现与消失的判定。
     */
    fun fitFromDetectedPoints(
        detectedCenters: List<PointF>,
        side: GestureSide,
        screenW: Int,
        screenH: Int
    ): CalibrationResult? {
        if (detectedCenters.size < 4) return null
        var pts = detectedCenters.map { p ->
            PointF(if (side == GestureSide.RIGHT) screenW - p.x else p.x, p.y)
        }
        val first = fitCircle(pts) ?: return null
        // 剔除偏离拟合圆超过 16% 半径的离群点后重新拟合
        val inliers = pts.filter { p ->
            val dx = (p.x - first.first).toDouble(); val dy = (p.y - first.second).toDouble()
            val d = sqrt(dx * dx + dy * dy)
            kotlin.math.abs(d - first.third) <= first.third * 0.16
        }
        if (inliers.size >= 4) pts = inliers
        val fit = fitCircle(pts) ?: return null
        val (cx, cy, radius) = fit
        if (radius < screenW * 0.2f || radius > screenW * 1.6f) return null
        if (cy < screenH * 0.45f || cy > screenH * 1.8f) return null
        val angles = pts.map { Math.toDegrees(atan2Safe(it.y - cy, it.x - cx)).toFloat() }
        val a0 = angles.minOrNull() ?: return null
        val a1 = angles.maxOrNull() ?: return null
        val span = a1 - a0
        if (span < 15f || span > 170f) return null
        val maxResidual = pts.maxOf { p ->
            val dx = (p.x - cx).toDouble(); val dy = (p.y - cy).toDouble()
            val d = sqrt(dx * dx + dy * dy)
            kotlin.math.abs(d - radius).toFloat()
        }
        if (maxResidual > radius * 0.18f) return null
        return CalibrationResult(ArcGeometry(cx, cy, radius, a0, a1), pts.size, maxResidual)
    }

    /** 最小二乘拟合圆：解 2cx + c = ... 的 3x3 线性方程组 */
    internal fun fitCircle(points: List<PointF>): Triple<Float, Float, Float>? {
        var sxx = 0.0; var sxy = 0.0; var syy = 0.0
        var sx = 0.0; var sy = 0.0; var n = 0.0
        var sxxx = 0.0; var syyy = 0.0; var sxxy = 0.0; var sxyy = 0.0
        for (p in points) {
            val x = p.x.toDouble(); val y = p.y.toDouble()
            sxx += x * x; sxy += x * y; syy += y * y
            sx += x; sy += y; n += 1
            sxxx += x * x * x; syyy += y * y * y
            sxxy += x * x * y; sxyy += x * y * y
        }
        val a = doubleArrayOf(2 * sxx, 2 * sxy, sx,
                              2 * sxy, 2 * syy, sy,
                              sx, sy, n)
        val b = doubleArrayOf(sxxx + sxyy, sxxy + syyy, sxx + syy)
        val sol = solve3(a, b) ?: return null
        val cx = sol[0].toFloat(); val cy = sol[1].toFloat()
        val c = sol[2]
        val r2 = c + cx * cx + cy * cy
        if (r2 <= 0) return null
        return Triple(cx, cy, sqrt(r2).toFloat())
    }

    /** 高斯消元解 3x3 线性方程组 */
    private fun solve3(m: DoubleArray, b: DoubleArray): DoubleArray? {
        val mat = Array(3) { i -> DoubleArray(4) { j -> if (j < 3) m[i * 3 + j] else b[i] } }
        for (col in 0..2) {
            var pivot = col
            for (row in col + 1..2) {
                if (kotlin.math.abs(mat[row][col]) > kotlin.math.abs(mat[pivot][col])) pivot = row
            }
            if (kotlin.math.abs(mat[pivot][col]) < 1e-9) return null
            val tmp = mat[col]; mat[col] = mat[pivot]; mat[pivot] = tmp
            val div = mat[col][col]
            for (j in col..3) mat[col][j] /= div
            for (row in 0..2) {
                if (row == col) continue
                val factor = mat[row][col]
                for (j in col..3) mat[row][j] -= factor * mat[col][j]
            }
        }
        return doubleArrayOf(mat[0][3], mat[1][3], mat[2][3])
    }

    /** 仅用于预览：把 Tasker 的 6 个原始点按当前屏幕归一化 */
    fun taskerReferencePoints(screenW: Int, screenH: Int, side: GestureSide): List<PointF> {
        val ref = listOf(53f to 1530f, 208f to 1580f, 347f to 1662f,
                         462f to 1775f, 545f to 1915f, 595f to 2070f)
        return ref.map { (x, y) ->
            val px = x / 1080f * screenW
            PointF(if (side == GestureSide.RIGHT) screenW - px else px, y / 2340f * screenH)
        }
    }
}
