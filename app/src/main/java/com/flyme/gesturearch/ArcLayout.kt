package com.flyme.gesturearch

import android.graphics.PointF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 拱形几何：
 * - 系统手势（单手模式）无论横屏还是竖屏，都从屏幕左右下角滑出，7 个图标沿底角同心圆弧排列；
 *   默认值来自 1368x3192 真机实测（圆心在左下角内侧下方，半径约 0.62×短边，角度约 -81°~-9°）。
 * - 每次唤出手势时，由无障碍节点实测这 7 个图标中心，最小二乘拟合圆心/半径/弧度，
 *   再据此推导列一（外侧）、列三（内侧）及扩张环的半径与弧度，横竖屏与不同屏幕比例共用同一套算法。
 * - 第 2 列 = 系统手势绘制的图标，第 3 列（内侧）固定 3 个、第 1 列（外侧）首环与系统图标数一致，
 *   均以系统第 4 个图标所在射线为对称基点，左右侧沿屏幕竖轴镜像。
 * - 列数策略（按 App 实际绘制的列计）：竖屏固定 3 列（第 3 列 + 第 1 列 + 第 1 列外扩列）；
 *   横屏默认同样 3 列，装不下全部已配置图标时按屏幕安全区逐列外扩，最多再扩 2 列（共 5 列）。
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

    /**
     * 本次绘制实际使用的系统弧几何（统一为左侧坐标系）：
     * 优先取实时拟合结果，其次取 ArcMemory 记住的弧形/圆心/半径，保证每次唤出直接一次到位。
     * 面板退出后清空本变量，但持久化记忆仍保留，供下一次绘制直接落位与对比。
     */
    @Volatile var liveGeometry: ArcGeometry? = null
    /** 本次运行态几何的来源说明（绘制前采样实测 / 记忆几何 / 默认兜底），仅用于日志诊断 */
    @Volatile var liveGeometrySource: String? = null

    /** 首次校准前的默认系统图标数；首次唤起系统手势校准时按实际读到的图标数量更新 */
    private const val DEFAULT_SYSTEM_ICON_COUNT = 7

    /** 当前系统手势绘制的图标数量：首次校准时读取真实节点数并持久化，未校准时沿用默认 7 */
    fun systemIconCount(settings: AppSettings): Int =
        settings.systemIconCount.takeIf { it in 4..16 } ?: DEFAULT_SYSTEM_ICON_COUNT

    /**
     * 几何基准边长：所有圆心 X、半径比例都以屏幕短边为基准。
     * 竖屏时短边 = 屏幕宽度（原行为不变）；横屏时短边 = 屏幕高度，
     * 因此横屏左右下角的手势弧与竖屏同尺寸，不会因宽度变长而把轮盘放大偏移到屏幕上方。
     */
    fun baseSize(screenW: Int, screenH: Int): Int = min(screenW, screenH)

    /** 第 3 列（内侧环）固定只放 3 个图标 */
    private const val INNER_COLUMN_SLOTS = 3

    /**
     * 辅助列与系统手势图标（第 2 列）边缘之间的最小间隔：至少 0.6 倍轮盘组图标直径。
     * 换算成中心距系数 = 1 + 0.6 = 1.6 倍图标直径，避免轮盘紧贴系统图标难以分辨与点按。
     */
    private const val RING_EDGE_GAP_ICON_FACTOR = 0.6f

    /** 原生系统图标弧半径（Tasker 标定 + 用户径向微调） */
    private fun nativeRadius(settings: AppSettings, radius: Float, density: Float): Float =
        max(80f * density, radius + settings.arcOffsetDp * density)

    /**
     * 校准结果合理性守卫：旧版校准可能只拟合到一小段弧或异常圆心，写回配置后会让
     * 「逐点安全区判定」把首环 7 个槽位砍到只剩 1 个（实机日志：第 1 列 1/4）。
     * 参数不合理时回退到 Tasker 六点标定的默认拱形，保证三列同心圆始终成立。
     */
    /** 横屏判断：横屏时系统手势同样从屏幕左右下角滑出（底角弧），几何与竖屏共用同一套底角约束 */
    fun isLandscape(screenW: Int, screenH: Int): Boolean = screenW > screenH

    /**
     * 判断一组圆心/半径/角度是否在 Flyme 原生手势弧的合理范围内。
     * 横屏与竖屏统一按「底角同心圆弧」校验：圆心在屏幕底边（左下/右下角），
     * 半径按短边缩放，角度从底边向上、向屏幕内侧展开（约 -81°~-9°）。
     */
    fun isReasonableGeometry(geo: ArcGeometry, screenW: Int, screenH: Int): Boolean {
        val base = baseSize(screenW, screenH)
        val span = geo.endAngle - geo.startAngle
        val spanOk = span in 40f..125f
        val centerOk = geo.cx in (-0.55f * base)..(0.30f * base) &&
            geo.cy in (0.60f * screenH)..(1.30f * screenH)
        // 实测 Flyme 系统弧半径约 0.62×短边；下限收紧到 0.45，挡掉旧记忆/异常拟合出的 0.41×短边小弧
        val radiusOk = geo.radius in (0.45f * base)..(1.15f * base)
        return spanOk && centerOk && radiusOk
    }

    /**
     * 当前绘制应使用的系统弧几何：
     * 1) 优先使用本次手势实时拟合 / 已记忆的 liveGeometry；
     * 2) liveGeometry 为空时直接取 ArcMemory 记住的弧度/圆心/半径（避免用错位兜底先画一次）；
     * 3) 首次使用且尚无记忆时回退到默认几何（仅作兜底）。
     */
    private fun resolvedGeometry(settings: AppSettings, screenW: Int, screenH: Int): ArcGeometry {
        liveGeometry?.let { if (isReasonableGeometry(it, screenW, screenH)) return it }
        ArcMemory.remembered(screenW, screenH)?.let { if (isReasonableGeometry(it, screenW, screenH)) return it }
        val geo = defaultGeometry(settings, screenW, screenH)
        if (isReasonableGeometry(geo, screenW, screenH)) return geo
        return fallbackGeometry(screenW, screenH)
    }

    /** 无障碍节点不可用时的兜底几何：横竖屏统一用底角同心圆（圆心在屏幕底边、半径按短边缩放） */
    private fun fallbackGeometry(screenW: Int, screenH: Int): ArcGeometry {
        val base = baseSize(screenW, screenH)
        return ArcGeometry(0f, screenH.toFloat(), 0.62f * base, -81f, -9f)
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
     * - 第 1 列 = 系统弧外侧一列，首环 N 个（与系统 N 条射线完全相同，径向一一对齐）；
     *   超过 N 个自动扩到下一环，容量按屏幕安全区尽可能递增（9/8、11/10…），直到安全区放不下才停止。
     * 首环与第 3 列严格跟随系统弧的起止角；外扩环以系统弧中点对称优先，越界时居中到屏幕安全角度窗口。
     * 竖屏最多 2 个 OUTER 环（共 3 列），横屏最多 4 个 OUTER 环（共 5 列），按实际图标数按需生成。
     */
    private fun buildRingPlan(
        settings: AppSettings, screenW: Int, screenH: Int, density: Float,
        /** 本次实际要画的 OUTER 图标数；null = 取该方向允许的最大列数（用于编辑页上限与容量诊断） */
        requiredOuter: Int? = null
    ): RingPlan {
        val geo = resolvedGeometry(settings, screenW, screenH)
        val native = nativeRadius(settings, geo.radius, density)
        val sysIcons = systemIconCount(settings)
        val span = (geo.endAngle - geo.startAngle).coerceAtLeast(1f)
        val sysStep = span / (sysIcons - 1)
        val mid = (geo.startAngle + geo.endAngle) / 2f
        val iconPx = ICON_DIAMETER_DP * density
        // 系统 7 图标实际弦长，作为相邻列（环间距）与同环最小弦长的基准；
        // 同时任何情况下中心距都不小于「图标直径 + 0.6 倍图标直径」，即边缘至少留 0.6 个图标间隔。
        val sysChord = 2f * native * sin(Math.toRadians((sysStep / 2f).toDouble())).toFloat()
        val gapMul = settings.dualArcGapRings.coerceIn(0.4f, 3f)
        val minGap = iconPx * (1f + RING_EDGE_GAP_ICON_FACTOR)
        val ringGap = maxOf(maxOf(sysChord, iconPx * 1.12f) * gapMul, minGap)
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

        // 该半径下安全区内的连续角度窗口中心：横屏底角弧外扩后 mid 射线可能越界，
        // 此时把外扩环居中到安全区窗口，保证「第一列满了自动外扩」在横竖屏都成立。
        fun safeAngleCenter(radius: Float): Float? {
            var lo: Float? = null
            var hi: Float? = null
            var a = -90f
            while (a <= 0f) {
                if (inSafe(radius, a)) {
                    if (lo == null) lo = a
                    hi = a
                }
                a += 0.5f
            }
            return if (lo != null && hi != null) (lo!! + hi!!) / 2f else null
        }

        // 第 1 列：首环与系统图标数一一对应；外扩环优先按系统中心射线对称展开并尽量递增容量，
        // 放不下时先逐点 -1 递减（支持 8/10/12… 偶数容量），仍越界则居中到该环安全角度窗口。
        val rings = ArrayList<Pair<Float, List<Float>>>()
        // 列数策略（按 App 实际绘制的列计，系统第 2 列不计）：
        // - 竖屏固定 3 列：第 3 列 + 第 1 列首环 + 第 1 列外扩列（OUTER 共 2 环）；
        // - 横屏默认同样 3 列，若这三列装不下全部已配置图标，按屏幕安全区逐列外扩，
        //   最多再扩 2 列（第 1 列扩列、再扩一列，共 5 列 = OUTER 共 4 环）。
        // 是否真的能扩出列，仍由该半径下的屏幕安全区判定（chosen == null 即止）。
        val landscape = isLandscape(screenW, screenH)
        val ringLimit = settings.outerMaxRings.coerceIn(1, 6)
        val maxRings = minOf(ringLimit, if (landscape) 4 else 2)
        var prevCap = 0
        for (idx in 0 until maxRings) {
            // 横屏按需扩列：前 3 列（首环 + 1 外扩环）已容纳全部图标时不再扩列
            if (requiredOuter != null && idx >= 2 && rings.sumOf { it.second.size } >= requiredOuter) break
            val radius = native + (idx + 1) * ringGap
            if (idx == 0) {
                val angles = (0 until sysIcons).map { k -> geo.startAngle + k * sysStep }
                rings.add(radius to angles)
                prevCap = sysIcons
                continue
            }
            var cap = sysIcons + 2 * idx
            var chosen: List<Float>? = null
            // 横屏外环安全角度窗口会随半径增大而收窄，允许容量略低于上一环（但至少 4 个），
            // 否则「横屏能容纳 5 列就扩 2 列」会因差 1 个槽位被整列丢弃。
            val capFloor = min(prevCap, 4)
            while (cap >= capFloor) {
                val ratio = (ringGap / (2f * radius)).coerceIn(0f, 0.98f)
                val step = Math.toDegrees(2.0 * asin(ratio.toDouble())).toFloat()
                val centers = listOfNotNull(mid, safeAngleCenter(radius))
                for (center in centers) {
                    val angles = (0 until cap).map { k -> center + (k - (cap - 1) / 2f) * step }
                    if (angles.all { inSafe(radius, it) }) {
                        chosen = angles
                        break
                    }
                }
                if (chosen != null) break
                cap -= 1
            }
            if (chosen == null) break
            rings.add(radius to chosen)
            prevCap = chosen.size
        }
        return RingPlan(geo, innerRadius, innerAngles, rings)
    }

    /** 全部三列槽位：第 3 列(INNER) 3 个在前，第 1 列及其外扩环(OUTER)按环序铺开 */
    fun ringSlots(
        settings: AppSettings, side: GestureSide, screenW: Int, screenH: Int, density: Float,
        /** 非 null 时按实际图标数按需扩列；null = 该方向允许的最大列数（编辑页/预览/容量诊断） */
        requiredOuter: Int? = null
    ): List<Slot> {
        val plan = buildRingPlan(settings, screenW, screenH, density, requiredOuter)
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
     * 系统手势面板第 2 列 N 个图标的推算中心（与轮盘布局共用同一份几何与 nativeRadius）。
     * 只读用途：判断一次触摸是否落在「原生图标」上，避免辅助窗口/空白规则挡住原生图标的命令执行。
     * 绝不写 liveGeometry / ArcMemory，也不触发重绘，遵守新方案 B 的职责边界。
     */
    fun systemIconCenters(
        settings: AppSettings, side: GestureSide, screenW: Int, screenH: Int, density: Float
    ): List<PointF> {
        val plan = buildRingPlan(settings, screenW, screenH, density)
        val geo = plan.geo
        val native = nativeRadius(settings, geo.radius, density)
        val n = systemIconCount(settings)
        val step = (geo.endAngle - geo.startAngle) / (n - 1)
        val half = ICON_DIAMETER_DP * density / 2f
        val margin = 2f * density
        return (0 until n).map { k ->
            val rad = Math.toRadians((geo.startAngle + k * step).toDouble())
            var x = geo.cx + native * cos(rad).toFloat()
            val y = geo.cy + native * sin(rad).toFloat()
            if (side == GestureSide.RIGHT) x = screenW - x
            PointF(
                x.coerceIn(half + margin, screenW - half - margin),
                y.coerceIn(half + margin, screenH - half - margin)
            )
        }
    }

    /**
     * 各列实际可绘制槽位数：第 1 项 = 第 3 列（固定 3 个），
     * 后续各项 = 第 1 列及其向外扩展的各环容量（首环 N 个、之后按屏幕安全区递增，以系统中间图标射线为轴对称）。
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
        // 实际绘制：竖屏固定 3 列；横屏在前 3 列装不下 outerCount 个图标时按需逐列外扩（最多 5 列）
        val all = ringSlots(settings, side, screenW, screenH, density, requiredOuter = outerCount)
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
            // 从第 4 个系统图标所在的中间射线开始、左右对称逐个补齐，未填满时也以中点对齐
            val order = ArrayList<Int>()
            val center = (list.size - 1) / 2
            order.add(center)
            var d = 1
            while (order.size < list.size) {
                if (center - d >= 0) order.add(center - d)
                if (center + d < list.size) order.add(center + d)
                d++
            }
            for (i in order.take(take).sorted()) {
                result.add(list[i].copy(actionIndex = actionIdx++))
            }
            remaining -= take
        }
        return result
    }

    /** 从系统手势面板节点实测拟合出的 7 图标几何 */
    data class SystemArcFit(
        val geometry: ArcGeometry,
        val pointCount: Int,
        val maxResidualPx: Float,
        val slotResidualDeg: Float
    )

    /**
     * 由系统面板图标中心点拟合几何，不依赖旧 Tasker 标定先验：
     * 1) 按整体重心判断左右侧并镜像到左侧坐标（不再按屏幕中线切分，避免把跨过中线的图标丢掉）；
     * 2) 最小二乘拟合圆并剔除最多 2 个离群点；
     * 3) 把观测角度映射到系统 7 个等距槽位（允许缺失 1~3 个节点），线性回归求起点角与步长。
     * 仅当圆残差、角度槽位残差、圆心/半径/角度都在合理范围内才返回结果。
     */
    fun fitSystemArc(points: List<PointF>, screenW: Int, screenH: Int, iconCount: Int = 0): SystemArcFit? =
        fitSystemArcDetailed(points, screenW, screenH, iconCount).first

    /**
     * 与 fitSystemArc 相同，但同时返回失败原因（第二项只在失败时有值），
     * 便于校准日志直接定位是节点时机不对还是几何约束不满足。
     * @param iconCount 系统手势图标数量；0 表示取 SettingsStore 中首次校准记录的数量（未校准则默认 7）。
     */
    fun fitSystemArcDetailed(
        points: List<PointF>, screenW: Int, screenH: Int, iconCount: Int = 0
    ): Pair<SystemArcFit?, String> {
        val sysIcons = iconCount.takeIf { it in 4..16 } ?: systemIconCount(SettingsStore.get())
        if (points.size < 4) return null to "点数不足(${points.size})"
        val meanX = points.map { it.x }.average().toFloat()
        val mirrored = if (meanX > screenW * 0.5f) points.map { PointF(screenW - it.x, it.y) }
                       else points.toList()
        // 同一图标可能同时命中父/子节点：按中心去重
        val unique = ArrayList<PointF>()
        for (p in mirrored) {
            if (unique.none { kotlin.math.hypot((it.x - p.x).toDouble(), (it.y - p.y).toDouble()) < 12.0 }) {
                unique.add(p)
            }
        }
        if (unique.size < 4) return null to "去重后点数不足(${unique.size})"
        var pts = unique.sortedBy { it.y }
        if (pts.size > sysIcons) pts = pts.take(sysIcons)
        var fit = fitCircle(pts) ?: return null to "圆拟合失败"
        var inliers = pts
        repeat(2) {
            if (inliers.size <= 4) return@repeat
            val residuals = inliers.map { p ->
                abs(kotlin.math.hypot((p.x - fit.first).toDouble(), (p.y - fit.second).toDouble()) - fit.third).toFloat()
            }
            val maxRes = residuals.maxOrNull() ?: 0f
            if (maxRes <= maxOf(10f, fit.third * 0.045f)) return@repeat
            val worst = residuals.indexOf(maxRes)
            val trimmed = inliers.filterIndexed { i, _ -> i != worst }
            val refit = fitCircle(trimmed) ?: return@repeat
            inliers = trimmed
            fit = refit
        }
        if (inliers.size < 4) return null to "剔除离群后点数不足(${inliers.size})"
        val (cx, cy, radius) = fit
        val base = baseSize(screenW, screenH)
        if (cx !in (-0.55f * base)..(0.30f * base)) {
            return null to "圆心X越界(${cx.roundToInt()})"
        }
        if (cy !in (0.60f * screenH)..(1.30f * screenH)) {
            return null to "圆心Y越界(${cy.roundToInt()})"
        }
        if (radius !in (0.35f * base)..(1.15f * base)) return null to "半径越界(${radius.roundToInt()})"
        val residualPx = inliers.maxOf { p ->
            abs(kotlin.math.hypot((p.x - cx).toDouble(), (p.y - cy).toDouble()) - radius).toFloat()
        }
        if (residualPx > maxOf(14f, radius * 0.055f)) return null to "圆残差过大(${residualPx.roundToInt()}px)"
        val angles = inliers.map {
            Math.toDegrees(atan2Safe(it.y - cy, it.x - cx)).toFloat()
        }.sorted()
        if (angles.first() < -110f || angles.last() > 25f) {
            return null to "角度越界(${angles.first().roundToInt()}°~${angles.last().roundToInt()}°)"
        }
        val slotFit = fitNSlots(angles, sysIcons) ?: return null to "${sysIcons}槽等距拟合不通过"
        val (a0, step, slotResidual) = slotFit
        if (step !in 6f..22f) return null to "步长异常(${step}°)"
        val end = a0 + (sysIcons - 1) * step
        val geo = ArcGeometry(cx, cy, radius, a0, end)
        if (!isReasonableGeometry(geo, screenW, screenH)) return null to "几何超出合理范围"
        return SystemArcFit(geo, inliers.size, residualPx, slotResidual) to ""
    }

    /** 把升序观测角度对齐到 slotCount 个等距槽位：枚举缺失槽位组合，线性回归取残差最小者 */
    private fun fitNSlots(angles: List<Float>, slotCount: Int): Triple<Float, Float, Float>? {
        val n = angles.size
        if (n < 4 || n > slotCount) return null
        var bestErr = Float.MAX_VALUE
        var best: Triple<Float, Float, Float>? = null
        val chosen = IntArray(n)
        fun rec(startSlot: Int, depth: Int) {
            if (depth == n) {
                var sumI = 0f
                var sumA = 0f
                for (i in 0 until n) {
                    sumI += chosen[i]
                    sumA += angles[i]
                }
                val meanI = sumI / n
                val meanA = sumA / n
                var num = 0f
                var den = 0f
                for (i in 0 until n) {
                    val di = chosen[i] - meanI
                    num += di * (angles[i] - meanA)
                    den += di * di
                }
                if (den <= 0f) return
                val step = num / den
                if (step <= 0f) return
                val a0 = meanA - step * meanI
                var maxErr = 0f
                for (i in 0 until n) {
                    val err = abs(angles[i] - (a0 + step * chosen[i]))
                    if (err > maxErr) maxErr = err
                }
                if (maxErr < bestErr) {
                    bestErr = maxErr
                    best = Triple(a0, step, maxErr)
                }
                return
            }
            val maxSlot = slotCount - (n - depth)
            for (slot in startSlot..maxSlot) {
                chosen[depth] = slot
                rec(slot + 1, depth + 1)
            }
        }
        rec(0, 0)
        val b = best ?: return null
        if (bestErr > maxOf(1.2f, b.second * 0.12f)) return null
        return b
    }

    /** 显示槽位时的几何诊断摘要，写入运行日志便于核对真机密度与本次实测几何 */
    fun describeGeometry(
        settings: AppSettings, screenW: Int, screenH: Int, density: Float, drawnColumns: Int? = null
    ): String {
        val live = liveGeometry?.let { if (isReasonableGeometry(it, screenW, screenH)) it else null }
        val remembered = ArcMemory.remembered(screenW, screenH)
        val geo = live ?: resolvedGeometry(settings, screenW, screenH)
        val caps = ringCapacities(settings, screenW, screenH, density)
        val source = when {
            live != null -> liveGeometrySource ?: "运行态几何"
            remembered != null -> "已记忆几何"
            else -> "默认兜底"
        }
        val policy = if (isLandscape(screenW, screenH)) "横屏默认3列/容量不足最多5列" else "竖屏固定3列"
        return "屏幕 ${screenW}x${screenH} density=$density " +
                "几何来源=$source " +
                "圆心(${geo.cx.roundToInt()},${geo.cy.roundToInt()}) 半径${geo.radius.roundToInt()} " +
                "角度${geo.startAngle.roundToInt()}°~${geo.endAngle.roundToInt()}° " +
                "容量(第3列+第1列各环)=${caps.joinToString("+")} 列数策略=$policy" +
                (drawnColumns?.let { " 本次绘制列数=$it" } ?: "")
    }

    fun defaultGeometry(settings: AppSettings, screenW: Int, screenH: Int): ArcGeometry {
        val base = baseSize(screenW, screenH)
        return ArcGeometry(
            cx = base * settings.arcCenterXRatio,
            cy = screenH * settings.arcCenterYRatio,
            radius = base * settings.arcRadiusRatio,
            startAngle = settings.arcStartAngle,
            endAngle = settings.arcEndAngle
        )
    }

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
        val base = baseSize(screenW, screenH)
        val useFree = free != null &&
                free.third in prior.radius * 0.55f..prior.radius * 1.5f &&
                abs(free.first - prior.cx) <= base * 0.45f &&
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
        val base = baseSize(screenW, screenH)
        if (radius < base * 0.2f || radius > base * 1.6f) return null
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

    /**
     * 最小二乘拟合圆（Kasa）：先以点集质心为中心化，避免屏幕级大坐标让法方程病态；
     * 圆方程 2a·x + 2b·y + c = x² + y² 的法方程为
     *   [2Σx²  2Σxy  Σx  ] [a]   [Σ(x³+xy²)]
     *   [2Σxy  2Σy²  Σy  ] [b] = [Σ(x²y+y³)]
     *   [Σx    Σy    n/2 ] [c]   [Σ(x²+y²)/2]
     * 注意第三行是 n/2 与 (Σx²+Σy²)/2（与上两行的常数项系数一致），少写这个 1/2 会使解整体偏到
     * 错误的圆心/半径，导致真机节点拟合一直“不通过”或写入错误几何。
     */
    internal fun fitCircle(points: List<PointF>): Triple<Float, Float, Float>? {
        if (points.size < 3) return null
        var mx = 0.0
        var my = 0.0
        for (p in points) { mx += p.x; my += p.y }
        mx /= points.size
        my /= points.size
        var sxx = 0.0; var sxy = 0.0; var syy = 0.0
        var sx = 0.0; var sy = 0.0; var n = 0.0
        var sxxx = 0.0; var syyy = 0.0; var sxxy = 0.0; var sxyy = 0.0
        for (p in points) {
            val x = p.x - mx; val y = p.y - my
            sxx += x * x; sxy += x * y; syy += y * y
            sx += x; sy += y; n += 1
            sxxx += x * x * x; syyy += y * y * y
            sxxy += x * x * y; sxyy += x * y * y
        }
        val a = doubleArrayOf(2 * sxx, 2 * sxy, sx,
                              2 * sxy, 2 * syy, sy,
                              sx, sy, n / 2.0)
        val b = doubleArrayOf(sxxx + sxyy, sxxy + syyy, (sxx + syy) / 2.0)
        val sol = solve3(a, b) ?: return null
        val cx = sol[0]; val cy = sol[1]
        val c = sol[2]
        val r2 = c + cx * cx + cy * cy
        if (r2 <= 0) return null
        return Triple((cx + mx).toFloat(), (cy + my).toFloat(), sqrt(r2).toFloat())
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
        val base = baseSize(screenW, screenH)
        return ref.map { (x, y) ->
            val px = x / 1080f * base
            PointF(if (side == GestureSide.RIGHT) screenW - px else px, y / 2340f * screenH)
        }
    }
}
