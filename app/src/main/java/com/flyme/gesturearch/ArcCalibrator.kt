package com.flyme.gesturearch

import android.accessibilityservice.AccessibilityService
import android.graphics.PointF
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 首次引导 / 手动校准 / 每次唤出自动对齐：读取 Flyme 原生手势面板 7 个图标节点的实际中心点，
 * 最小二乘拟合圆 + 7 等距槽位回归，得到圆心、半径与角度并写回 AppSettings。
 *
 * 每次唤出手势都会在多个时间点采样（动画稳定后取两次一致结果），自动对齐后立即重绘；
 * 严格限定职责：只采集几何并写配置，不改变 Tasker 三条日志显隐判定主链路。
 */
object ArcCalibrator {
    data class Result(val ok: Boolean, val message: String, val pointCount: Int = 0)

    /** 原生手势面板探测结果：窗口节点数、图标簇数量、最大簇点数与实测系统弧几何 */
    data class PanelProbe(
        val nodes: Int, val clusters: Int, val maxCluster: Int, val arcLike: Boolean = false,
        val fit: ArcLayout.SystemArcFit? = null
    ) {
        /**
         * 只按簇点数判断不够：面板退出后系统窗口仍会出现其他成组同尺寸节点
         * （实测 3 簇 / 13 点，以及切换应用瞬间 2 簇 / 5 点），都会被误判为面板仍在。
         * 必须以「6~7 个同尺寸节点组成符合系统面板几何的弧」作为存在条件。
         */
        val present: Boolean get() = arcLike
    }

    private data class NodeSample(
        val center: PointF, val w: Float, val h: Float,
        val cls: String, val text: String, val pkg: String
    )

    private data class FitDiag(
        val points: List<PointF>,
        val fit: ArcLayout.SystemArcFit?,
        val reason: String
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var armed = false
    @Volatile private var lastAttemptMs = 0L
    @Volatile private var lastDiagMs = 0L
    @Volatile private var lastNodeDiagMs = 0L
    @Volatile private var running = false
    @Volatile private var attemptCount = 0
    @Volatile private var samplingRun = 0
    @Volatile private var panelShownAtMs = 0L
    private var pendingAutoGeo: ArcLayout.ArcGeometry? = null
    @Volatile private var lastStatus = "尚未开启校准"
    private var callback: ((Result) -> Unit)? = null
    @Volatile private var currentService: AccessibilityService? = null
    /** 最近一次后台采样的窗口节点快照：让每次绘制轮盘时能零阻塞读取实时系统弧 */
    @Volatile private var cachedNodes: List<NodeSample> = emptyList()
    @Volatile private var cachedAtMs = 0L
    @Volatile private var cachedScreen = 0 to 0
    @Volatile private var lastBgSampleMs = 0L

    val isPending: Boolean get() = armed
    val statusText: String get() = lastStatus

    /** 无障碍服务连接时登记实例，确保采样始终能直接读取窗口树 */
    fun registerService(service: AccessibilityService?) {
        currentService = service
        if (service != null) {
            EventHub.log("校准", "DEBUG", "无障碍服务已登记，校准可直接读取窗口节点")
        }
    }

    fun hasAccessibilityService(): Boolean = currentService != null

    /**
     * 从候选簇中选出最可信的系统 7 图标弧：逐簇做圆心/半径/角度/7 槽等距校验，
     * 横竖屏统一按底角同心圆弧校验（由 ArcLayout.fitSystemArc 统一处理）。
     */
    private fun bestFit(
        clusters: List<List<PointF>>, sw: Int, sh: Int, minPoints: Int = 7
    ): ArcLayout.SystemArcFit? =
        clusters.mapNotNull { ArcLayout.fitSystemArc(it, sw, sh) }
            .filter { it.pointCount >= minPoints }
            .sortedWith(compareByDescending<ArcLayout.SystemArcFit> { it.pointCount }
                .thenBy { it.maxResidualPx }).firstOrNull()

    private fun rememberNodes(nodes: List<NodeSample>, sw: Int, sh: Int) {
        cachedNodes = nodes
        cachedAtMs = System.currentTimeMillis()
        cachedScreen = sw to sh
    }

    /**
     * 每次绘制轮盘前调用：用最近一次后台采样的窗口节点快照实时计算系统弧，
     * 与 ArcMemory 记忆的弧度/圆心/半径对比——一致则沿用记忆，有变化才采用新几何并更新记忆。
     * 纯内存计算、不阻塞主线程，缓存超过 700ms 或屏幕尺寸变化时视为失效。
     */
    fun syncFromCache(sw: Int, sh: Int, density: Float) {
        val nodes = cachedNodes
        if (nodes.isEmpty() || cachedScreen != sw to sh ||
            System.currentTimeMillis() - cachedAtMs > 700L) return
        val clusters = arcPointClusters(nodes, sw, sh, density)
        val fit = bestFit(clusters, sw, sh) ?: return
        val changed = ArcMemory.compareAndUpdate(fit.geometry, sw, sh)
        ArcLayout.liveGeometry = if (changed) fit.geometry
                                 else ArcMemory.remembered(sw, sh) ?: fit.geometry
    }

    /**
     * 探测当前无障碍窗口树中是否仍有 Flyme 原生手势面板，并同步刷新实测系统弧。
     * 先扫 systemui / systemuitools 窗口；横屏等场景下节点可能挂在其他窗口，
     * 未命中时再扫描全部窗口。返回 null 表示无障碍无法读取，调用方不应据此判为“已消失”。
     */
    fun probeSystemPanel(): PanelProbe? {
        val service = currentService ?: return null
        return try {
            val (sw, sh) = OverlayController.screenSize(App.appContext)
            if (sw <= 0 || sh <= 0) return null
            val density = App.appContext.resources.displayMetrics.density
            val sysNodes = collectAccessibilityNodes(service, onlySystemUi = true)
            var nodes = sysNodes
            var clusters = if (nodes.size < 4) emptyList() else arcPointClusters(nodes, sw, sh, density)
            var fit = bestFit(clusters, sw, sh, minPoints = 6)
            if (fit == null) {
                nodes = collectAccessibilityNodes(service, onlySystemUi = false)
                clusters = if (nodes.size < 4) emptyList() else arcPointClusters(nodes, sw, sh, density)
                fit = bestFit(clusters, sw, sh, minPoints = 6)
            }
            rememberNodes(nodes, sw, sh)
            if (fit != null && fit.pointCount >= 7) {
                val changed = ArcMemory.compareAndUpdate(fit.geometry, sw, sh)
                ArcLayout.liveGeometry = if (changed) fit.geometry
                                         else ArcMemory.remembered(sw, sh) ?: fit.geometry
                if (changed) OverlayController.refreshGeometry()
            }
            val best = clusters.maxByOrNull { it.size }
            val arcLike = best != null && best.size in 6..7 && fit != null && fit.pointCount in 6..7
            PanelProbe(nodes.size, clusters.size, best?.size ?: 0, arcLike, fit)
        } catch (_: Throwable) {
            null
        }
    }

    /** 兼容旧调用：面板是否存在（无法读取时返回 null） */
    fun hasSystemPanelNow(): Boolean? = probeSystemPanel()?.present

    /** 开启持续校准模式：此后每次唤出 Flyme 原生手势都会尝试识别 7 个系统图标 */
    fun start(onResult: ((Result) -> Unit)? = null) {
        mainHandler.post {
            armed = true
            samplingRun++
            lastAttemptMs = 0L
            attemptCount = 0
            callback = onResult
            lastStatus = "校准中：请唤出 Flyme 原生手势，保持七个图标不动"
            EventHub.log("校准", "INFO",
                "已进入持续校准模式（不会超时）：请从屏幕左下/右下角唤出 Flyme 原生手势，保持七个图标不动")
            CalibrationBanner.show("拱形校准中：请唤出 Flyme 原生手势，保持七个图标不动")
            Toast.makeText(App.appContext, "拱形自动校准已开始：请唤出 Flyme 原生手势", Toast.LENGTH_LONG).show()
            EventHub.emit(calibrationEvent(true, 0))
        }
    }

    fun cancel() {
        mainHandler.post {
            armed = false
            samplingRun++
            callback = null
            lastStatus = "已结束校准"
            CalibrationBanner.hide()
            EventHub.emit(calibrationEvent(false, 0))
        }
    }

    /** GestureCoordinator 收到显示广播时调用：无论是否手动校准，都自动采样系统 7 图标节点 */
    fun onPanelShown() {
        val gen = ++samplingRun
        panelShownAtMs = System.currentTimeMillis()
        pendingAutoGeo = null
        if (currentService == null && !armed) return
        val delays = if (armed) longArrayOf(40L, 160L, 360L, 620L, 950L, 1_400L, 2_000L)
                     else longArrayOf(30L, 90L, 180L, 320L, 520L, 800L, 1_200L, 1_800L)
        for (delay in delays) {
            mainHandler.postDelayed({
                if (gen != samplingRun) return@postDelayed
                val manual = armed
                if (!manual && !OverlayController.isShowing) return@postDelayed
                if (currentService == null && !manual) return@postDelayed
                attemptAsync(currentService, manual, scheduled = true)
            }, delay)
        }
    }

    /** 无障碍服务收到窗口事件时调用（提供节点来源并维持实时几何缓存，不改变手势判定） */
    fun onAccessibilityEvent(service: AccessibilityService, event: AccessibilityEvent?) {
        currentService = service
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg == App.appContext.packageName) return
        val now = System.currentTimeMillis()
        // 非手动校准时也做低频后台采样，让每次绘制轮盘都能从最新窗口节点实时算出系统弧
        if (!armed) {
            if (now - lastBgSampleMs >= 220L && isSystemUiPackage(pkg)) {
                lastBgSampleMs = now
                attemptAsync(service, manual = false, scheduled = true)
            }
            return
        }
        // 只在手势面板出现后的短窗口内做事件补充采样：
        // 校准开关可能长时间开启，若对任意窗口事件都去读节点，既浪费资源，也会和排程采样抢锁导致丢帧。
        val sincePanel = now - panelShownAtMs
        if (panelShownAtMs <= 0L || sincePanel !in 0..4_000L) return
        attemptAsync(service, true)
    }

    private fun calibrationEvent(active: Boolean, points: Int): GestureEvent =
        GestureEvent.LogLine("校准", if (active) "等待原生手势 ($points 点)" else "校准结束", active)

    private fun attemptAsync(service: AccessibilityService?, manual: Boolean,
                             scheduled: Boolean = false, retry: Int = 0) {
        if (manual && !armed) return
        if (running) {
            // 面板显示的时间窗很短：排程采样不能因上一次读取还没结束就被直接丢弃，稍后重试
            if (scheduled && manual && retry < 10) {
                mainHandler.postDelayed({
                    if (armed) attemptAsync(service, true, scheduled = true, retry = retry + 1)
                }, 90L)
            }
            return
        }
        val now = System.currentTimeMillis()
        // 排程采样不受 200ms 节流影响（节流只约束事件补充采样），保证每次唤出都有稳定的采样序列
        if (!scheduled && now - lastAttemptMs < 200L) return
        lastAttemptMs = now
        running = true
        Thread {
            try {
                runAttempt(service, manual)
            } catch (e: Throwable) {
                EventHub.log("校准", "WARN", "读取原生按钮节点异常：${e.javaClass.simpleName}: ${e.message}")
            } finally {
                running = false
            }
        }.apply { isDaemon = true }.start()
    }

    /** 手势几何写回配置（左右侧共用同一套镜像几何），返回是否相对旧值有变化 */
    private fun applyGeometry(fit: ArcLayout.SystemArcFit, screenW: Int, screenH: Int): Boolean {
        val s = SettingsStore.get()
        val geo = fit.geometry
        val old = ArcLayout.defaultGeometry(s, screenW, screenH)
        val changed = abs(geo.cx - old.cx) > 3f || abs(geo.cy - old.cy) > 3f ||
            abs(geo.radius - old.radius) > 4f ||
            abs(geo.startAngle - old.startAngle) > 0.6f ||
            abs(geo.endAngle - old.endAngle) > 0.6f
        // 圆心 X / 半径按短边归一化：竖屏短边=宽、横屏短边=高，校准结果横竖屏可复用
        val base = ArcLayout.baseSize(screenW, screenH)
        s.arcCenterXRatio = geo.cx / base
        s.arcCenterYRatio = geo.cy / screenH
        s.arcRadiusRatio = geo.radius / base
        s.arcStartAngle = geo.startAngle
        s.arcEndAngle = geo.endAngle
        s.arcOffsetDp = 0f
        s.calibrated = true
        s.calibratedAtMs = System.currentTimeMillis()
        s.calibratedNodeCount = fit.pointCount
        SettingsStore.save()
        ArcMemory.remember(geo, screenW, screenH)
        return changed
    }

    private fun runAttempt(service: AccessibilityService?, manual: Boolean) {
        val (screenW, screenH) = OverlayController.screenSize(App.appContext)
        if (screenW <= 0 || screenH <= 0) return
        val density = App.appContext.resources.displayMetrics.density

        attemptCount++
        var source = "无障碍"
        var nodes = service?.let { collectAccessibilityNodes(it) }.orEmpty()
        // 只有无障碍服务不可用时才用 uiautomator shell 兜底（一次 dump 可能耗时数秒）。
        // 无障碍可用但节点暂时少（手势面板正在创建/动画中）属于采样时机问题，快速失败等下一个采样点即可，
        // 否则 shell 会长时间占住 running 锁，把面板稳定后的所有排程采样全部吞掉（校准“没反应”的主因）。
        if (manual && service == null && nodes.size < 6) {
            val shellNodes = collectUiautomatorNodes()
            if (shellNodes.size > nodes.size) {
                nodes = shellNodes
                source = "Shell uiautomator"
            }
        }
        rememberNodes(nodes, screenW, screenH)
        val clusters = arcPointClusters(nodes, screenW, screenH, density)
        val fitResults = clusters.map { pts ->
            val (fit, reason) = ArcLayout.fitSystemArcDetailed(pts, screenW, screenH)
            FitDiag(pts, fit, reason)
        }
        val best = fitResults.filter { it.fit != null }
            .map { it.fit!! to it.points }
            .sortedWith(compareByDescending<Pair<ArcLayout.SystemArcFit, List<PointF>>> { it.first.pointCount }
                .thenBy { it.first.maxResidualPx }).firstOrNull()
        val now = System.currentTimeMillis()
        if (manual && now - lastDiagMs > 400L) {
            lastDiagMs = now
            val diag = if (fitResults.isEmpty()) "无候选簇"
            else fitResults.joinToString("；") { r ->
                val coords = r.points.joinToString(" ") { "(${it.x.roundToInt()},${it.y.roundToInt()})" }
                val f = r.fit
                if (f != null) "成功${r.points.size}点 圆心(${f.geometry.cx.roundToInt()},${f.geometry.cy.roundToInt()})" +
                    " 半径${f.geometry.radius.roundToInt()} 残差${f.maxResidualPx.roundToInt()}px 点：$coords"
                else "${r.points.size}点 失败[${r.reason}] 点：$coords"
            }
            EventHub.log("校准", "DEBUG", "$source 窗口节点 ${nodes.size} 个，候选簇 ${clusters.size} 个：$diag")
            if (clusters.isNotEmpty() && now - lastNodeDiagMs > 3_000L) {
                lastNodeDiagMs = now
                EventHub.log("校准/节点", "DEBUG", describeNodes(
                    nodes.filter { n ->
                        clusters.any { c -> c.any { p -> abs(p.x - n.center.x) < 2f && abs(p.y - n.center.y) < 2f } }
                    }.take(14)))
            }
        }
        if (best == null) {
            if (manual) {
                lastStatus = when {
                    nodes.isEmpty() -> "校准中 · 第${attemptCount}次：$source 未读到窗口节点"
                    clusters.isEmpty() -> "校准中 · 第${attemptCount}次：$source 节点${nodes.size}，未找到 7 图标规格的同尺寸节点簇"
                    else -> "校准中 · 第${attemptCount}次：候选簇 ${clusters.size} 个（最大 ${clusters.first().size} 点），" +
                        "拟合失败：${fitResults.firstOrNull()?.reason.orEmpty()}"
                }
                CalibrationBanner.show(lastStatus)
            }
            return
        }
        val fit = best.first
        val geo = fit.geometry
        val step = (geo.endAngle - geo.startAngle) / 6f
        val detail = "$source ${fit.pointCount} 个系统图标节点：圆心(${geo.cx.roundToInt()},${geo.cy.roundToInt()}) " +
            "半径 ${geo.radius.roundToInt()}px，角度 ${geo.startAngle.toString().take(5)}°~${geo.endAngle.toString().take(5)}°" +
            "（步长 ${step.toString().take(5)}°），圆残差 ${fit.maxResidualPx.roundToInt()}px，槽位残差 ${fit.slotResidualDeg.toString().take(4)}°"

        if (!manual) {
            // 每次唤出系统手势都实时计算圆心/半径/弧度，并与 ArcMemory 记住的几何对比：
            // 在容差内沿用原几何（不重绘、不闪烁）；确有变化才按新几何更新并原地微调图标位置。
            // 动画期间可能只剩 6 个节点，短弧拟合圆心易偏，因此自动定位要求完整 7 点。
            if (fit.pointCount < 7) return
            val pending = pendingAutoGeo
            if (pending != null && ArcMemory.closeTo(pending, screenW, screenH)) return
            val changed = ArcMemory.compareAndUpdate(geo, screenW, screenH)
            pendingAutoGeo = geo
            ArcLayout.liveGeometry = if (changed) geo else ArcMemory.remembered(screenW, screenH) ?: geo
            if (!changed) {
                EventHub.log("校准", "INFO", "实时弧线定位：$detail；与已记忆几何一致，沿用原来的不重绘")
                return
            }
            EventHub.log("校准", "INFO", "实时弧线定位：$detail；与记忆不一致，已按新几何更新列一/列三/扩张环")
            OverlayController.refreshGeometry()
            return
        }

        // 手动校准流程：写回并结束校准模式、回调与提示
        val old = ArcLayout.defaultGeometry(SettingsStore.get(), screenW, screenH)
        applyGeometry(fit, screenW, screenH)
        if (OverlayController.isShowing) {
            OverlayController.refreshGeometry()
            EventHub.log("校准", "INFO", "已按新几何重绘，并收起旧几何按钮")
        }
        val msg = "$detail（原圆心 ${old.cx.roundToInt()},${old.cy.roundToInt()} 半径 ${old.radius.roundToInt()}px）"
        EventHub.log("校准", "INFO", "校准完成：$msg")
        armed = false
        samplingRun++
        lastStatus = msg
        CalibrationBanner.show("✓ 实测对齐：${fit.pointCount} 点 · 残差 ${fit.maxResidualPx.roundToInt()}px · 已按新几何重绘",
            success = true, autoHideMs = 4_000L)
        val result = Result(true, msg, fit.pointCount)
        mainHandler.post {
            callback?.invoke(result)
            callback = null
        }
        EventHub.emit(calibrationEvent(false, fit.pointCount))
    }

    /** 原生面板收起时清空本次实时几何，避免残留到下一次不同方向/不同机型的绘制 */
    fun clearLiveGeometry() {
        ArcLayout.liveGeometry = null
        pendingAutoGeo = null
        cachedNodes = emptyList()
        cachedAtMs = 0L
    }

    /** 一键抓取当前原生面板节点特征，用于定位 Flyme 真实按钮节点 */
    fun capturePanelSnapshot(): String {
        val (screenW, screenH) = OverlayController.screenSize(App.appContext)
        val density = App.appContext.resources.displayMetrics.density
        val a11y = currentService?.let { collectAccessibilityNodes(it) }.orEmpty()
        val shell = collectUiautomatorNodes()
        val lines = ArrayList<String>()
        lines.add("屏幕 ${screenW}x${screenH} density=$density")
        lines.add("无障碍节点 ${a11y.size} 个：")
        lines.add(describeNodes(a11y.take(30), 200))
        lines.add("uiautomator 节点 ${shell.size} 个：")
        lines.add(describeNodes(shell.take(30), 200))
        return lines.joinToString("\n")
    }

    private fun describeNodes(nodes: List<NodeSample>, maxLine: Int = 220): String =
        if (nodes.isEmpty()) "（无）" else nodes.joinToString("\n") { n ->
            "cls=${n.cls.takeLast(28)} pkg=${n.pkg.takeLast(20)} " +
                "bounds=[${n.center.x.roundToInt()},${n.center.y.roundToInt()}] ${n.w.roundToInt()}x${n.h.roundToInt()} " +
                "text=${n.text.take(24)}".take(maxLine)
        }

    /** 无障碍窗口树：扫描非本应用窗口，逐窗口保留节点；onlySystemUi=true 时只扫描系统 UI/手势工具窗口 */
    private fun collectAccessibilityNodes(
        service: AccessibilityService, onlySystemUi: Boolean = false
    ): List<NodeSample> {
        val out = ArrayList<NodeSample>()
        runCatching {
            service.windows?.forEach { w ->
                val root = runCatching { w.root }.getOrNull() ?: return@forEach
                val pkg = root.packageName?.toString().orEmpty()
                if (pkg == App.appContext.packageName) return@forEach
                if (onlySystemUi && !isSystemUiPackage(pkg)) return@forEach
                val perWindow = ArrayList<NodeSample>()
                traverse(root, 0, pkg, perWindow)
                out.addAll(perWindow)
            }
        }
        return out
    }

    private fun traverse(
        node: AccessibilityNodeInfo?, depth: Int, pkg: String, out: MutableList<NodeSample>
    ) {
        if (node == null || depth > 24 || out.size > 300) return
        val r = Rect()
        runCatching { node.getBoundsInScreen(r) }
        if (!r.isEmpty) {
            val cls = runCatching { node.className?.toString().orEmpty() }.getOrDefault("")
            val text = runCatching { node.text?.toString().orEmpty() }.getOrDefault("")
            val nPkg = runCatching { node.packageName?.toString().orEmpty() }.getOrDefault(pkg)
            if (nPkg != App.appContext.packageName) {
                out.add(NodeSample(
                    PointF(r.centerX().toFloat(), r.centerY().toFloat()),
                    r.width().toFloat(), r.height().toFloat(), cls, text, nPkg
                ))
            }
        }
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            traverse(runCatching { node.getChild(i) }.getOrNull(), depth + 1, pkg, out)
        }
    }

    /** Shizuku shell 执行 uiautomator dump 解析全部节点 */
    private fun collectUiautomatorNodes(): List<NodeSample> {
        if (!ShizukuBridge.isPermissionGranted()) return emptyList()
        val cmd = "f=/data/local/tmp/flyme_arch_ui.xml; uiautomator dump \$f >/dev/null 2>&1; cat \$f 2>/dev/null; rm -f \$f"
        val r = ShizukuBridge.execShell(cmd, 9_000L)
        if (r.exitCode != 0 || r.stdout.isBlank()) {
            EventHub.log("校准", "DEBUG", "uiautomator dump 无输出：exit=${r.exitCode} ${r.stderr.take(120)}")
            return emptyList()
        }
        val nodeRegex = Regex("<node([^>]*)/?>")
        val boundsRegex = Regex("bounds=\"\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]\"")
        val attrRegex = Regex("([a-zA-Z-]+)=\"([^\"]*)\"")
        val out = ArrayList<NodeSample>()
        for (m in nodeRegex.findAll(r.stdout)) {
            val attrs = m.groupValues.getOrNull(1).orEmpty()
            val b = boundsRegex.find(attrs) ?: continue
            val x1 = b.groupValues[1].toIntOrNull() ?: continue
            val y1 = b.groupValues[2].toIntOrNull() ?: continue
            val x2 = b.groupValues[3].toIntOrNull() ?: continue
            val y2 = b.groupValues[4].toIntOrNull() ?: continue
            val map = HashMap<String, String>()
            attrRegex.findAll(attrs).forEach { map[it.groupValues[1]] = it.groupValues[2] }
            val pkg = map["package"].orEmpty()
            if (pkg == App.appContext.packageName) continue
            out.add(NodeSample(
                PointF((x1 + x2) / 2f, (y1 + y2) / 2f),
                (x2 - x1).toFloat(), (y2 - y1).toFloat(),
                map["class"].orEmpty(), map["text"].orEmpty() + map["content-desc"].orEmpty(), pkg
            ))
        }
        return out
    }

    private fun isSystemUiPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("systemui") || p.contains("systemuitools") || p.contains("system_ui")
    }

    /**
     * 从窗口节点里提取「底部拱形系统图标」候选簇：
     * - 只保留接近正方形、尺寸在 24~72dp 的图标节点，排除页面文字/容器；
     * - 优先使用 systemui / systemuitools 窗口里的节点，避免把前台页面图标误当成系统图标；
     * - 按尺寸聚类（同尺寸的 7 个系统图标会在同一簇），中心去重后按簇大小降序返回。
     * 注意：不能按屏幕中线把节点分成左右两侧——系统 7 图标靠中线一侧的 2~3 个会跨过中线，
     * 旧实现因此只拿到 4 个点导致校准一直失败。这里返回整簇，由 fitSystemArc 按整体重心判断侧别。
     */
    private fun arcPointClusters(
        nodes: List<NodeSample>, screenW: Int, screenH: Int, density: Float
    ): List<List<PointF>> {
        if (nodes.isEmpty()) return emptyList()
        val minPx = 24f * density
        val maxPx = 72f * density
        // 系统手势（单手模式）横竖屏都从屏幕左右下角滑出，7 个图标位于屏幕下半区的底角弧内
        val iconSized = nodes.filter { n ->
            n.w in minPx..maxPx && n.h in minPx..maxPx &&
                n.w / n.h in 0.62f..1.6f &&
                n.center.y >= screenH * 0.25f && n.center.y <= screenH * 1.01f &&
                n.center.x >= -40f && n.center.x <= screenW + 40f
        }
        if (iconSized.size < 4) return emptyList()
        val sysUi = iconSized.filter { isSystemUiPackage(it.pkg) }
        val pool = if (sysUi.size >= 4) sysUi else iconSized
        val clusters = ArrayList<List<PointF>>()
        val seen = HashSet<String>()
        for (seed in pool) {
            val tolW = maxOf(seed.w * 0.16f, 6f * density)
            val tolH = maxOf(seed.h * 0.16f, 6f * density)
            val group = pool.filter {
                abs(it.w - seed.w) <= tolW && abs(it.h - seed.h) <= tolH
            }
            if (group.size < 4) continue
            val pts = ArrayList<PointF>()
            for (n in group.sortedBy { it.center.y }) {
                val dup = pts.any {
                    sqrt((it.x - n.center.x).toDouble() * (it.x - n.center.x) +
                        (it.y - n.center.y).toDouble() * (it.y - n.center.y)) < 16.0
                }
                if (!dup) pts.add(n.center)
            }
            if (pts.size < 4) continue
            val key = pts.joinToString(";") { "${it.x.roundToInt()},${it.y.roundToInt()}" }
            if (seen.add(key)) clusters.add(pts)
        }
        return clusters.sortedByDescending { it.size }.take(6)
    }
}
