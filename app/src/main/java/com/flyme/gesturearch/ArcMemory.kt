package com.flyme.gesturearch

import android.content.Context
import org.json.JSONObject
import kotlin.math.abs

/**
 * 系统手势同心圆几何记忆（弧度、圆心、半径）：
 * - 按「屏幕方向 + 分辨率」分别持久化实测几何，归一化存储（圆心X/半径按短边、圆心Y按屏高）；
 * - 每次绘制轮盘先按记忆几何直接落位，再把本次无障碍节点实时算出的几何与记忆对比：
 *   在容差内沿用原来的（不重绘、不闪烁），超出容差才采用新的并更新记忆；
 * - 横竖屏各自独立记忆，换机型/分辨率不匹配时自动重新学习，不会把旧方向参数套到新方向。
 */
object ArcMemory {
    private const val PREF = "flyme_gesture_arch_arc_memory"
    private const val KEY_RECORDS = "records_json"

    data class Normalized(
        val cxRatio: Float, val cyRatio: Float, val radiusRatio: Float,
        val startAngle: Float, val endAngle: Float
    ) {
        fun toArc(screenW: Int, screenH: Int): ArcLayout.ArcGeometry {
            val base = ArcLayout.baseSize(screenW, screenH)
            return ArcLayout.ArcGeometry(
                cxRatio * base, cyRatio * screenH, radiusRatio * base,
                startAngle, endAngle
            )
        }

        companion object {
            fun from(geo: ArcLayout.ArcGeometry, screenW: Int, screenH: Int): Normalized {
                val base = ArcLayout.baseSize(screenW, screenH)
                return Normalized(
                    geo.cx / base, geo.cy / screenH, geo.radius / base,
                    geo.startAngle, geo.endAngle
                )
            }
        }
    }

    private data class Entry(
        val landscape: Boolean, val screenW: Int, val screenH: Int,
        val geo: Normalized, val updatedAtMs: Long
    )

    private val prefs by lazy { App.appContext.getSharedPreferences(PREF, Context.MODE_PRIVATE) }
    @Volatile private var entries: Map<String, Entry> = emptyMap()
    private var loaded = false

    @Synchronized private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = prefs.getString(KEY_RECORDS, null) ?: return
        try {
            val root = JSONObject(raw)
            val map = HashMap<String, Entry>()
            for (key in root.keys()) {
                val o = root.getJSONObject(key)
                val g = o.getJSONObject("geo")
                map[key] = Entry(
                    landscape = o.getBoolean("landscape"),
                    screenW = o.getInt("w"), screenH = o.getInt("h"),
                    geo = Normalized(
                        g.getDouble("cx").toFloat(), g.getDouble("cy").toFloat(),
                        g.getDouble("r").toFloat(),
                        g.getDouble("a0").toFloat(), g.getDouble("a1").toFloat()
                    ),
                    updatedAtMs = o.optLong("t", 0L)
                )
            }
            entries = map
        } catch (_: Throwable) {
            entries = emptyMap()
        }
    }

    private fun key(landscape: Boolean, w: Int, h: Int) = "${if (landscape) "L" else "P"}_${w}x${h}"

    private fun persist() {
        val root = JSONObject()
        for ((k, e) in entries) {
            val o = JSONObject()
            o.put("landscape", e.landscape)
            o.put("w", e.screenW)
            o.put("h", e.screenH)
            o.put("t", e.updatedAtMs)
            o.put("geo", JSONObject().apply {
                put("cx", e.geo.cxRatio.toDouble())
                put("cy", e.geo.cyRatio.toDouble())
                put("r", e.geo.radiusRatio.toDouble())
                put("a0", e.geo.startAngle.toDouble())
                put("a1", e.geo.endAngle.toDouble())
            })
            root.put(k, o)
        }
        prefs.edit().putString(KEY_RECORDS, root.toString()).apply()
    }

    /** 当前屏幕的记忆几何：精确匹配优先；同方向且宽高比接近时按比例复用 */
    fun remembered(screenW: Int, screenH: Int): ArcLayout.ArcGeometry? {
        ensureLoaded()
        val landscape = ArcLayout.isLandscape(screenW, screenH)
        entries[key(landscape, screenW, screenH)]?.geo?.toArc(screenW, screenH)?.let { return it }
        val ratio = screenW.toFloat() / screenH
        val candidate = entries.values
            .filter { it.landscape == landscape && abs(it.screenW.toFloat() / it.screenH - ratio) < 0.08f }
            .maxByOrNull { it.updatedAtMs } ?: return null
        val geo = candidate.geo.toArc(screenW, screenH)
        return if (ArcLayout.isReasonableGeometry(geo, screenW, screenH)) geo else null
    }

    /** 本次实测几何与记忆是否在容差内（约 1.6% 短边 / 1.5° 弧角） */
    fun closeTo(measured: ArcLayout.ArcGeometry, screenW: Int, screenH: Int): Boolean {
        val mem = remembered(screenW, screenH) ?: return false
        return close(Normalized.from(mem, screenW, screenH), Normalized.from(measured, screenW, screenH))
    }

    private fun close(a: Normalized, b: Normalized): Boolean =
        abs(a.cxRatio - b.cxRatio) <= 0.016f &&
            abs(a.cyRatio - b.cyRatio) <= 0.016f &&
            abs(a.radiusRatio - b.radiusRatio) <= 0.018f &&
            abs(a.startAngle - b.startAngle) <= 1.5f &&
            abs(a.endAngle - b.endAngle) <= 1.5f

    /**
     * 对比并按需更新记忆：
     * @return false 表示与记忆一致，沿用原来的；true 表示几何确有变化，按新的绘制并已更新记忆。
     */
    @Synchronized fun compareAndUpdate(
        measured: ArcLayout.ArcGeometry, screenW: Int, screenH: Int
    ): Boolean {
        ensureLoaded()
        val landscape = ArcLayout.isLandscape(screenW, screenH)
        val k = key(landscape, screenW, screenH)
        val old = entries[k]?.geo
        val g = Normalized.from(measured, screenW, screenH)
        if (old != null && close(old, g)) return false
        entries = entries + (k to Entry(landscape, screenW, screenH, g, System.currentTimeMillis()))
        persist()
        return true
    }

    /** 手动校准写回配置时同步刷新记忆 */
    fun remember(geo: ArcLayout.ArcGeometry, screenW: Int, screenH: Int) {
        compareAndUpdate(geo, screenW, screenH)
    }

    @Synchronized fun clear() {
        entries = emptyMap()
        prefs.edit().remove(KEY_RECORDS).apply()
    }
}
