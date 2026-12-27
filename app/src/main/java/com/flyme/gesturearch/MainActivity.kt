package com.flyme.gesturearch

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.method.ScrollingMovementMethod
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tabsBar: LinearLayout
    private lateinit var content: android.widget.FrameLayout
    private lateinit var statusText: TextView
    private lateinit var logText: TextView
    private var currentTab = 0
    private var subPageOpen = false
    private var onboardingActive = false
    private var showRawLogs = true   // 默认显示原始 logcat 行，便于确认手势日志是否到达

    private var logRefreshScheduled = false
    private val logRefreshRunnable = Runnable {
        logRefreshScheduled = false
        refreshLogView()
    }

    private val eventListener: (GestureEvent) -> Unit = { event ->
        if (event is GestureEvent.LogLine) scheduleLogRefresh()
    }

    private val ticker = object : Runnable {
        override fun run() {
            refreshStatus()
            if (onboardingActive) Onboarding.refresh()
            handler.postDelayed(this, 1_500L)
        }
    }

    private fun scheduleLogRefresh() {
        if (currentTab != 3 || logRefreshScheduled) return
        logRefreshScheduled = true
        handler.postDelayed(logRefreshRunnable, 350L)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 250))
            setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 16f),
                dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(this@MainActivity, 10f))
        }
        header.addView(TextView(this).apply {
            text = "Flyme 手势拱形增强"
            textSize = 21f
            setTextColor(Color.rgb(15, 23, 42))
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        header.addView(label(this,
            "Shizuku 日志判定 + 悬浮窗权限绘制 · 严格对应 Tasker 脚本三条日志规则", 12f))
        statusText = label(this, "状态检测中…", 12f, Color.rgb(37, 99, 235)).apply {
            setPadding(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 10f))
        }
        header.addView(statusText)
        root.addView(header)

        tabsBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(tabsBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        content = android.widget.FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 301)
        }

        EventHub.addListener(eventListener)
        ShizukuBridge.init()
        reportLastCrash()
        renderTabs()
        switchTab(0)
        if (!SettingsStore.isOnboardingDone()) {
            onboardingActive = true
            showCustomPage(Onboarding.build(this) {
                onboardingActive = false
                Onboarding.detach()
                closeCustomPage()
            })
        }
        handleEditIntent(intent)
        handler.postDelayed(ticker, 300L)
        refreshStatus()
    }

    /** 预览时点击＋号：悬浮窗用 SINGLE_TOP 复用已在栈顶的本页面，intent 必须在这里接管 */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleEditIntent(intent)
    }

    private fun handleEditIntent(intent: Intent?) {
        if (intent?.getBooleanExtra("side_app_index", false) == true) {
            showSideAppIndex()
            return
        }
        val zone = intent?.getStringExtra("edit_zone") ?: return
        val side = intent.getStringExtra("edit_side") ?: GestureSide.LEFT.name
        val index = intent.getIntExtra("edit_index", -1)
        val z = runCatching { ArcZone.valueOf(zone) }.getOrNull() ?: return
        val s = runCatching { GestureSide.valueOf(side) }.getOrNull() ?: GestureSide.LEFT
        // ＋号显式标记新增，并统一把插入位置设为列表末尾，避免禁用图标/应用专属组造成索引错位
        val list = SettingsStore.get().buttonsFor(s, z)
        val create = intent?.getBooleanExtra("edit_create", false) == true || index >= list.size
        val targetIndex = if (create) list.size else index.coerceAtLeast(0)
        ActionSetupPages.openActionSetup(this, s, z, targetIndex, create)
    }

    private fun showSideAppIndex() {
        val pm = packageManager
        val apps = pm.getInstalledApplications(0).filter {
            (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0
        }.sortedBy { it.loadLabel(pm).toString() }
        val names = apps.map { "${it.loadLabel(pm)}  (${it.packageName})" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("侧边应用索引（${apps.size} 个）")
            .setItems(names) { _, which ->
                val pkg = apps[which].packageName
                ActionExecutor.execute(App.appContext, QuickAction(
                    "侧边应用", "📱", ActionType.OPEN_APP_SMALL_WINDOW, pkg,
                    iconPackage = pkg
                ))
            }.setNegativeButton("取消", null).show()
    }

    fun showCustomPage(view: android.view.View) {
        subPageOpen = true
        tabsBar.visibility = android.view.View.GONE
        content.removeAllViews()
        content.addView(view, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    fun closeCustomPage() {
        subPageOpen = false
        tabsBar.visibility = android.view.View.VISIBLE
        switchTab(1)
    }

    override fun onBackPressed() {
        if (subPageOpen) closeCustomPage() else super.onBackPressed()
    }

    private fun reportLastCrash() {
        val prefs = getSharedPreferences("crash_log", MODE_PRIVATE)
        val last = prefs.getString("last_crash", null) ?: return
        prefs.edit().remove("last_crash").apply()
        EventHub.log("崩溃", "ERROR", "上次未捕获异常：\n$last")
    }

    private fun renderTabs() {
        tabsBar.removeAllViews()
        val tabs = arrayOf("权限与状态", "轮盘组", "日志规则", "实时日志")
        tabs.forEachIndexed { idx, name ->
            val btn = Button(this).apply {
                text = name
                textSize = 13f
                val selected = idx == currentTab
                setTextColor(if (selected) Color.WHITE else Color.rgb(51, 65, 85))
                background = GradientDrawable().apply {
                    cornerRadius = dp(this@MainActivity, 8f).toFloat()
                    setColor(if (selected) Color.rgb(37, 99, 235) else Color.rgb(226, 232, 240))
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(this@MainActivity, 40f), 1f).apply {
                    setMargins(dp(this@MainActivity, 3f), 0, dp(this@MainActivity, 3f), dp(this@MainActivity, 10f))
                }
                setOnClickListener { switchTab(idx) }
            }
            tabsBar.addView(btn)
        }
    }

    private fun switchTab(tab: Int) {
        currentTab = tab
        renderTabs()
        content.removeAllViews()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        when (tab) {
            0 -> buildStatusTab(box)
            1 -> buildConfigTab(box)
            2 -> buildRulesTab(box)
            3 -> buildLogTab(box)
        }
        if (tab == 3) {
            content.addView(box, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            refreshLogView()
        } else {
            content.addView(ScrollView(this).apply { addView(box) },
                android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
        }
    }

    private fun buildStatusTab(box: LinearLayout) {
        val card = card(this, "权限与服务状态")
        card.addView(label(this,
            "① 启动 Shizuku（root 或无线调试）→ ② 授权并启动日志监听 → ③ 开启「显示在其他应用上层」权限 → ④ 从屏幕左下/右下角唤出魅族快捷手势。",
            12f))
        card.addView(label(this,
            "手势是否出现完全由系统日志判定（同 Tasker 脚本），无需无障碍；无障碍服务仅作为绘制通道的可选回退。",
            12f))
        val row1 = row(this,
            primaryButton(this, "授权 Shizuku / 获取日志权限") {
                ShizukuBridge.requestPermission(this)
                handler.postDelayed({
                    if (isFinishing || isDestroyed) return@postDelayed
                    Thread {
                        runCatching { ShizukuBridge.ensureLogAccess(applicationContext) }
                        handler.post { if (!isFinishing && !isDestroyed) refreshStatus() }
                    }.apply { isDaemon = true }.start()
                }, 900L)
            },
            primaryButton(this, "开启悬浮窗权限") {
                if (Build.VERSION.SDK_INT >= 23) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:$packageName")))
                }
            }
        )
        val row2 = row(this,
            primaryButton(this, "启动日志监听") {
                if (!ShizukuBridge.isPermissionGranted()) {
                    Toast.makeText(this, "请先授权 Shizuku", Toast.LENGTH_SHORT).show()
                    ShizukuBridge.requestPermission(this)
                } else {
                    LogcatMonitorService.start(this)
                    handler.postDelayed({ refreshStatus() }, 500L)
                }
            },
            primaryButton(this, "停止监听") {
                LogcatMonitorService.stop(this)
                handler.postDelayed({ refreshStatus() }, 400L)
            }
        )
        val row4 = row(this,
            primaryButton(this, "开启无障碍（可选回退）") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            primaryButton(this, "重新运行首次引导 / 校准") {
                SettingsStore.resetOnboarding()
                onboardingActive = true
                showCustomPage(Onboarding.build(this) {
                    onboardingActive = false
                    Onboarding.detach()
                    closeCustomPage()
                })
            }
        )
        card.addView(row1)
        card.addView(row2)
        card.addView(row4)
        box.addView(card)

        val info = card(this, "实现对应关系（源自 Tasker 脚本）")
        info.addView(label(this,
            "• SystemGesture-BottomPressDetect 的 [-1] ACTION_DOWN，正则 x=(\\d+)\\. 与 500/1080 比较 → 判定 Left/Right，并关闭「点击空白」监听（Profile 56）\n" +
            "• ActivityManager: ... com.flyme.ACTION_STOP_ONE_HANDED from system → 有左右值时显示拱形按钮，随后清空左右值（Profile 82 / Task 83）\n" +
            "• 显示后延迟 400ms 启用「点击空白」监听；SystemGesture-MzPhoneWindowManager interceptMotionBeforeQueueing 命中后关闭监听并收起全部按钮（Profile 84 / Task 64）\n" +
            "• 原 6 按钮坐标拟合圆心 (-67.4, 2193.4)、半径 673.7、角度 -79.7°~-10.6°（1080×2340）\n" +
            "• 按钮动作类型、直径(55dp)、内边距、网格列数等参考 LumiaGG/GestureEVO", 12f))
        box.addView(info)
    }

    private fun ensureAccessibilityForPreview(side: GestureSide) {
        GestureCoordinator.previewSide(side)
        handler.postDelayed({ refreshStatus() }, 200L)
    }

    private fun buildConfigTab(box: LinearLayout) {
        val s = SettingsStore.get()
        val base = card(this, "主开关与轮盘组几何")
        val (sw, sh) = OverlayController.screenSize(this)
        val geo = ArcLayout.defaultGeometry(s, sw, sh)
        base.addView(label(this,
            "圆心比例 (${s.arcCenterXRatio.toString().take(7)}, ${s.arcCenterYRatio.toString().take(7)}) · " +
            "基准半径 ${geo.radius.roundToInt()}px（比例 ${s.arcRadiusRatio.toString().take(7)}）· " +
            "角度 ${geo.startAngle.roundToInt()}°~${geo.endAngle.roundToInt()}° · " +
            if (s.calibrated) "已自动微调（${s.calibratedNodeCount} 个原生按钮）" else "Tasker 默认六点标定", 12f))
        base.addView(label(this,
            "辅助图标以系统图标弧为中间基准，内弧在其下方、外弧在其上方，各隔 ${s.dualArcGapRings} 个按钮格；" +
                "校准只微调角度与基准半径，圆心沿用 Tasker 标定（短弧无法可靠定圆心）。", 12f))
        base.addView(row(this,
            primaryButton(this, "重新校准拱形（唤起一次系统手势）") {
                ArcCalibrator.start { result ->
                    Toast.makeText(this, if (result.ok) "拱形已微调并按新位置重绘" else "校准未完成，已保留当前参数",
                        Toast.LENGTH_LONG).show()
                    handler.post { if (!isFinishing && !isDestroyed) switchTab(1) }
                }
            },
            primaryButton(this, "停止校准") {
                ArcCalibrator.cancel()
                Toast.makeText(this, "已停止校准并收起提示条", Toast.LENGTH_SHORT).show()
            }
        ))
        base.addView(checkBox(this, "启用手势增强", s.enabled) { s.enabled = it; SettingsStore.save() })
        base.addView(seekRow(this, "按钮数量", s.buttonCount, 1, 8, " 个") {
            s.buttonCount = it; SettingsStore.save()
        })
        base.addView(seekRow(this, "拱形径向偏移（负=内侧跟随）", s.arcOffsetDp.toInt(), -220, 120, " dp") {
            s.arcOffsetDp = it.toFloat(); SettingsStore.save()
        })
        base.addView(seekRow(this, "按钮直径", s.buttonDiameterDp, 40, 84, " dp") {
            s.buttonDiameterDp = it; SettingsStore.save()
        })
        base.addView(seekRow(this, "背景不透明度", s.backgroundAlpha, 60, 255, "") {
            s.backgroundAlpha = it; SettingsStore.save()
        })
        base.addView(seekRow(this, "淡入动画时长（0=即时）", s.animationDurationMs.toInt(), 0, 500, " ms") {
            s.animationDurationMs = it.toLong(); SettingsStore.save()
        })
        base.addView(label(this, "绘制通道（悬浮窗权限为默认，无障碍作为回退）", 12f))
        val channelSpinner = spinner(this,
            arrayOf("悬浮窗权限（TYPE_APPLICATION_OVERLAY）", "无障碍悬浮窗（回退）"),
            if (s.overlayMode == "ACCESSIBILITY") 1 else 0)
        channelSpinner.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                s.overlayMode = if (pos == 1) "ACCESSIBILITY" else "ALERT_WINDOW"
                OverlayController.dismiss()
                SettingsStore.save()
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        })
        base.addView(channelSpinner)
        base.addView(seekRow(this, "点击空白监听启用延迟（Tasker 为 400ms）", s.blankTouchDelayMs.toInt(), 0, 2_000, " ms") {
            s.blankTouchDelayMs = it.toLong(); SettingsStore.save()
        })
        val modeSpinner = spinner(this, arrayOf("拱形 ARC（跟随 Flyme）", "矩形网格 GRID（GestureEVO 风格）"),
            if (s.layoutMode == "GRID") 1 else 0)
        modeSpinner.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                s.layoutMode = if (pos == 1) "GRID" else "ARC"
                SettingsStore.save()
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        })
        base.addView(label(this, "排列方式", 12f))
        base.addView(modeSpinner)
        base.addView(seekRow(this, "网格列数（GRID 模式）", s.gridColumns, 1, 8, " 列") {
            s.gridColumns = it; SettingsStore.save()
        })
        base.addView(checkBox(this, "点击空白时同步关闭增强按钮（对应 Profile 84）", s.closeOnBlankTouch) {
            s.closeOnBlankTouch = it; SettingsStore.save()
        })
        base.addView(checkBox(this, "点击增强按钮后取消 Flyme 系统手势", s.closeSystemGestureOnAction) {
            s.closeSystemGestureOnAction = it; SettingsStore.save()
        })
        base.addView(checkBox(this, "打开应用默认以 Flyme 小窗显示（windowingMode=11）", s.openAppInSmallWindow) {
            s.openAppInSmallWindow = it; SettingsStore.save()
        })
        base.addView(checkBox(this, "空白 ＋ 号逐步添加模式（双弧动态布局）", s.plusMode) {
            s.plusMode = it; SettingsStore.save(); switchTab(1)
        })
        if (s.plusMode) {
            base.addView(seekRow(this, "区域3 内弧最多图标数", s.innerMaxCount, 1, 6, " 个") {
                s.innerMaxCount = it; SettingsStore.save(); switchTab(1)
            })
            base.addView(seekRow(this, "区域1 外弧最多环数（填满扩下一环）", s.outerMaxRings, 1, 6, " 环") {
                s.outerMaxRings = it; SettingsStore.save(); switchTab(1)
            })
            val sweepSpinner = spinner(this,
                arrayOf("跟随系统图标弧（推荐，上下两边平行）", "象限弧 90°", "宽弧 140°"),
                when { s.outerSweepAngle >= 115f -> 2; s.outerSweepAngle > 0f -> 1; else -> 0 })
            sweepSpinner.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: android.widget.AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                    s.outerSweepAngle = when (pos) { 1 -> 90f; 2 -> 140f; else -> 0f }
                    SettingsStore.save()
                }
                override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
            })
            base.addView(label(this, "区域1 外弧张角（填满当前环后向外扩下一环）", 12f))
            base.addView(sweepSpinner)
            base.addView(seekRow(this, "内/外弧相对系统图标间距（1.0 = 一个按钮格）",
                (s.dualArcGapRings * 10).roundToInt(), 4, 30, " 格") {
                s.dualArcGapRings = it / 10f; SettingsStore.save()
            })
        }
        val methods = arrayOf("广播 + 空白触摸（推荐）", "仅广播", "仅空白触摸", "模拟返回键", "不处理")
        val methodKeys = arrayOf("BROADCAST_TAP", "BROADCAST", "TAP", "BACK", "NONE")
        val closeSpinner = spinner(this, methods,
            methodKeys.indexOf(s.closeSystemGestureMethod).coerceAtLeast(0))
        closeSpinner.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                s.closeSystemGestureMethod = methodKeys[pos]
                SettingsStore.save()
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        })
        base.addView(label(this, "取消系统手势方式（若跳转后原生面板仍残留，可切换其它方式）", 12f))
        base.addView(closeSpinner)
        box.addView(base)

        val caps = ArcLayout.outerRingCapacities(
            s, OverlayController.screenSize(this).first, resources.displayMetrics.density
        )
        val outerCap = caps.sum()
        val zoneCard = card(this,
            "编辑轮盘组（区域3 内弧最多 ${s.innerMaxCount} 个 · 区域1 外弧最多 $outerCap 个 / ${caps.size} 环：${caps.joinToString("+")}）"
        )
        zoneCard.addView(label(this, "左右侧系统手势统一使用同一套图标，只按当前侧别镜像轮盘位置；初始均为空白，各显示一个＋号。", 12f))
        zoneCard.addView(label(this, "点预览后在屏幕上直接点＋号，即可跳转到「动作设置」→「选择要触发的事件」添加图标；配置参考 GestureEVO。", 12f))
        zoneCard.addView(row(this,
            primaryButton(this, "预览左侧轮盘") { ensureAccessibilityForPreview(GestureSide.LEFT) },
            primaryButton(this, "预览右侧轮盘") { ensureAccessibilityForPreview(GestureSide.RIGHT) },
            primaryButton(this, "收起预览") { OverlayController.dismiss() }
        ))
        for (zone in listOf(ArcZone.INNER, ArcZone.OUTER)) {
            val list = s.buttonsFor(GestureSide.LEFT, zone)
            zoneCard.addView(row(this,
                label(this, "轮盘组 · ${zone.display}（${list.size} 个）", 12f).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
                Button(this).apply {
                    text = "管理"; textSize = 11f
                    setOnClickListener { ActionSetupPages.openZoneManager(this@MainActivity, GestureSide.LEFT, zone) }
                },
                Button(this).apply {
                    text = "＋添加"; textSize = 11f
                    setOnClickListener {
                        ActionSetupPages.openActionSetup(this@MainActivity, GestureSide.LEFT, zone, list.size, true)
                    }
                }
            ))
        }
        zoneCard.addView(row(this,
            primaryButton(this, "恢复示例按钮") {
                s.innerButtons.addAll(AppSettings.exampleButtons().take(2))
                s.outerButtons.addAll(AppSettings.exampleButtons().take(2))
                SettingsStore.save(); switchTab(1)
            },
            primaryButton(this, "清空全部图标") {
                s.innerButtons.clear(); s.outerButtons.clear()
                SettingsStore.save(); switchTab(1)
            }
        ))
        box.addView(zoneCard)

        val overrideCard = card(this, "按应用区分轮盘组（对应 Tasker 包名判断）")
        overrideCard.addView(label(this, "已配置 ${s.appOverrides.size} 个应用覆盖规则；当某应用位于前台时优先使用其专属按钮组，左右侧仍是同一套。", 12f))
        s.appOverrides.keys.toList().forEach { pkg ->
            val row = row(this,
                label(this, pkg, 12f).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
                Button(this).apply {
                    text = "编辑"; textSize = 11f
                    setOnClickListener { editAppOverride(pkg) }
                },
                Button(this).apply {
                    text = "删除"; textSize = 11f
                    setOnClickListener {
                        s.appOverrides.remove(pkg); SettingsStore.save(); switchTab(1)
                    }
                }
            )
            overrideCard.addView(row)
        }
        overrideCard.addView(primaryButton(this, "＋ 添加应用专属规则") {
            val input = editText(this, GestureCoordinator.foregroundPackage.orEmpty(), "输入应用包名，例如 com.tencent.mm")
            AlertDialog.Builder(this).setTitle("添加应用专属按钮组").setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("添加") { _, _ ->
                    val pkg = input.text.toString().trim()
                    if (pkg.isNotEmpty()) {
                        if (!s.appOverrides.containsKey(pkg)) {
                            s.appOverrides[pkg] = AppOverride(packageName = pkg)
                            SettingsStore.save()
                        }
                        editAppOverride(pkg)
                    }
                }.show()
        })
        box.addView(overrideCard)

        val io = card(this, "配置备份")
        io.addView(row(this,
            primaryButton(this, "导出配置 JSON") {
                val text = SettingsStore.exportJson()
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("FlymeGestureArch", text))
                Toast.makeText(this, "配置已复制到剪贴板", Toast.LENGTH_SHORT).show()
            },
            primaryButton(this, "导入配置 JSON") {
                val input = editText(this, "", "粘贴之前导出的 JSON", singleLine = false)
                AlertDialog.Builder(this).setTitle("导入配置").setView(input)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("导入") { _, _ ->
                        if (SettingsStore.importJson(input.text.toString())) {
                            Toast.makeText(this, "导入成功", Toast.LENGTH_SHORT).show()
                            switchTab(1)
                        } else Toast.makeText(this, "JSON 格式错误", Toast.LENGTH_SHORT).show()
                    }.show()
            },
            primaryButton(this, "恢复默认") {
                SettingsStore.reset()
                switchTab(1)
            }
        ))
        box.addView(io)
    }

    private fun editAppOverride(pkg: String) {
        val s = SettingsStore.get()
        val ov = s.appOverrides[pkg] ?: return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this@MainActivity, 12f), 0, dp(this@MainActivity, 12f), 0)
        }
        val scroll = ScrollView(this).apply {
            addView(box)
        }
        box.addView(checkBox(this, "启用 $pkg 专属规则", ov.enabled) { ov.enabled = it; SettingsStore.save() })
        box.addView(label(this, "该应用在前台时，左右侧系统手势都显示这一套图标。", 12f))
        box.addView(ButtonEditor.buildListEditor(this, "应用专属按钮（左右统一）", ov.buttons) { SettingsStore.save() })
        AlertDialog.Builder(this).setTitle("编辑 $pkg").setView(scroll)
            .setPositiveButton("完成") { _, _ -> SettingsStore.save(); switchTab(1) }.show()
    }

    private fun buildRulesTab(box: LinearLayout) {
        val s = SettingsStore.get()
        val card = card(this, "Logcat 匹配规则（适配不同 Flyme 版本）")
        card.addView(label(this, "默认规则对应 Tasker 脚本并已放宽缓冲区与匹配；呼出手势后点「自动识别手势规则」可现场校准。", 12f))
        val fields = listOf(
            "日志缓冲区" to s.logBuffers,
            "左右判定 Tag" to s.logTagSide,
            "左右判定关键字" to s.logMsgSide,
            "x 坐标正则" to s.logXRegex,
            "显示广播 Tag" to s.logTagStop,
            "显示广播关键字" to s.logMsgStop,
            "空白点击 Tag" to s.logTagBlank,
            "空白点击关键字" to s.logMsgBlank,
            "面板结束 Tag" to s.logTagPanelGone,
            "面板结束关键字" to s.logMsgPanelGone
        )
        val edits = fields.map { (title, value) ->
            card.addView(label(this, title, 12f))
            val ed = editText(this, value, title)
            card.addView(ed)
            title to ed
        }
        card.addView(checkBox(this, "宽松匹配（兼容 Flyme 日志格式差异）", s.logLooseMatch) {
            s.logLooseMatch = it; SettingsStore.save()
        })
        card.addView(seekRow(this, "左右判定阈值（屏宽比例）", (s.sideThresholdRatio * 100).toInt(), 20, 80, " %") {
            s.sideThresholdRatio = it / 100f; SettingsStore.save()
        })
        card.addView(seekRow(this, "左右值有效时长", (s.sideTtlMs / 1000L).toInt(), 5, 600, " 秒") {
            s.sideTtlMs = it * 1000L; SettingsStore.save()
        })
        card.addView(label(this, "默认 0 秒 = 不自动收起，增强手势与 Flyme 原生六键同存同灭（原生按钮常驻时不会提前消失）。", 12f))
        card.addView(seekRow(this, "兜底超时（0=跟随系统手势）", (s.autoHideMs / 1000L).toInt(), 0, 60, " 秒") {
            s.autoHideMs = it * 1000L; SettingsStore.save()
        })
        card.addView(row(this,
            primaryButton(this, "保存规则并重启监听") {
                val map = edits.toMap()
                s.logBuffers = map["日志缓冲区"]?.text.toString().ifBlank { "main,system,crash,events,kernel" }
                s.logTagSide = map["左右判定 Tag"]?.text.toString().ifBlank { "SystemGesture-BottomPressDetect" }
                s.logMsgSide = map["左右判定关键字"]?.text.toString().ifBlank { "notifyGesturePreTriggerBefore" }
                s.logXRegex = map["x 坐标正则"]?.text.toString().ifBlank { "x=(\\d+)\\." }
                s.logTagStop = map["显示广播 Tag"]?.text.toString().ifBlank { "ActivityManager" }
                s.logMsgStop = map["显示广播关键字"]?.text.toString().ifBlank { "com.flyme.ACTION_STOP_ONE_HANDED" }
                s.logTagBlank = map["空白点击 Tag"]?.text.toString().ifBlank { "SystemGesture-MzPhoneWindowManager" }
                s.logMsgBlank = map["空白点击关键字"]?.text.toString().ifBlank { "interceptMotionBeforeQueueing" }
                s.logTagPanelGone = map["面板结束 Tag"]?.text.toString().ifBlank { "SystemGesture-SystemGesture" }
                s.logMsgPanelGone = map["面板结束关键字"]?.text.toString().ifBlank { "mIsEnteringRecents is ture" }
                SettingsStore.save()
                if (LogcatMonitorService.isRunning) {
                    LogcatMonitorService.stop(this)
                    handler.postDelayed({ LogcatMonitorService.start(this) }, 300L)
                }
                Toast.makeText(this, "规则已保存并重启监听", Toast.LENGTH_SHORT).show()
            },
            primaryButton(this, "自动识别手势规则") { autoDetectRule() }
        ))
        box.addView(card)
    }

    private fun autoDetectRule() {
        Toast.makeText(this, "正在扫描系统手势日志…", Toast.LENGTH_SHORT).show()
        Thread {
            val rule = ShizukuBridge.detectSideRule()
            handler.post {
                if (rule == null) {
                    EventHub.log("诊断", "WARN", "未能从历史日志识别手势规则，请先呼出一次 Flyme 手势再点此按钮")
                } else {
                    val s = SettingsStore.get()
                    s.logTagSide = rule.tag
                    s.logMsgSide = rule.message
                    s.logXRegex = rule.xRegex
                    s.logLooseMatch = true
                    SettingsStore.save()
                    EventHub.log("诊断", "INFO", "已套用识别到的规则：Tag=${rule.tag}，关键字=${rule.message}，正则=${rule.xRegex}")
                    if (LogcatMonitorService.isRunning) {
                        LogcatMonitorService.stop(this)
                        handler.postDelayed({ LogcatMonitorService.start(this) }, 300L)
                    }
                    Toast.makeText(this, "已套用识别规则", Toast.LENGTH_SHORT).show()
                }
                refreshLogView()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun buildLogTab(box: LinearLayout) {
        box.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        box.addView(label(this,
            "MATCH=命中触发规则；RAW=系统原始手势日志。若呼出手势时无 MATCH，点「抓取手势日志」核对真实标签；「录制小窗日志」用于抓取 Flyme 原生小窗打开应用时的真实启动参数。", 12f))
        logText = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.rgb(30, 41, 59))
            typeface = android.graphics.Typeface.MONOSPACE
            movementMethod = ScrollingMovementMethod()
            setBackgroundColor(Color.rgb(248, 250, 252))
            setPadding(dp(this@MainActivity, 8f), dp(this@MainActivity, 8f),
                dp(this@MainActivity, 8f), dp(this@MainActivity, 8f))
        }
        box.addView(logText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { setMargins(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 8f)) })
        box.addView(row(this,
            primaryButton(this, "复制日志") { copyLogs() },
            primaryButton(this, "清空日志") {
                EventHub.clearLogs()
                refreshLogView()
                Toast.makeText(this, "日志已清空", Toast.LENGTH_SHORT).show()
            },
            primaryButton(this, if (showRawLogs) "只看关键日志" else "显示原始日志") {
                showRawLogs = !showRawLogs
                switchTab(3)
            }
        ))
        box.addView(row(this,
            primaryButton(this, "抓取手势日志") { captureGestureDiagnostics() },
            primaryButton(this, "录制原生小窗日志") { captureSmallWindowDiagnostics() }
        ))
        box.addView(row(this,
            primaryButton(this, "测试小窗启动") { testSmallWindowLaunch() },
            primaryButton(this, "抓取原生面板节点") { capturePanelNodes() }
        ))
        box.addView(row(this,
            primaryButton(this, "测试 Shizuku Shell") {
                val r = ShizukuBridge.execShell("id; dumpsys window policy | head -n 2")
                EventHub.log("诊断", "INFO", "exit=${r.exitCode}\n${r.stdout}\n${r.stderr}".trim())
                refreshLogView()
            }
        ))
    }

    private fun testSmallWindowLaunch() {
        val s = SettingsStore.get()
        val allButtons = s.innerButtons + s.outerButtons +
            s.appOverrides.values.flatMap { it.buttons }
        val pkg = allButtons.firstOrNull {
            it.type == ActionType.OPEN_APP || it.type == ActionType.OPEN_APP_SMALL_WINDOW
        }?.value?.takeIf { it.contains('.') } ?: "com.tencent.mm"
        EventHub.log("诊断", "INFO", "测试小窗启动：$pkg（首选 mode=${s.smallWindowMode}，失败回退 freeform=5）")
        ActionExecutor.execute(this, QuickAction("测试小窗", "✦", ActionType.OPEN_APP_SMALL_WINDOW, pkg))
        refreshLogView()
    }

    private fun capturePanelNodes() {
        Thread {
            val snapshot = ArcCalibrator.capturePanelSnapshot()
            EventHub.log("校准/节点", "INFO", "当前界面节点快照：\n$snapshot")
            handler.post {
                runCatching {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Flyme面板节点", snapshot))
                }
                Toast.makeText(this, "节点快照已写入日志并复制（唤出手势时自动校准也会输出节点）", Toast.LENGTH_LONG).show()
                refreshLogView()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun captureSmallWindowDiagnostics() {
        if (!ShizukuBridge.isPermissionGranted()) {
            Toast.makeText(this, "请先授权 Shizuku", Toast.LENGTH_SHORT).show()
            return
        }
        EventHub.clearLogs()
        EventHub.log("诊断", "INFO", "开始录制 15 秒：请从屏幕左下/右下角滑出 Flyme 原生小窗菜单，点击任意应用，等待录制结束...")
        refreshLogView()
        Thread {
            val lines = ShizukuBridge.recordSmallWindowLaunch(15)
            val report = if (lines.isEmpty()) {
                listOf("（未捕获到小窗启动行；请在 15 秒录制期内真正点击一个应用）")
            } else lines
            report.take(100).forEach { EventHub.log("诊断/小窗", "INFO", it.take(320)) }
            EventHub.log("诊断", "INFO", "录制完成，共 ${lines.size} 行命中；结果已自动复制到剪贴板")
            val clip = report.joinToString("\n")
            handler.post {
                runCatching {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Flyme小窗启动日志", clip))
                }
                Toast.makeText(this, "小窗日志已复制（${lines.size} 行）", Toast.LENGTH_SHORT).show()
                refreshLogView()
            }
        }.apply { isDaemon = true }.start()
    }

    private val timeFormatter = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.CHINA)

    private fun formatLogs(): String = EventHub.recentLogs()
        .filter { showRawLogs || it.kind != "RAW" }
        .takeLast(120)
        .joinToString("\n") { e ->
            val time = synchronized(timeFormatter) { timeFormatter.format(java.util.Date(e.timeMs)) }
            "$time [${e.source}/${e.kind}] ${e.text.take(260)}"
        }

    private fun copyLogs() {
        val text = formatLogs()
        if (text.isBlank()) {
            Toast.makeText(this, "暂无日志可复制", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("FlymeGestureArch 日志", text))
        Toast.makeText(this, "已复制 ${EventHub.recentLogs().size} 条日志", Toast.LENGTH_SHORT).show()
    }

    private fun captureGestureDiagnostics() {
        Thread {
            val lines = ShizukuBridge.captureGestureLogLines()
            lines.forEach { EventHub.log("诊断", "RAW", it) }
            EventHub.log("诊断", "INFO", "抓取完成，共 ${lines.size} 行（呼出手势后立即抓取最准确）")
        }.apply { isDaemon = true }.start()
        handler.postDelayed({ refreshLogView() }, 400L)
    }

    private fun refreshLogView() {
        if (!::logText.isInitialized) return
        val text = formatLogs()
        if (logText.text?.toString() == text) return
        logText.text = text
        logText.post { logText.scrollTo(0, logText.bottom) }
    }

    private fun refreshStatus() {
        val shizuku = when {
            !ShizukuBridge.isBinderAlive() -> "未启动（请先运行 Shizuku）"
            ShizukuBridge.isPermissionGranted() -> "已授权 ✓"
            else -> "未授权本应用"
        }
        val readLogs = if (checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED)
            "已授予" else "由 Shizuku shell 读取"
        val alertWindow = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)
        statusText.text = buildString {
            append("Shizuku：$shizuku  |  日志：$readLogs\n")
            append("悬浮窗权限：${if (alertWindow) "已授予 ✓" else "未授予 ✗"}  |  ")
            append("绘制通道：${OverlayController.currentChannel()}\n")
            append("无障碍回退：${if (isAccessibilityEnabled()) "已开启 ✓" else "未开启（可选）"}  |  ")
            append("日志监听：${if (LogcatMonitorService.isRunning) "运行中 ✓" else "未运行"}\n")
            append("当前前台：${GestureCoordinator.foregroundPackage ?: "未知"}  |  ")
            append("增强按钮：${if (OverlayController.isShowing) "显示中" else "已收起"}")
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_GENERIC)
        return enabled.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    override fun onResume() {
        super.onResume()
        ShizukuBridge.init()
        refreshStatus()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(logRefreshRunnable)
        EventHub.removeListener(eventListener)
        super.onDestroy()
    }
}
