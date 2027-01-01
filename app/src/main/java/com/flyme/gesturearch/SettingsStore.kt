package com.flyme.gesturearch

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

object SettingsStore {
    private const val PREF_NAME = "flyme_gesture_arch"
    private const val KEY_SETTINGS = "settings_json"
    private const val KEY_SPEED_MIGRATED = "speed_migrated_v1"
    private const val KEY_FOLLOW_MIGRATED = "follow_migrated_v1"
    private const val KEY_LOGIC_MIGRATED = "log_only_logic_v2"
    private const val KEY_PLUS_MIGRATED = "plus_mode_v3"
    private const val KEY_UNIFIED_MIGRATED = "unified_icons_v4"
    private const val KEY_DUAL_ARC_MIGRATED = "dual_arc_v5"
    private const val KEY_ICON_SIZE_MIGRATED = "icon_size_v6"
    private const val KEY_COLUMNS_MIGRATED = "three_columns_v8"
    private const val KEY_FIRST_RING_SEVEN = "first_ring_seven_v9"
    private const val KEY_GEOMETRY_V10 = "geometry_v10"
    private const val KEY_ICON_LINE_ART = "action_icons_v11"
    private const val KEY_ONBOARDING_DONE = "onboarding_done_v1"
    private const val KEY_AUTO_START_MONITOR = "auto_start_monitor_v1"
    private const val KEY_LOG_PRINT = "log_print_enabled_v1"
    private const val KEY_NEW_PLAN_B_MIGRATED = "new_plan_b_v12"
    private const val KEY_GEOMETRY_V13 = "geometry_v13"
    private const val KEY_GEOMETRY_V14 = "geometry_v14"
    private val gson: Gson = GsonBuilder().serializeNulls().create()
    private lateinit var prefs: SharedPreferences

    @Volatile
    private var cached: AppSettings = AppSettings()

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        cached = load()
        // 覆盖安装时把旧版 180ms 动画迁移为即时显示/收起（仍可在设置里自行调回）
        if (!prefs.getBoolean(KEY_SPEED_MIGRATED, false)) {
            cached.animationDurationMs = 0L
            prefs.edit().putBoolean(KEY_SPEED_MIGRATED, true).apply()
            save(cached)
        }
        // Flyme 原生六键会常驻直到交互结束，覆盖安装时取消旧版 6 秒硬超时
        if (!prefs.getBoolean(KEY_FOLLOW_MIGRATED, false)) {
            if (cached.autoHideMs in 3_000L..15_000L) cached.autoHideMs = 0L
            prefs.edit().putBoolean(KEY_FOLLOW_MIGRATED, true).apply()
            save(cached)
        }
        // V2：回归 Tasker 纯日志判定，默认使用悬浮窗权限绘制，400ms 空白点击门控，阈值 500/1080
        if (!prefs.getBoolean(KEY_LOGIC_MIGRATED, false)) {
            cached.overlayMode = "ALERT_WINDOW"
            cached.blankTouchDelayMs = 400L
            cached.sideThresholdRatio = 0.463f
            cached.closeOnBlankTouch = true
            prefs.edit().putBoolean(KEY_LOGIC_MIGRATED, true).apply()
            save(cached)
        }
        // V3：改为「逐步添加图标」的轮盘组模式，容量按环动态扩展
        if (!prefs.getBoolean(KEY_PLUS_MIGRATED, false)) {
            cached.plusMode = true
            cached.outerMaxRings = 4
            cached.innerButtons.clear()
            cached.outerButtons.clear()
            cached.legacyInnerRightButtons.clear()
            cached.legacyOuterRightButtons.clear()
            prefs.edit().putBoolean(KEY_PLUS_MIGRATED, true).apply()
            save(cached)
        }
        // V4：左右侧系统手势统一使用同一套图标，把旧版右侧配置合并到统一列表
        if (!prefs.getBoolean(KEY_UNIFIED_MIGRATED, false)) {
            mergeLegacySide(cached.innerButtons, cached.legacyInnerRightButtons)
            mergeLegacySide(cached.outerButtons, cached.legacyOuterRightButtons)
            cached.appOverrides.values.forEach { mergeLegacySide(it.buttons, it.legacyRightButtons) }
            prefs.edit().putBoolean(KEY_UNIFIED_MIGRATED, true).apply()
            save(cached)
            EventHub.log("设置", "INFO",
                "左右图标已统一为一套：内弧 ${cached.innerButtons.size} 个 / 外弧 ${cached.outerButtons.size} 个")
        }
        // V5：以系统六键弧为基准的同心圆环布局，角度窗口始终跟随系统图标弧
        if (!prefs.getBoolean(KEY_DUAL_ARC_MIGRATED, false)) {
            // 旧版 -18dp 是「内弧贴着原生弧」的模板偏移，同心环布局下会让弧线偏离系统图标
            if (cached.arcOffsetDp == -18f) cached.arcOffsetDp = 0f
            cached.dualArcGapRings = 1.0f
            prefs.edit().putBoolean(KEY_DUAL_ARC_MIGRATED, true).apply()
            save(cached)
            EventHub.log("设置", "INFO", "轮盘布局已改为三列同心圆（第 2 列为系统图标弧，第 1 列至少 7 个）")
        }
        // V6：旧版辅助图标内边距过大；直径已改为固定常量 ICON_DIAMETER_DP，不再读写配置
        if (!prefs.getBoolean(KEY_ICON_SIZE_MIGRATED, false)) {
            if (cached.iconPaddingDp >= 10) cached.iconPaddingDp = 6
            prefs.edit().putBoolean(KEY_ICON_SIZE_MIGRATED, true).apply()
            save(cached)
            EventHub.log("设置", "INFO",
                "辅助图标直径固定 ${ICON_DIAMETER_DP}dp（对齐 Flyme 原生六键），已取消尺寸设置项")
        }
        // V8：三列同心圆布局。上一版把「第 1 环」补到 7 个图标，现在第 3 列只保留 3 个，
        // 多出的图标按原顺序退回第 1 列前部，覆盖安装后立即呈现「3 / 系统六键 / 7+」三列。
        if (!prefs.getBoolean(KEY_COLUMNS_MIGRATED, false)) {
            var movedBack = 0
            while (cached.innerButtons.size > 3) {
                cached.outerButtons.add(0, cached.innerButtons.removeAt(cached.innerButtons.size - 1))
                movedBack++
            }
            val dm = context.resources.displayMetrics
            val caps = ArcLayout.ringCapacities(cached, dm.widthPixels, dm.heightPixels, dm.density)
            prefs.edit().putBoolean(KEY_COLUMNS_MIGRATED, true).apply()
            save(cached)
            EventHub.log("设置", "INFO",
                "三列同心圆布局：第 3 列 ${cached.innerButtons.size}/3 个，第 1 列各环 ${caps.drop(1).joinToString("+")} 个槽位（退回 $movedBack 个图标）")
        }
        // V10：旧默认几何沿用 1080x2340 的 Tasker 六点标定（圆心在屏幕内、半径 0.624W、跨度 69°），
        // 在 1368x3192 真机上系统 7 图标实测为「以屏幕左下/右下角为圆心、半径 0.62W、-81°~-9° 每 12° 一个」，
        // 旧参数会让辅助图标整体偏移并与系统图标重叠；这里重置为实测规格，唤出手势时仍会自动用节点实测覆盖。
        if (!prefs.getBoolean(KEY_GEOMETRY_V10, false)) {
            cached.arcRadiusRatio = 0.62f
            cached.arcCenterXRatio = 0.0f
            cached.arcCenterYRatio = 1.0f
            cached.arcStartAngle = -81.0f
            cached.arcEndAngle = -9.0f
            cached.arcOffsetDp = 0f
            cached.dualArcGapRings = 1.0f
            cached.calibrated = false
            cached.calibratedNodeCount = 0
            prefs.edit().putBoolean(KEY_GEOMETRY_V10, true).apply()
            save(cached)
            EventHub.log("设置", "INFO",
                "几何基准已更新为系统实测规格（圆心=屏幕左下角、半径 0.62×短边、角度 -81°~-9° 每 12° 一个，横竖屏通用），" +
                    "唤出系统手势时会自动读取节点继续对齐")
        }
        // V9：旧版按 50dp 图标格算容量，真机 density=4 时首环只放得下 5 个。
        // 现在首环固定 7 个并与系统 7 个图标径向对齐，覆盖安装时补齐不足的默认动作，
        // 让用户一呼出就能看到以系统第 4 个图标为基点的完整同心圆。
        if (!prefs.getBoolean(KEY_FIRST_RING_SEVEN, false)) {
            while (cached.innerButtons.size > 3) {
                cached.outerButtons.add(0, cached.innerButtons.removeAt(cached.innerButtons.size - 1))
            }
            val fill = listOf(
                QuickAction("返回", "⬅", ActionType.KEY_EVENT, "4", iconRes = "back"),
                QuickAction("主页", "🏠", ActionType.KEY_EVENT, "3", iconRes = "home"),
                QuickAction("最近任务", "▤", ActionType.RECENT_APP, iconRes = "recent"),
                QuickAction("截图", "✂", ActionType.SCREENSHOT, iconRes = "screenshot")
            )
            var added = 0
            for (a in fill) {
                if (cached.outerButtons.size >= 7) break
                cached.outerButtons.add(a.copyAction())
                added++
            }
            prefs.edit().putBoolean(KEY_FIRST_RING_SEVEN, true).apply()
            save(cached)
            val dm = context.resources.displayMetrics
            val caps = ArcLayout.ringCapacities(cached, dm.widthPixels, dm.heightPixels, dm.density)
            EventHub.log("设置", "INFO",
                "第 1 列首环已对齐系统 7 个图标：补 $added 个默认动作，各环容量 ${caps.drop(1).joinToString("+")}（共 ${cached.outerButtons.size} 个图标）")
        }
        // V11：动作图标由 emoji/字符替换为内置线性图标图片；旧按钮里能识别的默认 emoji 自动映射
        if (!prefs.getBoolean(KEY_ICON_LINE_ART, false)) {
            var migrated = 0
            fun migrateIcons(list: MutableList<QuickAction>) {
                list.forEach { a ->
                    if (a.iconRes.isBlank() && a.iconPackage.isBlank()) {
                        val mapped = ActionIcons.fromLegacyEmoji(a.icon)
                        if (mapped.isNotBlank()) {
                            a.iconRes = mapped
                            migrated++
                        }
                    }
                }
            }
            migrateIcons(cached.innerButtons)
            migrateIcons(cached.outerButtons)
            cached.appOverrides.values.forEach {
                migrateIcons(it.buttons)
                migrateIcons(it.legacyRightButtons)
            }
            prefs.edit().putBoolean(KEY_ICON_LINE_ART, true).apply()
            if (migrated > 0) {
                save(cached)
                EventHub.log("设置", "INFO", "已把 $migrated 个默认动作图标替换为内置线性图标")
            }
        }
        // V12：新方案 B 强制应用列表权限与无障碍权限，并要求首次校准读取系统图标实际数量。
        // 覆盖安装时重置引导与旧记忆，确保老用户也完成强制权限设置与首次图标数量校准。
        if (!prefs.getBoolean(KEY_NEW_PLAN_B_MIGRATED, false)) {
            cached.systemIconCount = 0
            prefs.edit().putBoolean(KEY_NEW_PLAN_B_MIGRATED, true).apply()
            save(cached)
            ArcMemory.clear()
            resetOnboarding()
            EventHub.log("设置", "INFO", "新方案 B：需完成应用列表权限、无障碍强制授权与首次系统图标数量校准")
        }
        // V13：旧几何记忆/旧标定可能来自旧系统或不同分辨率（实测出现半径 0.41×短边的残留记录），
        // 超时兜底时会把整轮图标画在错误半径上；升级后清空记忆并恢复默认标定，首轮手势重新实测。
        if (!prefs.getBoolean(KEY_GEOMETRY_V13, false)) {
            cached.arcRadiusRatio = 0.62f
            cached.arcCenterXRatio = 0.0f
            cached.arcCenterYRatio = 1.0f
            cached.arcStartAngle = -81f
            cached.arcEndAngle = -9f
            cached.arcOffsetDp = 0f
            cached.calibrated = false
            cached.calibratedNodeCount = 0
            prefs.edit().putBoolean(KEY_GEOMETRY_V13, true).apply()
            save(cached)
            ArcMemory.clear()
            EventHub.log("设置", "INFO", "几何记忆已重置：清除旧记忆/旧标定，首轮手势按系统图标重新实测")
        }
        // V14：采样可能把系统图标「入场动画中间帧」（半径约 0.50×短边，实测 690px vs 正确 847px）
        // 当成实测几何写进记忆。按「仅初始化/横竖屏变化才重新采样」的规则，错误半径会被长期沿用，
        // 导致轮盘组整体内缩、第 3 列容量为 0。升级后清空记忆并恢复标定，首轮手势重新实测。
        if (!prefs.getBoolean(KEY_GEOMETRY_V14, false)) {
            cached.arcRadiusRatio = 0.62f
            cached.arcCenterXRatio = 0.0f
            cached.arcCenterYRatio = 1.0f
            cached.arcStartAngle = -81f
            cached.arcEndAngle = -9f
            cached.arcOffsetDp = 0f
            cached.calibrated = false
            cached.calibratedNodeCount = 0
            prefs.edit().putBoolean(KEY_GEOMETRY_V14, true).apply()
            save(cached)
            ArcMemory.clear()
            ArcLayout.liveGeometry = null
            ArcLayout.liveGeometrySource = null
            EventHub.log("设置", "INFO",
                "几何记忆已重置（V14）：清除入场动画帧误采的小半径几何，首轮手势重新实测")
        }
    }

    /** 合并旧版右侧按钮组：统一列表为空或右侧更完整时采用右侧，随后清空旧列表 */
    private fun mergeLegacySide(unified: MutableList<QuickAction>, legacy: MutableList<QuickAction>) {
        if (legacy.isEmpty()) return
        if (unified.isEmpty() || legacy.size > unified.size) {
            unified.clear()
            unified.addAll(legacy.map { it.copyAction() })
        }
        legacy.clear()
    }

    /** 用户上次点击过「启动日志监听」且未主动停止：重新进入 App 且 Shizuku 已授权时自动恢复监听 */
    fun isAutoStartMonitor(): Boolean = prefs.getBoolean(KEY_AUTO_START_MONITOR, false)

    fun setAutoStartMonitor(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_START_MONITOR, enabled).apply()
    }

    /** 日志打印开关：默认关闭，点击「打开日志打印」后才记录并显示日志 */
    fun isLogPrintEnabled(): Boolean = prefs.getBoolean(KEY_LOG_PRINT, false)

    fun setLogPrintEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOG_PRINT, enabled).apply()
    }

    fun isOnboardingDone(): Boolean = prefs.getBoolean(KEY_ONBOARDING_DONE, false)

    fun markOnboardingDone() {
        prefs.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply()
    }

    fun resetOnboarding() {
        prefs.edit().putBoolean(KEY_ONBOARDING_DONE, false).apply()
    }

    fun get(): AppSettings = cached

    fun save(settings: AppSettings = cached) {
        cached = settings
        prefs.edit().putString(KEY_SETTINGS, gson.toJson(settings)).apply()
    }

    fun reset(): AppSettings {
        val fresh = AppSettings()
        save(fresh)
        return fresh
    }

    private fun load(): AppSettings {
        val raw = prefs.getString(KEY_SETTINGS, null) ?: return AppSettings()
        return try {
            val defaults = gson.toJsonTree(AppSettings()) as JsonObject
            val saved = JsonParser.parseString(raw) as? JsonObject ?: return AppSettings()
            mergeMissing(defaults, saved)
            gson.fromJson(defaults, AppSettings::class.java) ?: AppSettings()
        } catch (e: Exception) {
            EventHub.log("设置", "WARN", "读取配置失败，已恢复默认：${e.message}")
            AppSettings()
        }
    }

    /** 为旧版本配置补齐新增的默认字段，避免 Gson 跳过构造函数导致字段为 0/null */
    private fun mergeMissing(defaults: JsonObject, saved: JsonObject) {
        for (key in defaults.keySet()) {
            val def = defaults.get(key)
            if (!saved.has(key) || saved.get(key).isJsonNull) {
                defaults.add(key, def)
            } else if (def.isJsonObject && saved.get(key).isJsonObject) {
                mergeMissing(def.asJsonObject, saved.get(key).asJsonObject)
            } else {
                defaults.add(key, saved.get(key))
            }
        }
    }

    fun exportJson(): String = gson.toJson(cached)

    fun importJson(json: String): Boolean { return try {
        val defaults = gson.toJsonTree(AppSettings()) as JsonObject
        val incoming = JsonParser.parseString(json) as? JsonObject ?: return false
        mergeMissing(defaults, incoming)
        val parsed = gson.fromJson(defaults, AppSettings::class.java) ?: return false
        // 导入旧版配置时同样把右侧按钮组合并到统一列表
        mergeLegacySide(parsed.innerButtons, parsed.legacyInnerRightButtons)
        mergeLegacySide(parsed.outerButtons, parsed.legacyOuterRightButtons)
        parsed.appOverrides.values.forEach { mergeLegacySide(it.buttons, it.legacyRightButtons) }
        save(parsed)
        true
    } catch (e: Exception) {
        EventHub.log("设置", "ERROR", "导入配置失败：${e.message}")
        false
    } }
}
