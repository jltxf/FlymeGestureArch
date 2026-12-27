package com.flyme.gesturearch

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * 可选的无障碍回退服务：
 * - 手势面板是否出现/消失完全由 Logcat 判定，本服务不再扫描窗口或按钮节点；
 * - 仅在「悬浮窗权限未授予」或用户在设置里选择无障碍通道时，作为 TYPE_ACCESSIBILITY_OVERLAY 绘制载体；
 * - 附带读取前台包名（按应用切换按钮组）和识别 Flyme 原生按钮点击（兜底收起增强栏）。
 */
class FlymeGestureAccessibilityService : AccessibilityService() {
    companion object {
        private val SYSTEM_UI_PACKAGES = setOf(
            "com.android.systemui", "com.flyme.systemui",
            "com.meizu.systemui", "com.flyme.systemuitools"
        )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        GestureCoordinator.registerService(this)
        ArcCalibrator.registerService(this)
        EventHub.log("无障碍", "INFO", "无障碍回退通道已连接（手势判定仍由日志负责）")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // 仅在校准等待期间采集几何节点，不改变手势出现/消失的日志判定
        ArcCalibrator.onAccessibilityEvent(this, event)
        val pkg = event.packageName?.toString() ?: return
        val isSystemUi = pkg in SYSTEM_UI_PACKAGES || pkg.contains("systemuitools")
        if (!isSystemUi && pkg != packageName &&
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            GestureCoordinator.setForegroundPackage(pkg)
        } else if (isSystemUi && event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            GestureCoordinator.onSystemGestureButtonClicked()
        }
    }

    override fun onInterrupt() {
        EventHub.log("无障碍", "WARN", "无障碍服务被中断")
    }

    override fun onDestroy() {
        GestureCoordinator.registerService(null)
        EventHub.log("无障碍", "INFO", "无障碍回退通道已停止")
        super.onDestroy()
    }
}
