package com.flyme.gesturearch

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import kotlin.math.roundToInt

/**
 * 新方案 B：纯日志手势状态机 + 绘制前采样门控
 * 1) SystemGesture-BottomPressDetect / WindowModeGestureListener 的 ACTION_DOWN + x 坐标 -> 判定 Left/Right，
 *    同时检测屏幕方向是否变化，并在「绘制轮盘组之前」启动/恢复运行态几何；
 * 2) com.flyme.ACTION_STOP_ONE_HANDED 广播 -> 仅当运行态几何已就绪时一次性绘制轮盘组，
 *    否则等待采样完成后再画（超时仅允许用已记忆几何绘制，无记忆则不绘制并等待下一轮重新采样，绘制后本轮锁定，绝不重绘）；
 * 3) SystemGesture-MzPhoneWindowManager interceptMotionBeforeQueueing -> 点击空白关闭增强按钮；
 * 4) PANEL_GONE / onDisplayChanged -> 原生面板结束或屏幕方向变化时同步收起；
 *    方向变化会清空运行态几何并强制在下次绘制前重新采样。
 *
 * 无障碍服务职责（按用户选择保留）：
 * - 绘制前系统图标几何采样（首次/方向变化）；
 * - 原生面板退出探测：轮盘显示后监测原生图标弧是否消失，作为日志收起规则之外的兜底；
 * - 原生按钮点击兜底收起、前台包名诊断、无障碍悬浮窗绘制回退、动作执行与读屏、Shell 节点兜底。
 * 显示与左右/方向判定仍完全由日志负责，绘制后锁定不重绘。
 */
object GestureCoordinator {
    /**
     * 绘制前等待实测几何的最长时间（从 STOP 广播起算）。
     * 无障碍窗口树单次扫描约 250~300ms，且首个采样点可能在面板动画尚未完成时失败，
     * 需要给第二次扫描留出时间：280ms 会让正常采样被截断而退回错误兜底几何，改为 650ms。
     * 采样成功会立即回调绘制，不会等满这个超时。
     */
    private const val GEOMETRY_WAIT_TIMEOUT_MS = 900L
    // 原生面板退出探测参数（#1）
    private const val PANEL_WATCH_INTERVAL_MS = 220L
    private const val PANEL_WATCH_MAX_MS = 15_000L
    private const val PANEL_WATCH_MISS_LIMIT = 2
    /** 单次无障碍节点探测的最长等待时间，超时即丢弃并重试 */
    private const val PANEL_PROBE_TIMEOUT_MS = 900L
    /** 连续探测超时达到该次数后停止监测 */
    private const val PANEL_PROBE_TIMEOUT_LIMIT = 3
    private const val PANEL_PROBE_RETRY_DELAY_MS = 150L
    private const val PANEL_PROBE_LOG_INTERVAL_MS = 1_000L

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var side: GestureSide? = null
    @Volatile private var sideTimeMs = 0L
    @Volatile private var shownAtMs = 0L
    /** 对应 Tasker 的「手势增强_点击空白处理」Profile 是否启用 */
    @Volatile private var blankTouchArmed = false
    @Volatile private var suppressUntilMs = 0L
    @Volatile var foregroundPackage: String? = null
        private set

    /** 屏幕方向状态：用于判定「连续同方向」还是「刚发生横↔竖/分辨率变化」 */
    @Volatile private var lastScreenW = 0
    @Volatile private var lastScreenH = 0
    @Volatile private var needResample = true
    @Volatile private var stopReceived = false
    @Volatile private var geometryLocked = false
    @Volatile private var pendingSide: GestureSide? = null
    private var showTimeoutRunnable: Runnable? = null

    private var armRunnable: Runnable? = null
    private var hideRunnable: Runnable? = null
    private var blankCloseRunnable: Runnable? = null
    private var sideRecoveryRunnable: Runnable? = null
    // 轮盘显示期间监测原生手势面板是否仍在（面板退出时同步收起轮盘）
    private var panelWatchGen = 0
    private var panelProbeToken = 0
    private var panelSeen = false
    private var panelMissCount = 0
    private var panelTimeoutCount = 0
    private var panelChecking = false
    private var panelWatchStartMs = 0L
    private var panelLastProbeLogMs = 0L
    private var panelLastPresent: Boolean? = null

    fun isSuppressed(): Boolean = System.currentTimeMillis() < suppressUntilMs

    private fun suppressFor(ms: Long) {
        suppressUntilMs = System.currentTimeMillis() + ms
    }

    private fun cancelArm() {
        armRunnable?.let { handler.removeCallbacks(it) }
        armRunnable = null
    }

    private fun cancelBlankClose() {
        blankCloseRunnable?.let { handler.removeCallbacks(it) }
        blankCloseRunnable = null
    }

    private fun cancelSideRecovery() {
        sideRecoveryRunnable?.let { handler.removeCallbacks(it) }
        sideRecoveryRunnable = null
    }

    private fun cancelHide() {
        hideRunnable?.let { handler.removeCallbacks(it) }
        hideRunnable = null
    }

    private fun cancelShowTimeout() {
        showTimeoutRunnable?.let { handler.removeCallbacks(it) }
        showTimeoutRunnable = null
    }

    /** 停止原生面板存在性监测（轮盘收起、切换或停止监听时调用） */
    private fun stopPanelWatch() {
        panelWatchGen++
        panelProbeToken++
        panelChecking = false
        panelSeen = false
        panelMissCount = 0
        panelTimeoutCount = 0
    }

    /**
     * 轮盘显示后开始监测原生手势面板节点（#1 面板退出探测）：
     * 面板被点击/取消/超时收起时，无障碍窗口树里的系统图标节点会消失，此时同步收起轮盘。
     * 依赖无障碍服务作为补充信号；无法读取节点时仍由「点击空白」等日志规则兜底。
     * 注意：只读节点判断存在性，不修改运行态几何、不触发重绘。
     */
    private fun startPanelWatch() {
        stopPanelWatch()
        if (!ArcCalibrator.hasAccessibilityService()) {
            EventHub.log("手势", "DEBUG", "无障碍未连接，不监测原生面板退出（仍由日志规则收起）")
            return
        }
        panelLastProbeLogMs = 0L
        panelLastPresent = null
        val gen = ++panelWatchGen
        panelWatchStartMs = System.currentTimeMillis()
        handler.postDelayed({ pollPanelWatch(gen) }, PANEL_WATCH_INTERVAL_MS)
    }

    private fun pollPanelWatch(gen: Int) {
        if (gen != panelWatchGen) return
        if (System.currentTimeMillis() - panelWatchStartMs > PANEL_WATCH_MAX_MS) {
            EventHub.log("手势", "DEBUG", "原生面板监测结束（超过 ${PANEL_WATCH_MAX_MS}ms）")
            stopPanelWatch()
            return
        }
        if (panelChecking) {
            handler.postDelayed({ pollPanelWatch(gen) }, 80L)
            return
        }
        panelChecking = true
        val token = ++panelProbeToken
        // 读取无障碍节点可能被系统 binder 阻塞：超时未返回则丢弃本次，否则 panelChecking 会永久卡在 true
        handler.postDelayed({
            if (gen != panelWatchGen || token != panelProbeToken || !panelChecking) return@postDelayed
            panelChecking = false
            panelProbeToken++ // 让迟到的旧探测结果失效
            panelTimeoutCount++
            EventHub.log("手势", "DEBUG",
                "原生面板探测超时（${PANEL_PROBE_TIMEOUT_MS}ms 未返回，第 ${panelTimeoutCount} 次）")
            if (panelTimeoutCount >= PANEL_PROBE_TIMEOUT_LIMIT) {
                EventHub.log("手势", "DEBUG", "原生面板探测连续超时，停止退出监测（仍由日志规则收起）")
                stopPanelWatch()
                return@postDelayed
            }
            handler.postDelayed({ pollPanelWatch(gen) }, PANEL_PROBE_RETRY_DELAY_MS)
        }, PANEL_PROBE_TIMEOUT_MS)
        Thread {
            val probe = ArcCalibrator.probeSystemPanel()
            handler.post {
                if (gen != panelWatchGen || token != panelProbeToken) return@post
                panelChecking = false
                if (probe == null) {
                    EventHub.log("手势", "DEBUG", "读取原生面板节点失败，停止面板退出监测（仍由日志规则收起）")
                    stopPanelWatch()
                    return@post
                }
                panelTimeoutCount = 0
                val present = probe.present
                val nowMs = System.currentTimeMillis()
                if (panelLastPresent != present || nowMs - panelLastProbeLogMs >= PANEL_PROBE_LOG_INTERVAL_MS) {
                    panelLastPresent = present
                    panelLastProbeLogMs = nowMs
                    EventHub.log("手势", "DEBUG",
                        (if (present) "原生面板探测：存在" else "原生面板探测：已消失") +
                            "（系统节点 ${probe.nodes} 个，图标簇 ${probe.clusters} 个，最大簇 ${probe.maxCluster} 点）")
                }
                if (present) {
                    if (!panelSeen) EventHub.log("手势", "DEBUG", "原生手势面板节点存在，开始跟随其退出")
                    panelSeen = true
                    panelMissCount = 0
                } else if (panelSeen) {
                    panelMissCount++
                    if (panelMissCount >= PANEL_WATCH_MISS_LIMIT) {
                        onPanelGone("无障碍检测到原生手势面板消失")
                        return@post
                    }
                }
                val nextDelay = if (panelSeen && !present) 90L else PANEL_WATCH_INTERVAL_MS
                handler.postDelayed({ pollPanelWatch(gen) }, nextDelay)
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * 纯日志 + 系统屏幕宽高判断方向是否变化（含旋转/分辨率变化）。
     * 变化时清空运行态几何并标记需重新采样，确保新方向不会沿用旧方向几何直接绘制。
     */
    private fun checkOrientationChange(sw: Int, sh: Int, reason: String): Boolean {
        if (sw <= 0 || sh <= 0) return false
        if (lastScreenW == sw && lastScreenH == sh) return false
        val first = lastScreenW == 0
        val before = when {
            first -> "未知"
            lastScreenW > lastScreenH -> "横屏"
            else -> "竖屏"
        }
        val after = if (sw > sh) "横屏" else "竖屏"
        lastScreenW = sw
        lastScreenH = sh
        needResample = true
        ArcCalibrator.clearLiveGeometry()
        ArcCalibrator.cancelGestureSampling()
        EventHub.log("手势", "INFO",
            if (first) "首次记录屏幕方向：$after（${sw}x${sh}，来源=$reason），下次绘制前将采样系统图标几何"
            else "方向变化（$reason）：$before → $after（${sw}x${sh}），运行态几何已清空，下次绘制前重新采样")
        return !first
    }

    /** 无障碍服务连接/断开：登记悬浮窗绘制通道、几何采样实例与面板退出探测 */
    fun registerService(service: AccessibilityService?) {
        OverlayController.registerFallbackService(service)
        ArcCalibrator.registerService(service)
        if (service == null) {
            stopPanelWatch()
            EventHub.log("无障碍", "INFO", "无障碍服务已断开，停止原生面板退出探测")
        }
    }

    /** 日志监听停止：清空状态并收起增强按钮 */
    fun onMonitorStopped() {
        finishGesture("日志监听已停止")
        suppressFor(600L)
        EventHub.log("手势", "INFO", "日志监听已停止 -> 清除状态并收起增强按钮")
    }

    /** 可选兜底硬超时：autoHideMs=0 时完全跟随系统手势，不按时长强制收起 */
    fun checkHardTimeout() {
        if (!OverlayController.isShowing) return
        val timeout = SettingsStore.get().autoHideMs
        if (timeout <= 0L) return
        if (System.currentTimeMillis() - shownAtMs >= timeout.coerceIn(3_000L, 120_000L)) {
            forceDismissAll("手势显示超时")
        }
    }

    private fun forceDismissAll(reason: String) {
        finishGesture(reason)
        suppressFor(1_500L)
        EventHub.log("手势", "INFO", "$reason -> 强制收起增强按钮")
    }

    /** ① 左右判定（Tasker Profile 56）：判左右 + 方向变化检测 + 绘制前采样/恢复运行态几何 */
    fun onSideDetected(detected: GestureSide, x: Int, screenW: Int) {
        blankTouchArmed = false
        cancelArm()
        cancelBlankClose()
        cancelSideRecovery()
        cancelHide()
        suppressUntilMs = 0L
        val (sw, sh) = OverlayController.screenSize(App.appContext)
        checkOrientationChange(if (sw > 0) sw else screenW, sh, "SIDE 日志")
        pendingSide = detected
        stopReceived = false
        geometryLocked = false
        recordSide(detected, "logcat x=$x")
        // 严格按「仅首次（初始化）或横竖屏/分辨率变化才重新采样」：
        // 方向未变且已有运行态/记忆几何时直接沿用，不再重新采样
        val rememberedGeo = ArcMemory.remembered(sw, sh)
        // 运行态几何也做合理性校验：不合法的残留值一律丢弃，交给记忆几何或重新采样
        val live = ArcLayout.liveGeometry
        if (live != null && !ArcLayout.isReasonableGeometry(live, sw, sh)) {
            ArcLayout.liveGeometry = null
            ArcLayout.liveGeometrySource = null
            EventHub.log("手势", "WARN", "运行态几何不合理，已丢弃并改由记忆几何/重新采样提供")
        }
        val sample = needResample || (ArcLayout.liveGeometry == null && rememberedGeo == null)
        val planText = if (sample) "绘制前启动系统图标采样" else "沿用已记录的记忆/运行态几何（不重新采样）"
        EventHub.log("手势", "DEBUG", "新手势 ACTION_DOWN -> $planText，等待显示广播")
        ArcCalibrator.onGestureStarted(sample) { geo ->
            // 回调在主线程：先记录运行态几何；若 STOP 广播已到达则立即绘制
            if (pendingSide == null || geometryLocked) return@onGestureStarted
            ArcLayout.liveGeometry = geo
            if (sample) ArcLayout.liveGeometrySource = "绘制前采样实测"
            needResample = false
            EventHub.log("手势", "DEBUG",
                "运行态几何已就绪：圆心(${geo.cx.roundToInt()},${geo.cy.roundToInt()}) " +
                    "半径${geo.radius.roundToInt()} 角度${geo.startAngle.roundToInt()}°~${geo.endAngle.roundToInt()}°")
            if (stopReceived) showWithGeometry(geo, if (sample) "绘制前采样实测" else "记忆/运行态几何")
        }
        // 不是每个 ACTION_DOWN 都会呼出六键：上滑进最近任务等手势不发 STOP 广播。
        if (OverlayController.isShowing && SettingsStore.get().closeOnBlankTouch) {
            sideRecoveryRunnable = Runnable {
                sideRecoveryRunnable = null
                if (side == null || !OverlayController.isShowing) return@Runnable
                blankTouchArmed = true
                EventHub.log("手势", "DEBUG", "新手势未产生显示广播 -> 恢复「点击空白」监听")
            }.also { handler.postDelayed(it, 600L) }
        }
    }

    /** ② 显示触发（Tasker Profile 82 / Task 83）：几何就绪后一次性绘制，绘制后锁定不再重绘 */
    fun onStopBroadcast() {
        cancelSideRecovery()
        val settings = SettingsStore.get()
        val s = side ?: pendingSide
        stopReceived = true
        if (s == null) {
            val sinceShown = System.currentTimeMillis() - shownAtMs
            val msg = if (shownAtMs > 0L && sinceShown in 0..500L) {
                "同批 ACTION_STOP_ONE_HANDED 广播已处理 -> 去重忽略"
            } else {
                "收到 ACTION_STOP_ONE_HANDED 广播，但尚未判定左右值 -> 忽略"
            }
            EventHub.log("手势", "DEBUG", msg)
            return
        }
        if (isSuppressed() || !settings.enabled) {
            EventHub.log("手势", "DEBUG", "收到显示广播，但处于收起保护期或未启用 -> 忽略")
            clearSide()
            return
        }
        val actions = settings.buttonsFor(s, foregroundPackage)
        if (actions.none { it.enabled }) {
            EventHub.log("手势", "DEBUG", "收到显示广播，但统一按钮组没有启用的按钮")
            clearSide()
            return
        }
        if (OverlayController.isShowing && OverlayController.lastSide == s) {
            EventHub.log("手势", "DEBUG", "同侧增强按钮已显示，不重复创建")
            clearSide()
            return
        }
        pendingSide = s
        val ready = ArcLayout.liveGeometry
        if (ready != null && ArcLayout.isReasonableGeometry(ready,
                OverlayController.screenSize(App.appContext).first,
                OverlayController.screenSize(App.appContext).second)) {
            showWithGeometry(ready, ArcLayout.liveGeometrySource ?: "运行态几何")
            return
        }
        // 几何未就绪：先不画轮盘，等待 SIDE 阶段启动的采样完成；超时只允许用「已记忆几何」绘制，
        // 没有记忆几何则本轮不绘制（不再用默认几何兜底），保持待重新采样，下一轮手势重新采样
        EventHub.log("手势", "DEBUG", "运行态几何尚未就绪，等待绘制前采样（最多 ${GEOMETRY_WAIT_TIMEOUT_MS}ms）")
        cancelShowTimeout()
        showTimeoutRunnable = Runnable {
            showTimeoutRunnable = null
            if (!stopReceived || geometryLocked || pendingSide == null) return@Runnable
            val (sw, sh) = OverlayController.screenSize(App.appContext)
            val remembered = ArcMemory.remembered(sw, sh)
                ?.takeIf { ArcLayout.isReasonableGeometry(it, sw, sh) }
            if (remembered == null) {
                EventHub.log("手势", "WARN",
                    "绘制前采样超时且无记忆几何 -> 本轮不绘制，保持待重新采样，下一轮手势重新采样")
                ArcCalibrator.cancelGestureSampling()
                pendingSide = null
                stopReceived = false
                geometryLocked = false
                needResample = true
                clearSide()
                return@Runnable
            }
            EventHub.log("手势", "WARN", "绘制前采样超时，使用已记忆几何一次性绘制，本轮不再重绘")
            showWithGeometry(remembered, "记忆几何兜底")
        }.also { handler.postDelayed(it, GEOMETRY_WAIT_TIMEOUT_MS) }
    }

    /** 一次性绘制轮盘组并锁定运行态几何；同一轮手势不再采样对比或重绘 */
    private fun showWithGeometry(geo: ArcLayout.ArcGeometry, reason: String) {
        val s = pendingSide ?: return
        val settings = SettingsStore.get()
        cancelShowTimeout()
        ArcCalibrator.cancelGestureSampling()
        ArcLayout.liveGeometry = geo
        ArcLayout.liveGeometrySource = reason
        needResample = false
        pendingSide = null
        stopReceived = false
        geometryLocked = true
        OverlayController.show(App.appContext, s, settings.buttonsFor(s, foregroundPackage), null)
        shownAtMs = System.currentTimeMillis()
        val (sw, sh) = OverlayController.screenSize(App.appContext)
        val caps = ArcLayout.ringCapacities(settings, sw, sh, App.appContext.resources.displayMetrics.density)
        val innerDrawn = minOf(
            settings.buttonsFor(s, ArcZone.INNER).count { it.enabled }, caps.firstOrNull() ?: 3)
        val outerDrawn = minOf(
            settings.buttonsFor(s, ArcZone.OUTER).count { it.enabled }, caps.drop(1).sum())
        EventHub.log("手势", "INFO",
            "ACTION_STOP_ONE_HANDED -> 显示${s.display} 统一按钮组 ×${innerDrawn + outerDrawn}" +
                "（三列同心圆，以系统第 4 个图标为基点，无＋号；几何=$reason）" +
                " · 屏幕 ${sw}x${sh}（${if (sw > sh) "横屏" else "竖屏"}）")
        clearSide()
        blankTouchArmed = false
        cancelArm()
        if (settings.closeOnBlankTouch) {
            val delay = settings.blankTouchDelayMs.coerceIn(0L, 2_000L)
            armRunnable = Runnable {
                armRunnable = null
                if (OverlayController.isShowing) {
                    blankTouchArmed = true
                    EventHub.log("手势", "DEBUG", "点击空白监听已启用（延迟 ${delay}ms）")
                }
            }.also { handler.postDelayed(it, delay) }
        }
        // #1 面板退出探测：跟随原生面板节点消失同步收起（只读，不重绘）
        startPanelWatch()
    }

    /**
     * ③ 点击空白关闭（Tasker Profile 84 / Task 64）：仅监听启用期间响应一次。
     */
    fun onBlankTouch(raw: String = "") {
        val settings = SettingsStore.get()
        if (!OverlayController.isShowing) {
            EventHub.log("手势", "DEBUG", "忽略空白触摸（未显示或空白监听未启用）")
            return
        }
        val action = when {
            raw.contains("ACTION_DOWN", ignoreCase = true) -> "DOWN"
            raw.contains("ACTION_UP", ignoreCase = true) -> "UP"
            else -> ""
        }
        val x = Regex("x=(-?[\\d.]+)").find(raw)?.groupValues?.getOrNull(1)?.toFloatOrNull()
        val y = Regex("y=(-?[\\d.]+)").find(raw)?.groupValues?.getOrNull(1)?.toFloatOrNull()
        if (raw.isNotBlank() && action == "UP") {
            // 松手兜底：抬起时落在图标上才执行；划过过程由透明滑动选择层实时处理震动与动画
            if (x != null && y != null) {
                val hit = OverlayController.hitTest(x, y)
                if (hit != null) {
                    EventHub.log("手势", "INFO",
                        "松手在增强按钮「${hit.second.label}」（x=${x.roundToInt()}, y=${y.roundToInt()}）-> 按日志坐标执行")
                    OverlayController.triggerAction(hit.second, hit.first, App.appContext,
                        source = "松手坐标命中")
                }
            }
            return
        }
        if (raw.isNotBlank() && action != "DOWN") return
        if (OverlayController.buttonPressed ||
            System.currentTimeMillis() - OverlayController.lastButtonDownMs < 350
        ) {
            EventHub.log("手势", "DEBUG", "正在点击增强按钮，忽略空白触摸关闭")
            return
        }
        if (raw.isNotBlank()) {
            if (x != null && y != null) {
                if (OverlayController.isPointInWheelTouchArea(x, y)) {
                    EventHub.log("手势", "DEBUG",
                        "手指按在轮盘图标热区（x=${x.roundToInt()}, y=${y.roundToInt()}）-> 交给滑动选择，不关闭轮盘")
                    return
                }
                // 系统第 2 列原生图标：由 Flyme 原生面板自己执行命令，本应用不做空白关闭、
                // 不发返回键取消原生面板、不设置抑制；轮盘随后由「面板退出探测」跟随收起。
                if (OverlayController.isPointInSystemIconArea(x, y)) {
                    EventHub.log("手势", "DEBUG",
                        "手指按在系统手势原生图标（x=${x.roundToInt()}, y=${y.roundToInt()}）-> 交给原生面板执行命令，不视为点击空白")
                    return
                }
                val hit = OverlayController.hitTest(x, y)
                if (hit != null) {
                    EventHub.log("手势", "DEBUG",
                        "手指按在增强按钮「${hit.second.label}」-> 等待停靠/松手，不视为点击空白")
                    return
                }
                if (SettingsStore.get().iconRunLog) {
                    EventHub.log("图标", "INFO",
                        "手指未命中轮盘图标（x=${x.roundToInt()}, y=${y.roundToInt()}）：" +
                            OverlayController.describeNearest(x, y))
                }
            }
        }
        if (!blankTouchArmed || !settings.closeOnBlankTouch) {
            EventHub.log("手势", "DEBUG", "忽略空白触摸（未显示或空白监听未启用）")
            return
        }
        cancelBlankClose()
        blankCloseRunnable = Runnable {
            blankCloseRunnable = null
            if (!blankTouchArmed || !OverlayController.isShowing) return@Runnable
            blankTouchArmed = false
            cancelArm()
            cancelSideRecovery()
            cancelHide()
            finishGesture("点击空白 -> 同步关闭增强按钮并关闭空白监听")
            suppressFor(800L)
        }.also { handler.postDelayed(it, 60L) }
    }

    /**
     * 滑动热区小窗的边角空白处按下：只按「点击空白」语义收起本应用轮盘。
     * 1.1.6/1.1.7 的大矩形滑动层会在此处主动 closeFlymeGesture 发返回键，导致用户点击
     * 系统第 2 列原生图标时面板被取消、命令无法执行；热区已缩小到图标本身，这里不再取消原生面板。
     * 「点击增强按钮后取消 Flyme 系统手势」仍只由 ActionExecutor 在真正执行动作时处理。
     */
    fun onWheelBlankDown() {
        if (!OverlayController.isShowing) return
        val settings = SettingsStore.get()
        if (!blankTouchArmed || !settings.closeOnBlankTouch) {
            EventHub.log("手势", "DEBUG", "滑动热区内空白触摸（空白监听未启用或仍在延迟期）-> 忽略")
            return
        }
        cancelBlankClose()
        blankTouchArmed = false
        EventHub.log("手势", "DEBUG", "滑动热区内空白触摸 -> 仅收起本应用轮盘，原生手势面板保持可点")
        finishGesture("点击空白 -> 同步关闭增强按钮并关闭空白监听")
        suppressFor(800L)
    }

    /** 点击 Flyme 原生快捷按钮（仅在无障碍回退通道开启时可能收到），兜底收起增强栏 */
    fun onSystemGestureButtonClicked() {
        if (!OverlayController.isShowing) return
        EventHub.log("手势", "INFO", "检测到 Flyme 原生快捷按钮被点击")
        forceDismissAll("系统手势按钮已点击")
    }

    /** 点击任一增强快捷按钮：先关闭空白监听，再立即收起整个增强手势栏 */
    fun onActionClicked(label: String) {
        blankTouchArmed = false
        cancelArm()
        cancelBlankClose()
        cancelSideRecovery()
        cancelHide()
        finishGesture("点击「$label」-> 立即收起整个增强手势栏并关闭空白监听")
        suppressFor(1_500L)
    }

    /** 前台包名只作诊断记录，不参与轮盘组选择与手势结束判定 */
    fun setForegroundPackage(pkg: String?) {
        if (pkg != foregroundPackage && !pkg.isNullOrBlank()) {
            EventHub.log("手势", "DEBUG", "前台应用：$pkg（轮盘组不区分应用）")
        }
        foregroundPackage = pkg
    }

    /** 预览 / 调试：手动显示指定侧按钮 */
    fun previewSide(target: GestureSide) {
        val settings = SettingsStore.get()
        val (sw, sh) = OverlayController.screenSize(App.appContext)
        if (ArcLayout.liveGeometry == null) {
            val remembered = ArcMemory.remembered(sw, sh)
                ?.takeIf { ArcLayout.isReasonableGeometry(it, sw, sh) }
            ArcLayout.liveGeometry = remembered ?: ArcLayout.defaultGeometry(settings, sw, sh)
            ArcLayout.liveGeometrySource = if (remembered != null) "预览/记忆几何" else "预览/默认几何"
        }
        val actions = settings.buttonsFor(target, foregroundPackage)
        OverlayController.show(App.appContext, target, actions, null, preview = true)
        EventHub.log("手势", "INFO", "预览${target.display}轮盘：只显示已添加图标，不绘制＋号")
        shownAtMs = System.currentTimeMillis()
    }

    /** 统一收起：清待绘制任务，但保留运行态/记忆几何供同方向下一次手势直接沿用（不再重新采样） */
    private fun finishGesture(reason: String) {
        stopPanelWatch()
        blankTouchArmed = false
        cancelArm()
        cancelBlankClose()
        cancelSideRecovery()
        cancelHide()
        cancelShowTimeout()
        ArcCalibrator.cancelGestureSampling()
        // 仅当本轮需要重新采样（首次/方向变化/无记忆超时未绘制）时才清掉运行态几何；
        // 正常实测或记忆几何保留，方向未变时下一次手势零延迟直接沿用
        if (needResample) ArcCalibrator.clearLiveGeometry()
        stopReceived = false
        geometryLocked = false
        pendingSide = null
        clearSide()
        OverlayController.dismiss(immediate = true)
        EventHub.log("手势", "INFO", reason)
    }

    private fun recordSide(newSide: GestureSide, reason: String) {
        side = newSide
        sideTimeMs = System.currentTimeMillis()
        EventHub.log("手势", "INFO", "判定为${newSide.display}（$reason）")
    }

    private fun clearSide() {
        side = null
        sideTimeMs = 0L
    }

    fun currentSide(): GestureSide? {
        val s = side
        return if (s != null && System.currentTimeMillis() - sideTimeMs <= SettingsStore.get().sideTtlMs) s else null
    }

    /** ④ 原生六键面板被系统手势结束（上滑进最近任务等），与空白点击监听状态无关 */
    private fun onPanelGone(reason: String) {
        if (!OverlayController.isShowing) return
        finishGesture("[$reason] -> 原生手势面板结束，同步收起增强按钮")
        suppressFor(400L)
    }

    enum class MatchKind { SIDE, STOP, BLANK, PANEL_GONE }

    /** 精确规则 + 宽松规则：兼容不同 Flyme 版本 SystemGesture 日志的细微差异 */
    fun matchLogKind(tag: String, message: String, s: AppSettings): MatchKind? {
        if (tag == s.logTagSide && message.contains(s.logMsgSide)) return MatchKind.SIDE
        if (tag == s.logTagStop && message.contains(s.logMsgStop)) return MatchKind.STOP
        if (tag == s.logTagBlank && message.contains(s.logMsgBlank)) return MatchKind.BLANK
        if (tag == s.logTagPanelGone && message.contains(s.logMsgPanelGone)) return MatchKind.PANEL_GONE
        if (tag == "WindowModeSlidGesture" &&
            message.contains("onRecentVisibilityChanged") && message.contains("type = 1")
        ) return MatchKind.PANEL_GONE
        if (!s.logLooseMatch) return null
        val t = tag.lowercase()
        val m = message.lowercase()
        if (t.contains("bottompressdetect") &&
            m.contains("notifygesturepretriggerbefore") &&
            m.contains("[-1]") && m.contains("action_down")) {
            return MatchKind.SIDE
        }
        // 横屏左侧滑出：WindowModeGestureListener 发 pre trigger behavior = [0]，不发 BottomPressDetect [-1]
        if (t.contains("windowmodegesturelistener") &&
            m.contains("notifygesturepretriggerbefore") &&
            m.contains("pre trigger behavior = [0]") && m.contains("action_down")) {
            return MatchKind.SIDE
        }
        // 排除本应用通过 am broadcast 自行发出的广播（from shell），避免自触发显示；
        if ((t.contains("activitymanager") || t.contains("am_wtf") || t.contains("intentfirewall")) &&
            m.contains("com.flyme.action_stop_one_handed") && !m.contains("from shell")) return MatchKind.STOP
        if (t.contains("mzphonewindowmanager") && m.contains("interceptmotionbeforequeueing")) {
            return MatchKind.BLANK
        }
        if (t.contains("systemgesture") && m.contains("misenteringrecents") && m.contains("ture")) {
            return MatchKind.PANEL_GONE
        }
        if (t.contains("windowmodeslidgesture") && m.contains("onrecentvisibilitychanged") &&
            m.contains("type = 1")) return MatchKind.PANEL_GONE
        return null
    }

    fun onLogEntry(tag: String, message: String, settings: AppSettings, width: Int) {
        // logcat 读取线程调用：统一转到主线程处理，避免与悬浮窗操作并发竞争
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { onLogEntry(tag, message, settings, width) }
            return
        }
        // 方向变化即时信号：纯日志识别，不依赖无障碍节点
        if (tag.contains("GestureManager") && message.contains("onDisplayChanged")) {
            val (sw, sh) = OverlayController.screenSize(App.appContext)
            val changed = checkOrientationChange(sw, sh, "onDisplayChanged")
            if (changed && OverlayController.isShowing) finishGesture("屏幕方向变化 -> 收起旧方向轮盘，等待重新采样")
            return
        }
        when (matchLogKind(tag, message, settings)) {
            MatchKind.SIDE -> {
                val patterns = listOfNotNull(
                    runCatching { Regex(settings.logXRegex) }.getOrNull(),
                    Regex("x=(-?[\\d.]+)"),
                    Regex("x:\\s*(-?[\\d.]+)")
                )
                val x = patterns.firstNotNullOfOrNull { regex ->
                    regex.find(message)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.roundToInt()
                }
                if (x != null) {
                    val threshold = (width * settings.sideThresholdRatio).roundToInt()
                    val detected = if (x < threshold) GestureSide.LEFT else GestureSide.RIGHT
                    EventHub.emit(GestureEvent.SideDetected(detected, x, message))
                    onSideDetected(detected, x, width)
                } else {
                    EventHub.log("手势", "WARN", "命中手势日志但未提取到 x 坐标：[$tag] ${message.take(180)}")
                }
            }
            MatchKind.STOP -> {
                EventHub.emit(GestureEvent.StopBroadcast(message))
                onStopBroadcast()
            }
            MatchKind.BLANK -> {
                EventHub.emit(GestureEvent.BlankTouch(message))
                onBlankTouch(message)
            }
            MatchKind.PANEL_GONE -> onPanelGone(if (message.contains("mIsEnteringRecents")) "进入最近任务" else "最近任务显示")
            null -> Unit
        }
    }
}
