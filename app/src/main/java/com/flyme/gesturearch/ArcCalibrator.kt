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
 * 首次引导 / 重新校准：读取 Flyme 原生手势面板六个按钮的实际中心点，
 * 最小二乘拟合拱形圆心、半径与角度，并微调到 AppSettings。
 *
 * 校准模式持续有效直到成功或用户取消，不设一次性超时窗口（避免离开 App 授权时失效）；
 * 每次唤出手势都会在面板绘制的多个时间点采样，并输出真实节点树供对齐。
 * 严格限定职责：只采集几何并写配置，不改变 Tasker 三条日志显隐判定主链路。
 */
object ArcCalibrator {
    data class Result(val ok: Boolean, val message: String, val pointCount: Int = 0)

    private data class NodeSample(
        val center: PointF, val w: Float, val h: Float,
        val cls: String, val text: String, val pkg: String
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var armed = false
    @Volatile private var lastAttemptMs = 0L
    @Volatile private var lastDiagMs = 0L
    @Volatile private var running = false
    @Volatile private var attemptCount = 0
    @Volatile private var lastStatus = "尚未开启校准"
    private var callback: ((Result) -> Unit)? = null
    @Volatile private var currentService: AccessibilityService? = null

    val isPending: Boolean get() = armed
    val statusText: String get() = lastStatus

    /** 无障碍服务连接时登记实例，确保采样始终能直接读取窗口树 */
    fun registerService(service: AccessibilityService?) {
        currentService = service
        if (service != null) {
            EventHub.log("校准", "DEBUG", "无障碍服务已登记，校准可直接读取窗口节点")
        }
    }

    /** 开启持续校准模式：此后每次唤出 Flyme 原生手势都会尝试识别六个按钮 */
    fun start(onResult: ((Result) -> Unit)? = null) {
        mainHandler.post {
            armed = true
            lastAttemptMs = 0L
            attemptCount = 0
            callback = onResult
            lastStatus = "校准中：请唤出 Flyme 原生手势，保持六个按钮不动"
            EventHub.log("校准", "INFO",
                "已进入持续校准模式（不会超时）：请从屏幕左下/右下角唤出 Flyme 原生手势，保持六个按钮不动")
            CalibrationBanner.show("拱形校准中：请唤出 Flyme 原生手势，保持六个按钮不动")
            Toast.makeText(App.appContext, "拱形自动校准已开始：请唤出 Flyme 原生手势", Toast.LENGTH_LONG).show()
            EventHub.emit(calibrationEvent(true, 0))
        }
    }

    fun cancel() {
        mainHandler.post {
            armed = false
            callback = null
            lastStatus = "已结束校准"
            CalibrationBanner.hide()
            EventHub.emit(calibrationEvent(false, 0))
        }
    }

    /** GestureCoordinator 收到显示广播时调用：原生面板比广播晚约 1.1 秒生效，多阶段采样 */
    fun onPanelShown() {
        if (!armed) return
        for (delay in longArrayOf(220L, 650L, 1_250L, 1_700L, 2_200L)) {
            mainHandler.postDelayed({ attemptAsync(currentService) }, delay)
        }
    }

    /** 无障碍服务收到窗口事件时调用（仅提供节点来源，不改变手势判定） */
    fun onAccessibilityEvent(service: AccessibilityService, event: AccessibilityEvent?) {
        currentService = service
        if (!armed || event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg == App.appContext.packageName) return
        attemptAsync(service)
    }

    private fun calibrationEvent(active: Boolean, points: Int): GestureEvent =
        GestureEvent.LogLine("校准", if (active) "等待原生手势 ($points 点)" else "校准结束", active)

    private fun attemptAsync(service: AccessibilityService?) {
        if (!armed || running) return
        val now = System.currentTimeMillis()
        if (now - lastAttemptMs < 250L) return
        lastAttemptMs = now
        running = true
        Thread {
            try {
                runAttempt(service)
            } catch (e: Throwable) {
                EventHub.log("校准", "WARN", "读取原生按钮节点异常：${e.javaClass.simpleName}: ${e.message}")
            } finally {
                running = false
            }
        }.apply { isDaemon = true }.start()
    }

    private fun runAttempt(service: AccessibilityService?) {
        val (screenW, screenH) = OverlayController.screenSize(App.appContext)
        if (screenW <= 0 || screenH <= 0) return
        val density = App.appContext.resources.displayMetrics.density

        attemptCount++
        val a11yNodes = service?.let { collectAccessibilityNodes(it) }.orEmpty()
        val shellNodes = collectUiautomatorNodes()
        val nodes = when {
            a11yNodes.size >= shellNodes.size && a11yNodes.isNotEmpty() -> a11yNodes
            shellNodes.isNotEmpty() -> shellNodes
            else -> emptyList()
        }
        val source = if (nodes === a11yNodes) "无障碍" else "Shell uiautomator"
        val candidates = candidateNodes(nodes, screenW, screenH, density)
        val points = pickArcPoints(candidates, screenW, screenH, density)
        val sample = points.take(8).joinToString(" ") { "(${it.x.roundToInt()},${it.y.roundToInt()})" }
        val now = System.currentTimeMillis()
        val diag = "$source 窗口节点 ${nodes.size} 个，按钮候选 ${candidates.size} 个，拱形点 ${points.size} 个（左侧坐标）：$sample"
        if (now - lastDiagMs > 4_000L) {
            lastDiagMs = now
            EventHub.log("校准", "DEBUG", diag)
            if (candidates.isNotEmpty()) {
                EventHub.log("校准/节点", "DEBUG", describeNodes(candidates.take(14)))
            }
        }
        // 屏幕常驻提示：让用户离开 App 后也能看到校准是否在进行、卡在哪一步
        if (armed) {
            lastStatus = when {
                nodes.isEmpty() -> "校准中 · 第${attemptCount}次：$source 未读到窗口节点（无障碍${a11yNodes.size}/Shell${shellNodes.size}）"
                points.size < 4 -> "校准中 · 第${attemptCount}次：$source 节点${nodes.size}，按钮候选${candidates.size}，拱形点${points.size}（不足4个）"
                else -> "校准中 · 第${attemptCount}次：$source 取到${points.size}个拱形点，正在拟合圆弧…"
            }
            CalibrationBanner.show(lastStatus)
        }
        if (points.size < 4) return

        val s = SettingsStore.get()
        val fit = ArcLayout.fitWithTaskerPrior(points, GestureSide.LEFT, screenW, screenH, s)
            ?: run {
                val prior = ArcLayout.defaultGeometry(s, screenW, screenH)
                val dev = points.map { p ->
                    val dx = p.x - prior.cx; val dy = p.y - prior.cy
                    abs(sqrt(dx.toDouble() * dx + dy.toDouble() * dy) - prior.radius).roundToInt()
                }
                EventHub.log("校准", "WARN",
                    "候选点偏离 Tasker 标定弧（${points.size} 个：$sample，径向偏差 ${dev.take(8)}px），等待下一次手势")
                if (armed) {
                    lastStatus = "校准中 · 第${attemptCount}次：${points.size}点偏离标定弧（偏差 ${dev.take(6)}px），继续等待"
                    CalibrationBanner.show(lastStatus)
                }
                return
            }
        val old = ArcLayout.defaultGeometry(s, screenW, screenH)
        if (!ArcLayout.isReasonableGeometry(fit.geometry, screenW, screenH)) {
            val msg = "校准结果不合理（圆心(${fit.geometry.cx.roundToInt()},${fit.geometry.cy.roundToInt()}) " +
                "半径${fit.geometry.radius.roundToInt()} 角度${fit.geometry.startAngle.roundToInt()}°~${fit.geometry.endAngle.roundToInt()}°），" +
                "已保留原标定，请重新校准"
            EventHub.log("校准", "WARN", msg)
            if (armed) {
                lastStatus = "校准中 · 第${attemptCount}次：$msg"
                CalibrationBanner.show(lastStatus)
            }
            return
        }
        s.arcCenterXRatio = fit.geometry.cx / screenW
        s.arcCenterYRatio = fit.geometry.cy / screenH
        s.arcRadiusRatio = fit.geometry.radius / screenW
        s.arcStartAngle = fit.geometry.startAngle
        s.arcEndAngle = fit.geometry.endAngle
        s.calibrated = true
        s.calibratedAtMs = System.currentTimeMillis()
        s.calibratedNodeCount = fit.pointCount
        SettingsStore.save()
        // 已显示的是旧几何按钮：收起即可，避免预览窗口在离开手势后残留覆盖其它界面。
        // 下次唤出手势由日志主链路按新几何正常显示。
        if (OverlayController.isShowing) {
            OverlayController.dismiss(immediate = true)
            EventHub.log("校准", "INFO", "已收起旧几何按钮，下次唤出手势按校准结果绘制")
        }
        val msg = "$source ${fit.mode}校准完成：${fit.pointCount} 个原生按钮，" +
            "圆心 (${fit.geometry.cx.roundToInt()}, ${fit.geometry.cy.roundToInt()}) " +
            "→ (${s.arcCenterXRatio.toString().take(7)}, ${s.arcCenterYRatio.toString().take(7)})，" +
            "基准半径 ${fit.geometry.radius.roundToInt()}px → 比例 ${s.arcRadiusRatio.toString().take(7)}" +
            "（原 ${old.radius.roundToInt()}px），角度 ${fit.geometry.startAngle.roundToInt()}°~${fit.geometry.endAngle.roundToInt()}°，" +
            "最大偏差 ${fit.maxResidualPx.roundToInt()}px" +
            if (fit.mode.startsWith("先验校验")) "（实测点不足以改进标定，几何参数保持不变）" else ""
        EventHub.log("校准", "INFO", msg)
        armed = false
        lastStatus = msg
        CalibrationBanner.show("✓ ${fit.mode}：${fit.pointCount}点 · 最大偏差 ${fit.maxResidualPx.roundToInt()}px · 下次唤出手势生效",
            success = true, autoHideMs = 4_000L)
        val result = Result(true, msg, fit.pointCount)
        mainHandler.post {
            callback?.invoke(result)
            callback = null
        }
        EventHub.emit(calibrationEvent(false, fit.pointCount))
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

    /** 无障碍窗口树：扫描所有非本应用窗口，逐窗口保留节点 */
    private fun collectAccessibilityNodes(service: AccessibilityService): List<NodeSample> {
        val out = ArrayList<NodeSample>()
        runCatching {
            service.windows?.forEach { w ->
                val root = w.root ?: return@forEach
                val pkg = root.packageName?.toString().orEmpty()
                if (pkg == App.appContext.packageName) return@forEach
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

    /** 放宽后的几何筛选：只排除明显不是底部图标的节点 */
    private fun candidateNodes(
        nodes: List<NodeSample>, screenW: Int, screenH: Int, density: Float
    ): List<NodeSample> {
        val minPx = 16f * density
        val maxPx = 220f * density
        val out = ArrayList<NodeSample>()
        for (n in nodes) {
            if (n.w < minPx || n.h < minPx || n.w > maxPx || n.h > maxPx) continue
            val ratio = n.w / n.h
            if (ratio < 0.3f || ratio > 3.2f) continue
            if (n.center.y < screenH * 0.35f || n.center.y > screenH * 0.99f) continue
            if (n.center.x < 0f || n.center.x > screenW.toFloat()) continue
            val minDist = 12f * density
            if (out.any { sqrt((it.center.x - n.center.x).toDouble() * (it.center.x - n.center.x) +
                    (it.center.y - n.center.y).toDouble() * (it.center.y - n.center.y)) < minDist }) continue
            out.add(n)
        }
        return out
    }

    /** 取一侧并按同尺寸聚类找六个原生按钮，镜像到左侧坐标 */
    private fun pickArcPoints(
        nodes: List<NodeSample>, screenW: Int, screenH: Int, density: Float
    ): List<PointF> {
        if (nodes.isEmpty()) return emptyList()
        val left = nodes.filter { it.center.x < screenW * 0.5f }
        val right = nodes.filter { it.center.x >= screenW * 0.5f }
        val chosen = when {
            left.size >= 6 && right.size >= 6 -> if (left.size >= right.size) GestureSide.LEFT else GestureSide.RIGHT
            left.size >= right.size -> GestureSide.LEFT
            else -> GestureSide.RIGHT
        }
        val mirrored = (if (chosen == GestureSide.LEFT) left else right).map { n ->
            val x = if (chosen == GestureSide.RIGHT) screenW - n.center.x else n.center.x
            NodeSample(PointF(x, n.center.y), n.w, n.h, n.cls, n.text, n.pkg)
        }
        // 原生六键尺寸一致：取尺寸最接近的最大簇，过滤其它图标
        var bestCluster = ArrayList<NodeSample>()
        for (seed in mirrored) {
            val cluster = mirrored.filter {
                abs(it.w - seed.w) <= maxOf(seed.w * 0.28f, 8f * density) &&
                abs(it.h - seed.h) <= maxOf(seed.h * 0.28f, 8f * density)
            }
            if (cluster.size > bestCluster.size) bestCluster = ArrayList(cluster)
        }
        val pool = if (bestCluster.size in 4..14) bestCluster else mirrored
        val lower = pool.filter { it.center.y >= screenH * 0.55f }
        val selected = if (lower.size >= 4) lower else pool
        // 不再按固定中心距离截断端点，全部交由圆拟合的离群点剔除处理
        return selected.map { it.center }.sortedBy { it.y }
    }
}
