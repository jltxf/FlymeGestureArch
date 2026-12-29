package com.flyme.gesturearch

import com.google.gson.annotations.SerializedName

/**
 * 辅助图标直径（dp），与 Flyme 原生六键图标对齐，固定不可调。
 * 同心环的半径步进与同环最小弦长跟随系统 7 个图标的实际间距，容量随半径递增。
 */
const val ICON_DIAMETER_DP = 40

/** 手势唤醒的左右侧，由 Tasker 脚本中 SystemGesture-BottomPressDetect 的 x 坐标判定 */
enum class GestureSide(val display: String) {
    LEFT("左侧"),
    RIGHT("右侧");

    fun opposite(): GestureSide = if (this == LEFT) RIGHT else LEFT
}

/** 对齐 GestureEVO 的 GestureActionType 分类，精选可在 Flyme 拱形按钮上直接执行的动作 */
enum class ActionType(val display: String, val category: String) {
    // 应用程序
    SIDE_APP_INDEX("侧边应用索引", "应用程序"),
    OPEN_APP("打开应用", "应用程序"),
    OPEN_APP_SMALL_WINDOW("小窗启动应用", "应用程序"),
    ACTIVITY("打开活动", "应用程序"),
    OTHER_SHORTCUT("其他应用的快捷方式", "应用程序"),
    FREEZE_APP("冻结应用", "应用程序"),
    FREEFORM_FOREGROUND("小窗前台应用", "应用程序"),
    // 工具
    SEARCH("搜索", "工具"),
    SCREEN_SEARCH("屏幕搜索", "工具"),
    SCREEN_TEXT("屏幕内容", "工具"),
    PIN("Pin 便签", "工具"),
    // 其他
    OTHER_LINK("打开链接", "其他"),
    SHELL("Shell 命令", "其他"),
    CLIPBOARD("剪贴板", "其他"),
    TEMP_DND("临时勿扰", "其他"),
    // 系统
    KEY_EVENT("模拟按键", "系统"),
    RECENT_APP("最近任务", "系统"),
    SCREENSHOT("截图", "系统"),
    LOCK_SCREEN("锁屏", "系统"),
    // 手势
    PAUSE_GESTURE("暂停手势", "手势"),
    NONE("无动作", "其他");

    companion object {
        fun of(name: String?): ActionType = values().firstOrNull { it.name == name } ?: NONE
        fun categories(): List<String> = listOf("应用程序", "工具", "手势", "其他", "系统")
    }
}

/** 辅助手势槽位：INNER=第 3 列（固定 3 个），OUTER=第 1 列（首环 7 个，铺满自动扩到 9/11…） */
enum class ArcZone(val display: String) {
    INNER("第 3 列（内侧环，最多 3 个）"),
    OUTER("第 1 列（首环 7 个，自动扩环）")
}

data class QuickAction(
    var label: String = "新按钮",
    var icon: String = "✦",
    var type: ActionType = ActionType.NONE,
    var value: String = "",
    var enabled: Boolean = true,
    var iconPackage: String = "",            // 使用应用图标时填写包名，优先于 icon emoji
    var smallWindow: Boolean = false,        // 打开应用时以 Flyme 小窗显示
    var longPressType: ActionType = ActionType.NONE, // 高级配置：长按事件
    var longPressValue: String = "",
    var iconRes: String = ""                 // 内置动作图标（ActionIcons 中的 name），优先于 icon 文字/Emoji
) {
    fun copyAction(): QuickAction = QuickAction(
        label, icon, type, value, enabled, iconPackage, smallWindow, longPressType, longPressValue, iconRes
    )
}

/** 旧版「按前台应用包名覆盖按钮组」的数据结构。功能已关闭，仅保留用于兼容旧配置 JSON 的导入/覆盖安装 */
data class AppOverride(
    var packageName: String = "",
    var enabled: Boolean = true,
    // 沿用旧 JSON 键 leftButtons 作为统一列表，保证旧配置导入/覆盖安装不丢图标
    @SerializedName("leftButtons") var buttons: MutableList<QuickAction> = mutableListOf(),
    @SerializedName("rightButtons") var legacyRightButtons: MutableList<QuickAction> = mutableListOf()
)

data class AppSettings(
    var enabled: Boolean = true,
    var buttonCount: Int = 6,                 // 与 Flyme 6 个快捷按钮对应，可设 1~8
    var layoutMode: String = "ARC",           // ARC 拱形 / GRID 网格（参考 GestureEVO rectangleLayout）
    var gridColumns: Int = 4,                 // 参考 ActionConfig.rectangleColumns
    // 默认几何：系统 7 图标弧 = 以左下/右下角为圆心、半径 0.62×短边、-81°~-9° 每 12° 一个（横竖屏通用）
    // （1368x3192 真机实测拟合中位误差 < 1px；更换机型/版本时唤出手势会自动用节点实测覆盖）
    var arcRadiusRatio: Float = 0.62f,        // 系统图标弧基准半径 / 屏幕短边（竖屏=宽，横屏=高）
    var arcCenterXRatio: Float = 0.0f,        // 圆心 X（左侧坐标系）：屏幕左边缘
    var arcCenterYRatio: Float = 1.0f,        // 圆心 Y：屏幕底边
    var arcStartAngle: Float = -81.0f,        // 系统第 1 个图标角度（竖屏）
    var arcEndAngle: Float = -9.0f,           // 系统第 7 个图标角度（中点正好是第 4 个 -45°）
    // 横屏系统手势弧在屏幕左右边缘竖向排列，与竖屏底角弧几何完全不同，独立保存校准结果
    var landscapeCalibrated: Boolean = false,
    // 横屏 3192x1368 真机截图中 4 个系统图标精确拟合：圆心(-207.75,686.97) 半径 1074.89px、
    // 每 10° 一个（左侧坐标系 -30°~30°）；按短边 1368 归一化即 cx=-0.152、cy=0.502、r=0.786
    var landscapeArcRadiusRatio: Float = 0.786f,
    var landscapeArcCenterXRatio: Float = -0.152f,
    var landscapeArcCenterYRatio: Float = 0.502f,
    var landscapeArcStartAngle: Float = -30.0f,
    var landscapeArcEndAngle: Float = 30.0f,
    var arcOffsetDp: Float = 0f,               // 相对标定原生弧的整体径向微调（dp，负=整体向内）
    // 图标直径统一由 ICON_DIAMETER_DP 常量决定（固定 40dp），不再持久化、不暴露设置项
    var iconPaddingDp: Int = 6,               // 参考 ActionConfig.iconPadding
    var backgroundAlpha: Int = 205,
    var animationDurationMs: Long = 0L,          // 0=即时显示/消失，可在设置里调淡入动画
    var overlayMode: String = "ALERT_WINDOW", // ALERT_WINDOW(悬浮窗权限) / ACCESSIBILITY(无障碍悬浮窗回退)
    var blankTouchDelayMs: Long = 400L,       // 显示后延迟多久启用「点击空白」监听（Tasker 脚本为 400ms）
    var sideThresholdRatio: Float = 0.463f,   // 对应 Tasker 脚本 x<500 / 1080
    var sideTtlMs: Long = 180_000L,           // 参考 Tasker 全局左右值 3 分钟
    var closeOnBlankTouch: Boolean = true,    // 点击空白时同步关闭增强按钮
    var logBuffers: String = "main,system,crash,events,kernel",
    var logLooseMatch: Boolean = true,        // 宽松匹配：兼容不同 Flyme 版本的 SystemGesture 日志格式
    var iconRunLog: Boolean = true,           // 轮盘组图标运行日志：记录点击入口、命中坐标与动作执行结果
    var actionToast: Boolean = false,         // 点击图标后显示 Toast 提示（默认关闭，结果仍写入运行日志）
    var autoHideMs: Long = 0L,                // 0=不自动超时，完全跟随 Flyme 原生手势面板存活；>0 时作为兜底
    var closeSystemGestureOnAction: Boolean = true,   // 点击增强按钮后主动取消 Flyme 原生手势面板
    var closeSystemGestureMethod: String = "BACK", // BROADCAST_TAP / BROADCAST / TAP / BACK / NONE
    var openAppInSmallWindow: Boolean = true,      // 打开应用默认以 Flyme 小窗显示（logcat 实证 windowingMode=11）
    var smallWindowMode: Int = 11,                 // Flyme 私有小窗模式；11 被拒时回退标准 freeform=5
    var plusMode: Boolean = true,                  // 轮盘组模式（在管理页逐步添加图标）
    var outerMaxRings: Int = 4,                    // 第 1 列最多外扩环数：7 → 9 → 11…
    var dualArcGapRings: Float = 1.0f,             // 第 1/3 列相对系统图标弧的间距倍数（1.0 = 系统相邻图标弦长，下限为图标直径+0.6倍边缘间隔）
    var outerGapDp: Float = 10f,                   // GestureEVO itemWarpOffset=10dp（保留兼容旧配置）
    var calibrated: Boolean = false,               // 是否已完成首次自动微调
    var calibratedAtMs: Long = 0L,                 // 最近一次校准时间
    var calibratedNodeCount: Int = 0,              // 最近一次校准使用的原生按钮节点数
    var logTagSide: String = "SystemGesture-BottomPressDetect",
    var logMsgSide: String = "notifyGesturePreTriggerBefore, client = [com.android.systemui], pre trigger behavior = [-1], MotionEvent { action=ACTION_DOWN, x=",
    var logXRegex: String = "x=(\\d+)\\.",
    var logTagStop: String = "ActivityManager",
    var logMsgStop: String = "Sending non-protected broadcast com.flyme.ACTION_STOP_ONE_HANDED from system",
    var logTagBlank: String = "SystemGesture-MzPhoneWindowManager",
    var logMsgBlank: String = "interceptMotionBeforeQueueing",
    var logTagPanelGone: String = "SystemGesture-SystemGesture",
    var logMsgPanelGone: String = "mIsEnteringRecents is ture",
    // 左右统一同一套图标：side 只用于拱形镜像定位，不再区分按钮组。
    // 沿用旧 JSON 键（innerLeftButtons / outerLeftButtons）保证旧配置导入不丢图标
    @SerializedName("innerLeftButtons") var innerButtons: MutableList<QuickAction> = mutableListOf(),
    @SerializedName("outerLeftButtons") var outerButtons: MutableList<QuickAction> = mutableListOf(),
    // 旧版右侧配置，只在覆盖安装合并时读取一次
    @SerializedName("innerRightButtons") var legacyInnerRightButtons: MutableList<QuickAction> = mutableListOf(),
    @SerializedName("outerRightButtons") var legacyOuterRightButtons: MutableList<QuickAction> = mutableListOf(),
    // 旧版「按应用区分轮盘组」配置，功能已关闭；保留字段只为兼容旧配置 JSON，不再参与任何判定
    var appOverrides: MutableMap<String, AppOverride> = mutableMapOf()
) {
    fun buttonsFor(side: GestureSide, zone: ArcZone): MutableList<QuickAction> =
        if (zone == ArcZone.INNER) innerButtons else outerButtons

    /** 左右侧、所有前台应用统一使用同一套图标（第 1 环 + 外侧环）；foregroundPackage 仅保留参数兼容 */
    fun buttonsFor(side: GestureSide, foregroundPackage: String?): List<QuickAction> =
        buttonsFor(side, ArcZone.INNER) + buttonsFor(side, ArcZone.OUTER)

    fun countFor(side: GestureSide, foregroundPackage: String?): Int =
        buttonsFor(side, foregroundPackage).size.coerceAtMost(buttonCount)

    companion object {
        fun exampleButtons(): MutableList<QuickAction> = mutableListOf(
            QuickAction("微信", "💬", ActionType.OPEN_APP, "com.tencent.mm", iconPackage = "com.tencent.mm"),
            QuickAction("QQ", "🐧", ActionType.OPEN_APP, "com.tencent.mobileqq", iconPackage = "com.tencent.mobileqq"),
            QuickAction("返回", "⬅", ActionType.KEY_EVENT, "4", iconRes = "back"),
            QuickAction("主页", "🏠", ActionType.KEY_EVENT, "3", iconRes = "home")
        )
    }
}

/** 日志/无障碍事件，供界面实时诊断 */
data class LogEntry(
    val timeMs: Long = System.currentTimeMillis(),
    val source: String,
    val kind: String,
    val text: String
)

sealed class GestureEvent {
    data class SideDetected(val side: GestureSide, val x: Int, val raw: String) : GestureEvent()
    data class StopBroadcast(val raw: String) : GestureEvent()
    data class BlankTouch(val raw: String) : GestureEvent()
    data class PanelChanged(val visible: Boolean, val side: GestureSide?, val nodeCount: Int) : GestureEvent()
    data class LogLine(val tag: String, val message: String, val matched: Boolean) : GestureEvent()
}
