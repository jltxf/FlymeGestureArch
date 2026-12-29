package com.flyme.gesturearch

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import kotlin.math.roundToInt

/**
 * 纯日志手势状态机（严格对应 Tasker 脚本 Flyme手势增强.prj.xml）：
 * 1) SystemGesture-BottomPressDetect 的 [-1] ACTION_DOWN + x 坐标 -> 判定 Left/Right，并关闭「点击空白」监听
 * 2) com.flyme.ACTION_STOP_ONE_HANDED 广播 -> 若已有左右值则显示对应侧拱形按钮，随后清空左右值，
 *    并延迟 blankTouchDelayMs（Tasker 为 400ms）后启用「点击空白」监听
 * 3) SystemGesture-MzPhoneWindowManager interceptMotionBeforeQueueing -> 在空白监听启用期间点击空白，
 *    立即关闭「点击空白」监听（单次触发）并收起全部增强按钮
 * 4) SystemGesture-SystemGesture mIsEnteringRecents / WindowModeSlidGesture onRecentVisibilityChanged
 *    -> 原生六键面板被系统手势（上滑进最近任务等）结束，同步收起增强按钮。
 *    这类 ACTION_DOWN 也会命中 SIDE，但不会发 ACTION_STOP_ONE_HANDED，所以不能只靠第 2 条恢复监听。
 *
 * 无障碍服务仅作为补充：既可作为悬浮窗绘制的可选回退通道，也用于轮盘显示期间确认原生手势面板
 * 是否仍然存在；面板退出（点击空白日志之外的情况）时同步收起轮盘。
 */
object GestureCoordinator {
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
    @Volatile private var suppressSetAtMs = 0L
    @Volatile var foregroundPackage: String? = null
        private set

    private var armRunnable: Runnable? = null
    private var hideRunnable: Runnable? = null
    private var blankCloseRunnable: Runnable? = null
    private var sideRecoveryRunnable: Runnable? = null
    private var triggerCheckRunnable: Runnable? = null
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
        val now = System.currentTimeMillis()
        suppressSetAtMs = now
        suppressUntilMs = now + ms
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

    private fun cancelTriggerCheck() {
        triggerCheckRunnable?.let { handler.removeCallbacks(it) }
        triggerCheckRunnable = null
    }

    /** 停止原生面板存在性监测（轮盘收起、切换或停止监听时调用） */
    private fun stopPanelWatch() {
        panelWatchGen++
        panelProbeToken++
        panelChecking = false
        panelSeen = false
        panelMissCount = 0
        panelTimeoutCount = 0
        cancelTriggerCheck()
    }

    /**
     * 轮盘显示后开始监测原生手势面板节点：面板被点击/取消/超时收起时，
     * 无障碍窗口树里的系统图标节点会消失，此时同步收起轮盘。
     * 依赖无障碍服务作为补充信号；无法读取节点时仍由「点击空白」日志兜底。
     */
    private fun startPanelWatch() {
        stopPanelWatch()
        if (!ArcCalibrator.hasAccessibilityService()) {
            EventHub.log("手势", "DEBUG", "无障碍未连接，不监测原生面板退出（仍可用点击空白关闭）")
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
                EventHub.log("手势", "DEBUG", "原生面板探测连续超时，停止退出监测（仍可用点击空白关闭）")
                stopPanelWatch()
                return@postDelayed
            }
            handler.postDelayed({ pollPanelWatch(gen) }, PANEL_PROBE_RETRY_DELAY_MS)
        }, PANEL_PROBE_TIMEOUT_MS)
        Thread {
            val probe = ArcCalibrator.probeSystemPanel()
            handler.post {
                // 已被停止或已被超时丢弃的探测结果直接忽略，不触碰新一轮探测的 panelChecking
                if (gen != panelWatchGen || token != panelProbeToken) return@post
                panelChecking = false
                if (probe == null) {
                    EventHub.log("手势", "DEBUG", "读取原生面板节点失败，停止面板退出监测（仍可用点击空白关闭）")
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
                            "（系统节点 ${probe.nodes} 个，图标簇 ${probe.clusters} 个，最大簇 ${probe.maxCluster} 点，弧校验 ${probe.arcLike}）")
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
                // 不因 isShowing 瞬时为 false 终止轮询：自动对齐重绘会先 dismiss 再重建窗口，
                // 轮询链一旦在此 return，面板真正退出时就再也检测不到。轮盘真正收起时由 stopPanelWatch 停止
                val nextDelay = if (panelSeen && !present) 90L else PANEL_WATCH_INTERVAL_MS
                handler.postDelayed({ pollPanelWatch(gen) }, nextDelay)
            }
        }.apply { isDaemon = true; start() }
    }


    /** 无障碍服务连接/断开：仅用于登记悬浮窗绘制的回退通道 */
    fun registerService(service: AccessibilityService?) {
        OverlayController.registerFallbackService(service)
        if (service == null) EventHub.log("无障碍", "INFO", "无障碍回退通道已断开")
    }

    /** 日志监听停止：清空左右值与待启用的空白监听，收起增强按钮 */
    fun onMonitorStopped() {
        blankTouchArmed = false
        cancelArm()
        cancelBlankClose()
        cancelSideRecovery()
        cancelHide()
        stopPanelWatch()
        suppressFor(600L)
        clearSide()
        OverlayController.dismiss(immediate = true)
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
        blankTouchArmed = false
        cancelArm()
        cancelBlankClose()
        cancelSideRecovery()
        cancelHide()
        stopPanelWatch()
        suppressFor(1_500L)
        clearSide()
        OverlayController.dismiss(immediate = true)
        EventHub.log("手势", "INFO", "$reason -> 强制收起增强按钮")
    }

    /** ① 左右判定（Tasker Profile 56）：同时禁用点击空白监听，等待显示广播 */
    fun onSideDetected(detected: GestureSide, x: Int) {
        blankTouchArmed = false
        cancelArm()
        cancelBlankClose()
        cancelSideRecovery()
        cancelHide()
        suppressUntilMs = 0L
        recordSide(detected, "logcat x=$x")
        EventHub.log("手势", "DEBUG", "新手势 ACTION_DOWN -> 关闭「点击空白」监听，等待显示广播")
        // 不是每个 ACTION_DOWN 都会呼出六键：上滑进最近任务等手势不发 STOP 广播。
        // 原实现只在 STOP 里恢复监听，导致这种情况监听永久关闭、增强按钮残留。
        if (OverlayController.isShowing && SettingsStore.get().closeOnBlankTouch) {
            sideRecoveryRunnable = Runnable {
                sideRecoveryRunnable = null
                if (side == null || !OverlayController.isShowing) return@Runnable
                blankTouchArmed = true
                EventHub.log("手势", "DEBUG", "新手势未产生显示广播 -> 恢复「点击空白」监听")
            }.also { handler.postDelayed(it, 600L) }
        }
    }

    /** ② 显示触发（Tasker Profile 82 / Task 83）：有左右值才显示，显示后清空左右值并延迟启用空白监听 */
    fun onStopBroadcast() {
        cancelSideRecovery()
        val settings = SettingsStore.get()
        val s = side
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
        // 没有已配置的图标就不绘制任何悬浮窗；＋号入口只存在于轮盘组管理页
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
        cancelBlankClose()
        OverlayController.show(App.appContext, s, actions, null)
        startPanelWatch()
        // 仅首次引导/手动校准待命中时读取原生按钮几何，不参与任何显隐判定
        ArcCalibrator.onPanelShown()
        shownAtMs = System.currentTimeMillis()
        val (sw, sh) = OverlayController.screenSize(App.appContext)
        val caps = ArcLayout.ringCapacities(settings, sw, sh, App.appContext.resources.displayMetrics.density)
        val innerDrawn = minOf(
            settings.buttonsFor(s, ArcZone.INNER).count { it.enabled }, caps.firstOrNull() ?: 3)
        val outerDrawn = minOf(
            settings.buttonsFor(s, ArcZone.OUTER).count { it.enabled }, caps.drop(1).sum())
        val visibleCount = innerDrawn + outerDrawn
        EventHub.log("手势", "INFO",
            "ACTION_STOP_ONE_HANDED -> 显示${s.display} 统一按钮组 ×$visibleCount（三列同心圆，以系统第 4 个图标为基点，无＋号）" +
                " · 屏幕 ${sw}x${sh}（${if (sw > sh) "横屏" else "竖屏"}）")
        // Tasker Task 83 末尾清除 %S_手势增强_左右值
        clearSide()
        // Tasker Task 18：等待 400ms 再启用「手势增强_点击空白处理」Profile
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
    }

    /**
     * ③ 点击空白关闭（Tasker Profile 84 / Task 64）：仅监听启用期间响应一次。
     *
     * 同一次 ACTION_DOWN 的 BLANK 日志通常比 SIDE 日志早 5~20ms 到达：
     * 新手势起点不能按屏幕边缘坐标猜测（会误伤拱形按钮区域内的取消点击），
     * 而是短暂等待 SIDE 日志；若收到 SIDE，onSideDetected 会取消本关闭任务。
     */
    fun onBlankTouch(raw: String = "") {
        val settings = SettingsStore.get()
        if (!OverlayController.isShowing) {
            EventHub.log("手势", "DEBUG", "忽略空白触摸（未显示或空白监听未启用）")
            return
        }
        // 只把带 ACTION_DOWN 的 MotionEvent 当作点击，结果行/抬起事件不参与处理
        if (raw.isNotBlank() && !raw.contains("ACTION_DOWN", ignoreCase = true)) return
        if (OverlayController.buttonPressed ||
            System.currentTimeMillis() - OverlayController.lastButtonDownMs < 350
        ) {
            EventHub.log("手势", "DEBUG", "正在点击增强按钮，忽略空白触摸关闭")
            return
        }
        // Flyme 原生手势面板会拦截部分落在轮盘内环的触摸（result=[1]、mActionNotpassToUser），
        // 此时悬浮窗 View 收不到事件，但系统日志仍带完整坐标；命中已绘制按钮则直接执行该动作。
        if (raw.isNotBlank()) {
            val x = Regex("x=(-?[\\d.]+)").find(raw)?.groupValues?.getOrNull(1)?.toFloatOrNull()
            val y = Regex("y=(-?[\\d.]+)").find(raw)?.groupValues?.getOrNull(1)?.toFloatOrNull()
            if (x != null && y != null) {
                val hit = OverlayController.hitTest(x, y)
                if (hit != null) {
                    EventHub.log("手势", "INFO",
                        "系统拦截触摸命中增强按钮「${hit.second.label}」（x=${x.roundToInt()}, y=${y.roundToInt()}）-> 按日志坐标执行")
                    OverlayController.triggerAction(hit.second, hit.first, App.appContext,
                        source = "系统拦截坐标命中")
                    return
                }
                if (SettingsStore.get().iconRunLog) {
                    EventHub.log("图标", "INFO",
                        "系统拦截触摸未命中轮盘图标（x=${x.roundToInt()}, y=${y.roundToInt()}）：" +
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
            // Tasker Profile 84 触发后立即禁用自身：只响应一次
            blankTouchArmed = false
            cancelArm()
            cancelSideRecovery()
            cancelHide()
            stopPanelWatch()
            suppressFor(800L)
            clearSide()
            EventHub.log("手势", "INFO", "点击空白 -> 同步关闭增强按钮并关闭空白监听")
            OverlayController.dismiss(immediate = true)
        }.also { handler.postDelayed(it, 60L) }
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
        stopPanelWatch()
        suppressFor(1_500L)
        clearSide()
        OverlayController.dismiss(immediate = true)
        EventHub.log("手势", "INFO", "点击「$label」-> 立即收起整个增强手势栏并关闭空白监听")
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
        val actions = settings.buttonsFor(target, foregroundPackage)
        OverlayController.show(App.appContext, target, actions, null, preview = true)
        EventHub.log("手势", "INFO", "预览${target.display}轮盘：只显示已添加图标，不绘制＋号")
        shownAtMs = System.currentTimeMillis()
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

    private fun scheduleHide(delayMs: Long, reason: String) {
        cancelHide()
        hideRunnable = Runnable {
            hideRunnable = null
            blankTouchArmed = false
            cancelArm()
            stopPanelWatch()
            OverlayController.dismiss(immediate = true)
            EventHub.log("手势", "INFO", "$reason -> 关闭增强按钮")
        }.also { handler.postDelayed(it, delayMs) }
    }

    private fun cancelHide() {
        hideRunnable?.let { handler.removeCallbacks(it) }
        hideRunnable = null
    }

    /** ④ 原生六键面板被系统手势结束（上滑进最近任务等），与空白点击监听状态无关 */
    private fun onPanelGone(reason: String) {
        if (!OverlayController.isShowing) return
        blankTouchArmed = false
        cancelArm()
        cancelBlankClose()
        cancelSideRecovery()
        cancelHide()
        stopPanelWatch()
        suppressFor(400L)
        clearSide()
        OverlayController.dismiss(immediate = true)
        EventHub.log("手势", "INFO", "[$reason] -> 原生手势面板结束，同步收起增强按钮")
    }

    /**
     * 抬手触发系统手势（notifyGestureTriggered supportGesture=[6]）本身不是面板退出信号，
     * 但原生面板随后通常会收起。若轮询此前未能确认面板存在（panelSeen=false），
     * 延迟 600ms 主动探测一次，确认面板已不在时同步收起轮盘，作为无障碍轮询的兜底。
     */
    fun onGestureTriggered() {
        if (!OverlayController.isShowing || panelSeen) return
        cancelTriggerCheck()
        triggerCheckRunnable = Runnable {
            triggerCheckRunnable = null
            if (!OverlayController.isShowing || panelSeen) return@Runnable
            Thread {
                val probe = ArcCalibrator.probeSystemPanel()
                handler.post {
                    if (!OverlayController.isShowing || panelSeen) return@post
                    if (probe != null && !probe.present) {
                        EventHub.log("手势", "DEBUG",
                            "抬手触发后探测原生面板已消失（系统节点 ${probe.nodes} 个，最大簇 ${probe.maxCluster} 点）")
                        onPanelGone("系统手势已触发且原生面板消失")
                    }
                }
            }.apply { isDaemon = true }.start()
        }.also { handler.postDelayed(it, 600L) }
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
        // 横屏左侧滑出时 BottomPressDetect 不发 [-1]，而是 WindowModeGestureListener
        // 发 pre trigger behavior = [0]（client=com.flyme.systemuitools），随后紧跟 STOP 广播
        if (t.contains("windowmodegesturelistener") &&
            m.contains("notifygesturepretriggerbefore") &&
            m.contains("pre trigger behavior = [0]") &&
            m.contains("action_down")) {
            return MatchKind.SIDE
        }
        // 排除本应用通过 am broadcast 自行发出的广播（from shell），避免自触发显示；
        // 只接受系统广播相关 Tag，避免 FlymeSceneRecognitionService / ContentCapture / OkHttp
        // 等转述旧日志文本被误判成真实广播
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
                    onSideDetected(detected, x)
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
