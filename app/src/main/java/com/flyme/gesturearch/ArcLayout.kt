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

    /** 单个辅助手势槽位：INNER=第 3 列（内侧环），OUTER=第 1 列（外侧环及向外扩展的环） */
    data class Slot(
        val center: PointF,
        val zone: ArcZone,
        val ringIndex: Int,
        val actionIndex: Int
    )

    /** 第 3 列（内侧环）固定只放 3 个图标 */
    private const val INNER_COLUMN_SLOTS = 3

    /** 第 1 列（外侧第一环）至少 7 个图标，铺满后往外的下一环容量更多 */
    private const val MIN_FIRST_OUTER_SLOTS = 7

    /** 原生系统图标弧半径（Tasker 标定 + 用户径向微调） */
    private fun nativeRadius(settings: AppSettings, radius: Float, density: Float): Float =
        max(80f * density, radius + settings.arcOffsetDp * density)

    /**
     * 单个图标格 = 固定图标直径 + GestureEVO itemWarpOffset 间隙。
     * 既是同环相邻槽位的最小弦长，也是同心环之间的半径步进；环间距 ≥ 图标直径，不会互相遮挡。
     */
    private fun slotCell(settings: AppSettings, density: Float): Float =
        (ICON_DIAMETER_DP + settings.outerGapDp) * density

    /** 第一环相对系统图标弧的径向间距（一个图标格 × 用户设置的倍数） */
    private fun arcGap(settings: AppSettings, density: Float): Float =
        slotCell(settings, density) * settings.dualArcGapRings.coerceIn(0.4f, 3f)

    /**
     * 某个半径上、屏幕安全区允许的角度区间（角落象限 -90°~0°，统一为左侧坐标系）。
     * 圆心在屏幕外（cx<0），外环半径越大越容易在接近水平方向越出右边缘；
     * 以前靠「越界返回 null → continue 丢弃槽位」处理，导致每环容量与实际绘制不一致、图标被挪位。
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

    private data class RingPlan(
        val geo: ArcGeometry,
        val start: Float,
        val sweep: Float,
        /** 第 3 列半径（系统图标弧内侧一个图标格） */
        val innerRadius: Float,
        /** 第 1 列及其向外扩展各环的半径 */
        val outerRadii: List<Float>,
        val outerCaps: List<Int>
    )

    /** GestureEVO BaseActionView.Ring 公式：半径越大，同一张角内能容纳的图标越多 */
    private fun ringCapacity(sweep: Float, radius: Float, cell: Float): Int {
        val ratio = (cell / (2f * radius)).coerceIn(0f, 1f).toDouble()
        val itemAngle = Math.toDegrees(2.0 * asin(ratio)).toFloat()
        return if (itemAngle <= 0f) 0 else floor(sweep / itemAngle).toInt()
    }

    /**
     * 三列同心圆布局（对应参考图 1/2/3 列）：
     * - 第 2 列 = Flyme 系统手势绘制的原生六键，半径 nativeRadius（Tasker 标定）；
     * - 第 3 列 = 系统弧内侧一个图标格，固定 3 个辅助图标（INNER）；
     * - 第 1 列 = 系统弧外侧一个图标格，至少 7 个，铺满屏幕后按同一圆心继续向外扩环，
     *   每扩一环半径增加一个图标格，GestureEVO Ring 公式保证容量比前一环更多。
     * 三列共用同一个 Tasker 圆心，角度窗口取「系统图标弧角度范围」与「三列全部半径的屏幕安全区」的交集，
     * 因此起点、张角完全一致，是一组整齐的同心弧。外环越靠边会把交集压窄，
     * 此时自动减少外环数，保证第 1 列首环至少 7 个槽位。
     */
    private fun buildRingPlan(
        settings: AppSettings, screenW: Int, screenH: Int, density: Float
    ): RingPlan {
        val geo = defaultGeometry(settings, screenW, screenH)
        val cell = slotCell(settings, density)
        val native = nativeRadius(settings, geo.radius, density)
        val gap = arcGap(settings, density)
        val innerRadius = max(80f * density, native - gap)
        val base = native + gap
        val half = ICON_DIAMETER_DP * density / 2f
        val margin = 6f * density
        val maxRings = settings.outerMaxRings.coerceIn(1, 6)
        for (n in maxRings downTo 1) {
            val outerRadii = (0 until n).map { base + it * cell }
            var lo = geo.startAngle
            var hi = geo.endAngle
            for (r in listOf(innerRadius) + outerRadii) {
                val (l, h) = screenAngleRange(geo, r, screenW, screenH, half, margin)
                lo = max(lo, l)
                hi = min(hi, h)
            }
            val sweep = hi - lo
            if (sweep < 20f) continue
            val firstCap = ringCapacity(sweep, outerRadii[0], cell)
            // 单环且屏幕极窄时宁可少放几个，也不让图标互相重叠
            if (firstCap < MIN_FIRST_OUTER_SLOTS && n > 1) continue
            var prev = if (n == 1) 0 else MIN_FIRST_OUTER_SLOTS
            val caps = outerRadii.map { r ->
                prev = max(prev, ringCapacity(sweep, r, cell))
                prev
            }
            return RingPlan(geo, lo, sweep, innerRadius, outerRadii, caps)
        }
        // 理论上不会走到这里（n=1 时安全区窗口至少能放若干图标），保留最小可用布局
        val outerRadii = listOf(base)
        val (lo, hi) = screenAngleRange(geo, base, screenW, screenH, half, margin)
        val sweep = (hi - lo).coerceAtLeast(20f)
        return RingPlan(geo, lo, sweep, innerRadius, outerRadii,
            listOf(ringCapacity(sweep, base, cell).coerceAtLeast(1)))
    }

    /** 全部三列槽位：第 3 列(INNER) 3 个在前，第 1 列及其外扩环(OUTER)按环序无反序铺开 */
    fun ringSlots(
        settings: AppSettings, side: GestureSide, screenW: Int, screenH: Int, density: Float
    ): List<Slot> {
        val plan = buildRingPlan(settings, screenW, screenH, density)
        val half = ICON_DIAMETER_DP * density / 2f
        val margin = 6f * density
        val result = ArrayList<Slot>()
        fun slotAt(radius: Float, angle: Float, zone: ArcZone, ring: Int, index: Int) {
            // 角度窗口已限制在安全区内，仍用夹紧而非丢弃，保证容量与实际绘制严格一致
            val center = polarToScreenClamped(
                plan.geo.cx, plan.geo.cy, radius, angle, side, screenW, screenH, half, margin
            )
            result.add(Slot(center, zone, ring, index))
        }
        for (i in 0 until INNER_COLUMN_SLOTS) {
            val angle = plan.start + plan.sweep * ((i + 0.5f) / INNER_COLUMN_SLOTS)
            slotAt(plan.innerRadius, angle, ArcZone.INNER, 0, i)
        }
        var outerIdx = 0
        plan.outerRadii.forEachIndexed { idx, radius ->
            val ring = idx + 1
            val cap = plan.outerCaps[idx]
            for (i in 0 until cap) {
                val angle = plan.start + plan.sweep * ((i + 0.5f) / cap)
                slotAt(radius, angle, ArcZone.OUTER, ring, outerIdx++)
            }
        }
        return result
    }

    /**
     * 各列实际可绘制槽位数：第 1 项 = 第 3 列（固定 3 个），
     * 后续各项 = 第 1 列及其向外扩展的各环容量（首环 ≥7、逐环递增）。
     */
    fun ringCapacities(settings: AppSettings, screenW: Int, screenH: Int, density: Float): List<Int> {
        val slots = ringSlots(settings, GestureSide.LEFT, screenW, screenH, density)
        val rings = slots.maxOfOrNull { it.ringIndex } ?: 1
        return (0..rings).map { r -> slots.count { it.ringIndex == r } }
    }

    /** 第 1 列（外侧各环）容量，供编辑页与设置页显示 */
    fun outerRingCapacities(settings: AppSettings, screenW: Int, screenH: Int, density: Float): List<Int> =
        ringCapacities(settings, screenW, screenH, density).drop(1)

    /**
     * 按「第 3 列放 INNER、第 1 列从首环起填满再往外扩下一环」的顺序，把已配置图标放进三列同心环槽位。
     * 槽位几何只由系统图标弧的圆心/角度范围与图标格决定，与配置数量无关：
     * 增删图标只会改变显示个数，不会把整条弧重新铺开，因此排列始终整齐。
     * 实际使用与轮盘预览都不绘制「＋」号，添加入口只在轮盘组管理页。
     */
    fun computeDualArcSlots(
        settings: AppSettings,
        side: GestureSide,
        screenW: Int,
        screenH: Int,
        density: Float,
        innerCount: Int,
        outerCount: Int
    ): List<Slot> {
        val all = ringSlots(settings, side, screenW, screenH, density)
        val result = ArrayList<Slot>()
        var inner = 0
        var outer = 0
        for (slot in all) {
            if (slot.zone == ArcZone.INNER) {
                if (inner < innerCount) { result.add(slot); inner++ }
            } else {
                if (outer < outerCount) { result.add(slot); outer++ }
            }
        }
        return result
    }

    /** 同心环槽位：屏幕安全区夹紧，绝不因越界丢弃槽位 */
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
