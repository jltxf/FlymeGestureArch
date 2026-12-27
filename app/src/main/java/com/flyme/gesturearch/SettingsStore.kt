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
    private const val KEY_ONBOARDING_DONE = "onboarding_done_v1"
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
        // V3：改为「空白 + 号逐步添加」双弧布局（内弧最多 3，外弧按 GestureEVO Ring 动态扩展）
        if (!prefs.getBoolean(KEY_PLUS_MIGRATED, false)) {
            cached.plusMode = true
            cached.innerMaxCount = 3
            cached.outerMaxRings = 4
            cached.outerSweepAngle = 90f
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
        // V5：双弧改为以原生按钮弧为中间基准分层，角度默认跟随系统图标弧
        if (!prefs.getBoolean(KEY_DUAL_ARC_MIGRATED, false)) {
            if (cached.outerSweepAngle == 90f) cached.outerSweepAngle = 0f
            // 旧版 -18dp 是「内弧贴着原生弧」的模板偏移，分层布局会让两侧不对称
            if (cached.arcOffsetDp == -18f) cached.arcOffsetDp = 0f
            cached.dualArcGapRings = 1.0f
            prefs.edit().putBoolean(KEY_DUAL_ARC_MIGRATED, true).apply()
            save(cached)
            EventHub.log("设置", "INFO", "双弧布局已改为系统图标上下两侧分层（间距 1 个按钮格）")
        }
        // V6：辅助图标默认尺寸过大（56dp/168px），与原生六键图标不一致且会挤出安全区
        if (!prefs.getBoolean(KEY_ICON_SIZE_MIGRATED, false)) {
            if (cached.buttonDiameterDp >= 50) cached.buttonDiameterDp = 40
            if (cached.iconPaddingDp >= 10) cached.iconPaddingDp = 6
            prefs.edit().putBoolean(KEY_ICON_SIZE_MIGRATED, true).apply()
            save(cached)
            EventHub.log("设置", "INFO",
                "辅助图标尺寸已对齐系统手势图标：${cached.buttonDiameterDp}dp（旧 56dp 过大易挤掉内弧图标）")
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
