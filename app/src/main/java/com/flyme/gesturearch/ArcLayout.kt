package com.flyme.gesturearch

import android.graphics.PointF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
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

    /** 系统手势绘制的图标是 7 个，其中第 4 个正好在弧的中点，是所有同心环的对齐基点 */
    private const val SYSTEM_ICON_COUNT = 7

    /** 第 3 列（内侧环）固定只放 3 个图标 */
    private const val INNER_COLUMN_SLOTS = 3

    /** 原生系统图标弧半径（Tasker 标定 + 用户径向微调） */
    private fun nativeRadius(settings: AppSettings, radius: Float, density: Float): Float =
        max(80f * density, radius + settings.arcOffsetDp * density)

    /**
     * 校准结果合理性守卫：旧版校准可能只拟合到一小段弧或异常圆心，写回配置后会让
     * 「逐点安全区判定」把首环 7 个槽位砍到只剩 1 个（实机日志：第 1 列 1/4）。
     * 参数不合理时回退到 Tasker 六点标定的默认拱形，保证三列同心圆始终成立。
     */
    /** 判断一组圆心/半径/角度是否在 Flyme 原生手势弧的合理范围内 */
    fun isReasonableGeometry(geo: ArcGeometry, screenW: Int, screenH: Int): Boolean {
        val span = geo.endAngle - geo.startAngle
        val spanOk = span in 45f..120f
        val centerOk = geo.cx in (-0.55f * screenW)..(0.25f * screenW) &&
                geo.cy in (0.65f * screenH)..(1.25f * screenH)
        val radiusOk = geo.radius in (0.40f * screenW)..(0.95f * screenW)
        return spanOk && centerOk && radiusOk
    }

    private fun resolvedGeometry(settings: AppSettings, screenW: Int, screenH: Int): ArcGeometry {
        val geo = defaultGeometry(settings, screenW, screenH)
        if (isReasonableGeometry(geo, screenW, screenH)) return geo
        return ArcGeometry(
            cx = screenW * -0.0624f,
            cy = screenH * 0.9374f,
            radius = screenW * 0.624f,
            startAngle = -79.7f,
            endAngle = -10.6f
        )
    }

    private data class RingPlan(
        val geo: ArcGeometry,
        /** 第 3 列半径与角度（与系统第 2/4/6 个图标同射线） */
        val innerRadius: Float,
        val innerAngles: List<Float>,
        /** 第 1 列首环及其向外扩展各环：(半径, 该环角度列表) */
        val outerRings: List<Pair<Float, List<Float>>>
    )

    /**
     * 三列同心圆布局（对应参考图标注的 1/2/3 列），容量按结构固定、不再由逐点越界裁剪：
     * - 第 2 列 = Flyme 系统手势绘制的 7 个图标，半径 nativeRadius、角度步长 systemStep；
     * - 第 3 列 = 系统弧内侧一列，固定 3 个（对齐系统第 2/4/6 个图标的射线）；
     * - 第 1 列 = 系统弧外侧一列，首环固定 7 个（与系统 7 条射线完全相同，径向一一对齐）；
     *   超过 7 个自动扩到下一环，容量固定 9、11、13…，直到整环超出屏幕安全区才停止。
     * 所有环以「系统第 4 个图标」的射线为对称基点向两侧展开。
     */
    private fun buildRingPlan(
        settings: AppSettings, screenW: Int, screenH: Int, density: Float
    ): RingPlan {
        val geo = resolvedGeometry(settings, screenW, screenH)
        val native = nativeRadius(settings, geo.radius, density)
        val span = (geo.endAngle - geo.startAngle).coerceAtLeast(1f)
        val sysStep = span / (SYSTEM_ICON_COUNT - 1)
        val mid = (geo.startAngle + geo.endAngle) / 2f
        val iconPx = ICON_DIAMETER_DP * density
        // 图标格距取系统 7 图标实际弦长，且不小于图标直径（不重叠）
        val chord = maxOf(
            iconPx,
            2f * native * sin(Math.toRadians((sysStep / 2f).toDouble())).toFloat()
        )
        val gapMul = settings.dualArcGapRings.coerceIn(0.4f, 3f)
        val ringGap = maxOf(chord * gapMul, iconPx)
        val half = iconPx / 2f
        val margin = 2f * density

        fun point(radius: Float, angle: Float): PointF {
            val rad = Math.toRadians(angle.toDouble())
            return PointF(
                geo.cx + radius * cos(rad).toFloat(),
                geo.cy + radius * sin(rad).toFloat()
            )
        }
        fun inSafe(radius: Float, angle: Float): Boolean {
            val p = point(radius, angle)
            return p.x >= half + margin && p.x <= screenW - half - margin &&
                    p.y >= half + margin && p.y <= screenH - half - margin
        }

        // 第 3 列：固定 3 个，与系统第 2/4/6 个图标同射线，半径内缩一个环距
        val innerRadius = max(80f * density, native - ringGap)
        val innerAngles = (0 until INNER_COLUMN_SLOTS).map { k ->
            mid + (k - (INNER_COLUMN_SLOTS - 1) / 2f) * (2f * sysStep)
        }

        // 第 1 列：首环固定 7 个、与系统 7 条射线一致；之后容量 7+2n，整环越界则停止外扩
        val rings = ArrayList<Pair<Float, List<Float>>>()
        val maxRings = settings.outerMaxRings.coerceIn(1, 6)
        for (idx in 0 until maxRings) {
            val cap = SYSTEM_ICON_COUNT + 2 * idx
            val radius = native + (idx + 1) * ringGap
            val angles = if (idx == 0) {
                (0 until cap).map { k -> mid + (k - (cap - 1) / 2f) * sysStep }
            } else {
                val ratio = (ringGap / (2f * radius)).coerceIn(0f, 1f).toDouble()
                val step = Math.toDegrees(2.0 * asin(ratio)).toFloat()
                (0 until cap).map { k -> mid + (k - (cap - 1) / 2f) * step }
            }
            if (idx > 0 && angles.any { !inSafe(radius, it) }) break
            rings.add(radius to angles)
        }
        return RingPlan(geo, innerRadius, innerAngles, rings)
    }

    /** 全部三列槽位：第 3 列(INNER) 3 个在前，第 1 列及其外扩环(OUTER)按环序铺开 */
    fun ringSlots(
        settings: AppSettings, side: GestureSide, screenW: Int, screenH: Int, density: Float
    ): List<Slot> {
        val plan = buildRingPlan(settings, screenW, screenH, density)
        val iconPx = ICON_DIAMETER_DP * density
        val half = iconPx / 2f
        val margin = 2f * density
        val result = ArrayList<Slot>()
        fun slotAt(radius: Float, angle: Float, zone: ArcZone, ring: Int, index: Int) {
            val rad = Math.toRadians(angle.toDouble())
            var x = plan.geo.cx + radius * cos(rad).toFloat()
            val y = plan.geo.cy + radius * sin(rad).toFloat()
            if (side == GestureSide.RIGHT) x = screenW - x
            // 仅首环/内侧列极端贴边时生效，保证图标始终落在屏幕内、不因越界被丢弃
            result.add(Slot(
                PointF(
                    x.coerceIn(half + margin, screenW - half - margin),
                    y.coerceIn(half + margin, screenH - half - margin)
                ),
                zone, ring, index
            ))
        }
        plan.innerAngles.forEachIndexed { i, angle ->
            slotAt(plan.innerRadius, angle, ArcZone.INNER, 0, i)
        }
        var outerIdx = 0
        plan.outerRings.forEachIndexed { idx, (radius, angles) ->
            angles.forEach { angle ->
                slotAt(radius, angle, ArcZone.OUTER, idx + 1, outerIdx++)
            }
        }
        return result
    }

    /**
     * 各列实际可绘制槽位数：第 1 项 = 第 3 列（固定 3 个），
     * 后续各项 = 第 1 列及其向外扩展的各环容量（首环 7 个、之后 9/11…，以系统第 4 个图标射线为轴对称）。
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
     * 按「第 3 列居中选择、第 1 列从首环填满再往外扩」的顺序，把已配置图标放进三列同心环槽位。
     * 某环未填满时取以系统第 4 个图标射线为中心的连续槽位，图标不会全挤在一侧；
     * 返回槽位的 actionIndex 重新按 0..n-1 编号，保证与配置列表一一对应。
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
        val innerSlots = all.filter { it.zone == ArcZone.INNER }
        val takeInner = innerCount.coerceIn(0, innerSlots.size)
        val innerStart = (innerSlots.size - takeInner) / 2
        for (i in 0 until takeInner) {
            result.add(innerSlots[innerStart + i].copy(actionIndex = i))
        }
        var remaining = outerCount.coerceIn(0, all.count { it.zone == ArcZone.OUTER })
        var actionIdx = 0
        val rings = all.filter { it.zone == ArcZone.OUTER }.groupBy { it.ringIndex }.toSortedMap()
        for ((_, list) in rings) {
            if (remaining <= 0) break
            val take = minOf(remaining, list.size)
            val start = (list.size - take) / 2
            for (i in 0 until take) {
                result.add(list[start + i].copy(actionIndex = actionIdx++))
            }
            remaining -= take
        }
        return result
    }

    /** 显示槽位时的几何诊断摘要，写入运行日志便于核对真机密度与校准参数 */
    fun describeGeometry(settings: AppSettings, screenW: Int, screenH: Int, density: Float): String {
        val geo = resolvedGeometry(settings, screenW, screenH)
        val caps = ringCapacities(settings, screenW, screenH, density)
        return "屏幕 ${screenW}x${screenH} density=$density " +
                "圆心(${geo.cx.roundToInt()},${geo.cy.roundToInt()}) 半径${geo.radius.roundToInt()} " +
                "角度${geo.startAngle.roundToInt()}°~${geo.endAngle.roundToInt()}° " +
                "容量(第3列+第1列各环)=${caps.joinToString("+")}"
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
