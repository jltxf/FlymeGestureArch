package com.flyme.gesturearch

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.method.ScrollingMovementMethod
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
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
    private lateinit var bottomBar: LinearLayout
    private lateinit var appRoot: LinearLayout
    private lateinit var headerView: LinearLayout
    private lateinit var content: android.widget.FrameLayout
    private var statusText: TextView? = null
    private var logText: TextView? = null
    // 底部导航：0 = 轮盘组，1 = 设置
    private var currentTab = 1
    // 设置页顶部四个功能：0 = 权限与状态，1 = 日志规则，2 = 实时日志（默认），3 = 关于
    private var settingsTab = 2
    private var subPageOpen = false
    private var lastAutoStartAttemptMs = 0L
    private var autoStartNotified = false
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
        if (subPageOpen || currentTab != 1 || settingsTab != 2 || logRefreshScheduled) return
        logRefreshScheduled = true
        handler.postDelayed(logRefreshRunnable, 350L)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AppUi.BG)
            setPadding(dp(this@MainActivity, 20f), dp(this@MainActivity, 14f),
                dp(this@MainActivity, 20f), dp(this@MainActivity, 12f))
        }
        val root = appRoot
        headerView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(this@MainActivity, 14f))
        }
        headerView.addView(AppUi.pageTitle(this, "手势轮盘增强", 26f).apply {
            setPadding(0, 0, 0, dp(this@MainActivity, 6f))
        })
        headerView.addView(label(this,
            "Shizuku 日志判定 + 悬浮窗权限绘制 · 严格对应 Tasker 脚本三条日志规则", 12f))
        root.addView(headerView)

        content = android.widget.FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 2f))
        }
        root.addView(bottomBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        setContentView(root)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 301)
        }

        EventHub.addListener(eventListener)
        ShizukuBridge.init()
        reportLastCrash()
        renderBottomBar()
        switchTab(1)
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

    /** 外部入口（快捷方式／动作设置）用 SINGLE_TOP 复用已在栈顶的本页面，intent 必须在这里接管 */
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
        // ＋号显式标记新增，并统一把插入位置设为列表末尾，避免禁用图标造成索引错位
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
        // 自定义页自带 GestureEVO 风格返回箭头与大标题，隐藏主页头部并去掉外层留白避免双重 padding
        bottomBar.visibility = android.view.View.GONE
        headerView.visibility = android.view.View.GONE
        appRoot.setPadding(0, 0, 0, 0)
        content.removeAllViews()
        content.addView(view, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    fun closeCustomPage() {
        subPageOpen = false
        bottomBar.visibility = android.view.View.VISIBLE
        headerView.visibility = android.view.View.VISIBLE
        appRoot.setPadding(dp(this, 20f), dp(this, 14f), dp(this, 20f), dp(this, 12f))
        switchTab(0)
    }

    override fun onBackPressed() {
        if (WheelVisualEditor.isShowing) {
            WheelVisualEditor.dismiss()
            return
        }
        if (subPageOpen) closeCustomPage() else super.onBackPressed()
    }

    private fun reportLastCrash() {
        val prefs = getSharedPreferences("crash_log", MODE_PRIVATE)
        val last = prefs.getString("last_crash", null) ?: return
        prefs.edit().remove("last_crash").apply()
        EventHub.log("崩溃", "ERROR", "上次未捕获异常：\n$last")
    }

    private fun renderBottomBar() {
        bottomBar.removeAllViews()
        val tabs = arrayOf("轮盘组", "设置")
        tabs.forEachIndexed { idx, name ->
            val selected = idx == currentTab
            val btn = AppUi.pillButton(this@MainActivity,
                if (selected) "✓  $name" else name,
                filled = selected, heightDp = 50f, textSize = 14.5f) {
                if (idx != currentTab) switchTab(idx)
            }.apply {
                setPadding(dp(this@MainActivity, 6f), 0, dp(this@MainActivity, 6f), 0)
                layoutParams = LinearLayout.LayoutParams(0, dp(this@MainActivity, 50f), 1f).apply {
                    setMargins(dp(this@MainActivity, 6f), 0, dp(this@MainActivity, 6f), 0)
                }
            }
            bottomBar.addView(btn)
        }
    }

    private fun switchTab(tab: Int) {
        currentTab = tab
        renderBottomBar()
        statusText = null
        logText = null
        content.removeAllViews()
        if (tab == 0) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            buildConfigTab(box)
            content.addView(ScrollView(this).apply { addView(box) },
                android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
        } else {
            val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            buildSettingsPage(container)
            content.addView(container, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
        refreshStatus()
        if (tab == 1 && settingsTab == 2) refreshLogView()
    }

    /** 设置页：顶部四个功能按钮（权限与状态 / 日志规则 / 实时日志 / 关于），默认实时日志 */
    private fun buildSettingsPage(container: LinearLayout) {
        val subBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 0)
        }
        val names = arrayOf("权限与状态", "日志规则", "实时日志", "关于")
        names.forEachIndexed { idx, name ->
            val selected = idx == settingsTab
            subBar.addView(AppUi.pillButton(this@MainActivity,
                if (selected) "✓  $name" else name,
                filled = selected, heightDp = 42f, textSize = 12f) {
                if (settingsTab != idx) {
                    settingsTab = idx
                    switchTab(1)
                }
            }.apply {
                isSingleLine = true
                setPadding(dp(this@MainActivity, 2f), 0, dp(this@MainActivity, 2f), 0)
                layoutParams = LinearLayout.LayoutParams(0, dp(this@MainActivity, 42f), 1f).apply {
                    setMargins(dp(this@MainActivity, 2f), 0, dp(this@MainActivity, 2f),
                        dp(this@MainActivity, 10f))
                }
            })
        }
        container.addView(subBar)
        val body = android.widget.FrameLayout(this)
        container.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        when (settingsTab) {
            0 -> {
                buildStatusTab(box)
                body.addView(ScrollView(this).apply { addView(box) },
                    android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    ))
            }
            1 -> {
                buildRulesTab(box)
                body.addView(ScrollView(this).apply { addView(box) },
                    android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    ))
            }
            3 -> {
                buildAboutTab(box)
                body.addView(ScrollView(this).apply { addView(box) },
                    android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    ))
            }
            else -> {
                buildLogTab(box)
                body.addView(box, android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
            }
        }
    }

    private fun buildStatusTab(box: LinearLayout) {
        val state = card(this, "当前状态")
        val st = label(this, "状态检测中…", 12f, AppUi.ACCENT).apply {
            background = AppUi.rounded(this@MainActivity, AppUi.ITEM, AppUi.ITEM_RADIUS)
            setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 10f),
                dp(this@MainActivity, 14f), dp(this@MainActivity, 10f))
        }
        statusText = st
        state.addView(st)
        box.addView(state)

        val card = card(this, "权限与服务状态")
        card.addView(label(this,
            "① 启动 Shizuku → ② 悬浮窗权限 → ③ 应用列表权限（必需）→ ④ 无障碍服务（必需）→ ⑤ 启动日志监听 → ⑥ 首次唤出系统手势校准。",
            12f))
        card.addView(label(this,
            "手势出现、左右与方向切换由系统日志判定；无障碍为必需权限，负责绘制前采样系统图标几何与原生面板退出兜底探测（只收起、不重绘）。",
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
        card.addView(label(this,
            "点击「启动日志监听」后会记住该状态：下次进入 App 且 Shizuku 已授权时自动恢复监听；点「停止监听」才会取消。", 12f))
        val row2 = row(this,
            primaryButton(this, "启动日志监听") {
                if (!ShizukuBridge.isPermissionGranted()) {
                    Toast.makeText(this, "请先授权 Shizuku", Toast.LENGTH_SHORT).show()
                    SettingsStore.setAutoStartMonitor(true)
                    ShizukuBridge.requestPermission(this)
                } else {
                    LogcatMonitorService.startByUser(this)
                    handler.postDelayed({ refreshStatus() }, 500L)
                }
            },
            primaryButton(this, "停止监听") {
                LogcatMonitorService.stopByUser(this)
                handler.postDelayed({ refreshStatus() }, 400L)
            }
        )
        val row3 = row(this,
            primaryButton(this, "开启读取应用列表（必需）") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")))
                handler.postDelayed({ refreshStatus() }, 800L)
            },
            primaryButton(this, "开启无障碍（必需）") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                handler.postDelayed({ refreshStatus() }, 800L)
            }
        )
        val row4 = row(this,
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
        card.addView(row3)
        card.addView(row4)
        box.addView(card)

        val a11yCard = card(this, "必需权限说明（应用列表 + 无障碍）")
        a11yCard.addView(label(this,
            "• 读取应用列表权限（必需）：读取已安装应用列表，供轮盘组管理页选择应用图标；在手机管家 → 权限管理 → 应用权限 → 本应用中开启「读取应用列表」。本应用不使用「获取应用使用情况」权限。\n" +
            "• 无障碍服务（必需）：首次唤起系统手势校准时读取系统实际画出的图标数量与节点位置；横竖屏变化后重新采样；绘制轮盘组之前先确定运行态几何，绘制后不再重绘。\n" +
            "• 原生面板退出探测：轮盘显示期间每 220ms 检查原生图标节点弧，面板以任何方式消失（上滑取消、返回键、超时、点击原生按钮等）都同步收起轮盘；只读节点判断存在性，不修改运行态几何、不触发重绘。\n" +
            "• 原生按钮点击兜底收起、前台包名诊断、动作执行与读屏文本、Shell/uiautomator 节点兜底。\n" +
            "• 绘制回退通道：悬浮窗权限不可用时改用无障碍悬浮窗（TYPE_ACCESSIBILITY_OVERLAY）绘制。\n" +
            "• 手势显示、左右判定与方向切换判定由 Shizuku 日志 + 系统屏幕宽高完成；无障碍只作为面板退出收起的兜底，不参与显示判定。",
            12f))
        box.addView(a11yCard)

        val info = card(this, "实现对应关系（源自 Tasker 脚本）")
        info.addView(label(this,
            "• SystemGesture-BottomPressDetect 的 [-1] ACTION_DOWN，正则 x=(\\d+)\\. 与 500/1080 比较 → 判定 Left/Right，并关闭「点击空白」监听（Profile 56）\n" +
            "• ActivityManager: ... com.flyme.ACTION_STOP_ONE_HANDED from system → 有左右值时显示拱形按钮，随后清空左右值（Profile 82 / Task 83）\n" +
            "• 显示后延迟 400ms 启用「点击空白」监听；SystemGesture-MzPhoneWindowManager interceptMotionBeforeQueueing 命中后关闭监听并收起全部按钮（Profile 84 / Task 64）\n" +
            "• 首次校准读取系统手势实际画出的图标数量与圆心、半径、弧度；连续同方向直接按运行态几何一次绘制，横竖屏变化时清空运行态几何并重新采样后再绘制\n" +
            "• 按钮动作类型、内边距、网格列数等交互参考 LumiaGG/GestureEVO（详见「设置 → 关于」）；辅助图标直径固定 ${ICON_DIAMETER_DP}dp 对齐 Flyme 原生六键", 12f))
        box.addView(info)
    }

    /** 「设置 → 关于」页：应用信息、版本、致谢与开源许可 */
    private fun buildAboutTab(box: LinearLayout) {
        val about = card(this, null)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val appIcon = runCatching { packageManager.getApplicationIcon(packageName) }.getOrNull()
        if (appIcon != null) {
            head.addView(android.widget.ImageView(this).apply { setImageDrawable(appIcon) },
                LinearLayout.LayoutParams(dp(this@MainActivity, 56f), dp(this@MainActivity, 56f)))
        }
        val pkgInfo = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        val vName = pkgInfo?.versionName ?: "1.1.1"
        val vCode = if (Build.VERSION.SDK_INT >= 28) {
            pkgInfo?.longVersionCode ?: 0L
        } else {
            @Suppress("DEPRECATION")
            (pkgInfo?.versionCode ?: 0).toLong()
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = "Flyme 手势拱形增强"
                textSize = 20f
                setTextColor(AppUi.TEXT)
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            addView(TextView(this@MainActivity).apply {
                text = "FlymeGestureArch · 版本 $vName（$vCode）"
                textSize = 12.5f
                setTextColor(AppUi.SUB)
                setPadding(0, dp(this@MainActivity, 4f), 0, 0)
            })
        }
        head.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(this@MainActivity, 16f), 0, 0, 0)
        })
        about.addView(head)
        about.addView(label(this,
            "面向 Flyme 系统的侧边手势增强工具：通过 Shizuku 读取系统手势日志，在系统原生手势图标弧外围绘制三列同心圆辅助轮盘，点击图标可执行动作或以小窗打开应用。",
            12.5f).apply { setPadding(0, dp(this@MainActivity, 14f), 0, 0) })
        box.addView(about)

        val credit = card(this, "致谢与引用")
        val creditText = label(this,
            "• 感谢酷安 @万花使者 提供最初的 Tasker 手势脚本；本项目的纯日志手势判定规则（SIDE / STOP / BLANK / PANEL_GONE）基于该脚本移植与扩展。\n" +
            "• 本项目参考了 GestureEVO 的界面设计、交互流程、代码设计与界面文案；GestureEVO 版权归其贡献者所有，采用 GPL-3.0-only 许可（Copyright © 2026 GestureEVO contributors）：\n" +
            "  https://github.com/LumiaGG/GestureEVO\n" +
            "• 本项目据此同样以 GNU GPL-3.0 发布，保留其版权与许可声明、公开完整对应源代码并标注修改。", 12f)
        linkify(creditText)
        credit.addView(creditText)
        box.addView(credit)

        val license = card(this, "开源许可与项目")
        val licenseText = label(this,
            "• 本项目以 GNU General Public License v3.0（GPL-3.0）发布，许可证全文见仓库内 LICENSE 文件。\n" +
            "• 项目仓库：https://github.com/jltxf/FlymeGestureArch\n" +
            "• 许可证全文：https://github.com/jltxf/FlymeGestureArch/blob/main/LICENSE\n" +
            "• 第三方组件：AndroidX Core KTX、Shizuku API / Provider / AIDL、Gson，均遵循 Apache-2.0 许可。", 12f)
        linkify(licenseText)
        license.addView(licenseText)
        box.addView(license)
    }

    private fun linkify(tv: TextView) {
        tv.movementMethod = LinkMovementMethod.getInstance()
        tv.setLinkTextColor(AppUi.ACCENT)
        Linkify.addLinks(tv, Linkify.WEB_URLS)
    }

    private fun buildConfigTab(box: LinearLayout) {
        // 轮盘组页：内嵌「轮盘 - 默认」内容（轮盘组 + 主开关/校准 + 轮盘预览 + 轮盘设置 + 预览回合按钮）
        WheelManagerPages.appendHomeContent(this, box)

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
                            switchTab(0)
                        } else Toast.makeText(this, "JSON 格式错误", Toast.LENGTH_SHORT).show()
                    }.show()
            },
            primaryButton(this, "恢复默认") {
                SettingsStore.reset()
                switchTab(0)
            }
        ))
        box.addView(io)
    }

    /** 「杂项设置」页内容：原「主开关与轮盘组几何」卡片（校准与启用手势增强已上移到轮盘组页顶部） */
    fun appendMiscSettings(box: LinearLayout) {
        val s = SettingsStore.get()
        val base = card(this, "主开关与轮盘组几何")
        val (sw, sh) = OverlayController.screenSize(this)
        val geo = ArcLayout.defaultGeometry(s, sw, sh)
        base.addView(label(this,
            "系统图标数 ${ArcLayout.systemIconCount(s)} · " +
            "圆心比例 (${s.arcCenterXRatio.toString().take(7)}, ${s.arcCenterYRatio.toString().take(7)}) · " +
            "基准半径 ${geo.radius.roundToInt()}px（比例 ${s.arcRadiusRatio.toString().take(7)}）· " +
            "角度 ${geo.startAngle.roundToInt()}°~${geo.endAngle.roundToInt()}° · " +
            if (s.calibrated) "已自动对齐（${s.calibratedNodeCount} 个系统图标）" else "默认几何（首次唤出会自动实测对齐）", 12f))
        val sysIcons = ArcLayout.systemIconCount(s)
        base.addView(label(this,
            "三列同心圆以系统手势中间图标所在射线为对齐基点：第 2 列为系统 $sysIcons 个图标，第 1 列（外侧）首环 $sysIcons 个与其径向一一对齐，超过后扩到 ${sysIcons + 2}、${sysIcons + 4}… 的下一环，第 3 列（内侧）固定 3 个；" +
                "第 1 / 3 列与系统图标至少保持 0.6 倍图标直径的边缘间隔（当前间距倍数 ${s.dualArcGapRings}，低于下限时按下限）。图标直径固定 ${ICON_DIAMETER_DP}dp。" +
                "列数策略：竖屏固定 3 列（第 3 列 + 第 1 列 + 第 1 列外扩列）；横屏默认 3 列，装不下全部图标且屏幕安全区允许时逐列外扩，最多扩 2 列（共 5 列）。" +
                "首次校准会读取系统实际画出的图标数量与圆心、半径、弧度。", 12f))
        base.addView(seekRow(this, "按钮数量", s.buttonCount, 1, 8, " 个") {
            s.buttonCount = it; SettingsStore.save()
        })
        base.addView(seekRow(this, "拱形径向偏移（负=内侧跟随）", s.arcOffsetDp.toInt(), -220, 120, " dp") {
            s.arcOffsetDp = it.toFloat(); SettingsStore.save()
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
        base.addView(checkBox(this, "轮盘组滑动选择：手指划过图标震动+动画，停在图标上执行点击", s.slideSelectEnabled) {
            s.slideSelectEnabled = it; SettingsStore.save()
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
        base.addView(checkBox(this, "轮盘组模式（同心圆环，跟随系统图标弧）", s.plusMode) {
            s.plusMode = it; SettingsStore.save()
        })
        if (s.plusMode) {
            base.addView(seekRow(this, "第 1 列最多外扩环数（竖屏固定 3 列；横屏容量不足时最多 5 列，此值为绝对上限）", s.outerMaxRings, 1, 6, " 环") {
                s.outerMaxRings = it; SettingsStore.save()
            })
            base.addView(seekRow(this, "第 1 / 3 列相对系统图标弧间距（1.0 = 系统相邻图标间距，下限 0.6 图标边缘间隔）",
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
        enableLogPrintSilently()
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
            "MATCH=命中规则；RAW=系统原始日志；图标=轮盘组图标运行日志。排查点击图标无效时先打开日志打印，再看 [图标/...] 行。", 11.5f))
        val s = SettingsStore.get()
        box.addView(checkBox(this, "轮盘组图标运行日志（默认开启）", s.iconRunLog) {
            s.iconRunLog = it; SettingsStore.save()
        }.apply {
            textSize = 12.5f
            setPadding(0, dp(this@MainActivity, 2f), 0, dp(this@MainActivity, 2f))
        })
        box.addView(checkBox(this, "点击图标显示 Toast 提示（默认关闭）", s.actionToast) {
            s.actionToast = it; SettingsStore.save()
        }.apply {
            textSize = 12.5f
            setPadding(0, dp(this@MainActivity, 2f), 0, dp(this@MainActivity, 2f))
        })
        box.addView(compactLogRow(
            (if (EventHub.printEnabled) "关闭日志打印" else "打开日志打印") to {
                setLogPrint(!EventHub.printEnabled)
            },
            "复制日志" to { copyLogs() },
            "清空日志" to {
                EventHub.clearLogs()
                refreshLogView()
                Toast.makeText(this, "日志已清空", Toast.LENGTH_SHORT).show()
            }
        ))
        box.addView(compactLogRow(
            (if (showRawLogs) "只看关键日志" else "显示原始日志") to {
                showRawLogs = !showRawLogs
                switchTab(1)
            },
            "抓取手势日志" to { captureGestureDiagnostics() },
            "录制小窗日志" to { captureSmallWindowDiagnostics() }
        ))
        box.addView(compactLogRow(
            "测试小窗启动" to { testSmallWindowLaunch() },
            "抓取面板节点" to { capturePanelNodes() },
            "测试 Shell" to {
                ensureLogPrintOn()
                val r = ShizukuBridge.execShell("id; dumpsys window policy | head -n 2")
                EventHub.log("诊断", "INFO", "exit=${r.exitCode}\n${r.stdout}\n${r.stderr}".trim())
                refreshLogView()
            }
        ))
        // 实时日志固定在最下方，占满其余全部高度，字号 12sp 便于阅读
        val logView = TextView(this).apply {
            textSize = 12f
            setTextColor(AppUi.TEXT)
            typeface = android.graphics.Typeface.MONOSPACE
            setLineSpacing(dp(this@MainActivity, 1f).toFloat(), 1.12f)
            movementMethod = ScrollingMovementMethod()
            background = AppUi.rounded(this@MainActivity, AppUi.CARD, AppUi.ITEM_RADIUS)
            setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 12f),
                dp(this@MainActivity, 12f), dp(this@MainActivity, 12f))
        }
        logText = logView
        box.addView(logView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { setMargins(0, dp(this@MainActivity, 4f), 0, 0) })
    }

    /** 实时日志页的紧凑操作按钮行：3 个并排、38dp 高，给日志区域留出足够高度 */
    private fun compactLogRow(vararg specs: Pair<String, (() -> Unit)?>): LinearLayout {
        val rowLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        specs.forEach { (label, onClick) ->
            rowLayout.addView(primaryButton(this, label) { onClick?.invoke() }.apply {
                textSize = 11.5f
                setPadding(dp(this@MainActivity, 4f), dp(this@MainActivity, 2f),
                    dp(this@MainActivity, 4f), dp(this@MainActivity, 2f))
                layoutParams = LinearLayout.LayoutParams(0, dp(this@MainActivity, 38f), 1f).apply {
                    setMargins(dp(this@MainActivity, 3f), dp(this@MainActivity, 3f),
                        dp(this@MainActivity, 3f), dp(this@MainActivity, 3f))
                }
            })
        }
        return rowLayout
    }

    private fun testSmallWindowLaunch() {
        ensureLogPrintOn()
        val s = SettingsStore.get()
        val allButtons = s.innerButtons + s.outerButtons
        val pkg = allButtons.firstOrNull {
            it.type == ActionType.OPEN_APP || it.type == ActionType.OPEN_APP_SMALL_WINDOW
        }?.value?.takeIf { it.contains('.') } ?: "com.tencent.mm"
        EventHub.log("诊断", "INFO", "测试小窗启动：$pkg（首选 mode=${s.smallWindowMode}，失败回退 freeform=5）")
        ActionExecutor.execute(this, QuickAction("测试小窗", "✦", ActionType.OPEN_APP_SMALL_WINDOW, pkg))
        refreshLogView()
    }

    private fun capturePanelNodes() {
        ensureLogPrintOn()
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
        ensureLogPrintOn()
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
        if (!EventHub.printEnabled) {
            Toast.makeText(this, "日志打印已关闭，请先点击「打开日志打印」", Toast.LENGTH_SHORT).show()
            return
        }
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
        ensureLogPrintOn()
        Thread {
            val lines = ShizukuBridge.captureGestureLogLines()
            lines.forEach { EventHub.log("诊断", "RAW", it) }
            EventHub.log("诊断", "INFO", "抓取完成，共 ${lines.size} 行（呼出手势后立即抓取最准确）")
        }.apply { isDaemon = true }.start()
        handler.postDelayed({ refreshLogView() }, 400L)
    }

    private fun refreshLogView() {
        val tv = logText ?: return
        val text = if (!EventHub.printEnabled) LOG_OFF_HINT
            else formatLogs().ifBlank { "日志打印已开启，等待日志…" }
        if (tv.text?.toString() == text) return
        tv.text = text
        tv.post { tv.scrollTo(0, tv.bottom) }
    }

    /** 切换日志打印开关并立即重建当前页（按钮文案与日志区同步更新） */
    private fun setLogPrint(enabled: Boolean) {
        EventHub.printEnabled = enabled
        SettingsStore.setLogPrintEnabled(enabled)
        if (enabled) {
            EventHub.log("日志", "INFO", "日志打印已开启")
        } else {
            // 关闭即清空缓冲：再次打开时只看到新产生的日志，不残留关闭前内容
            EventHub.clearLogs()
        }
        switchTab(1)
    }

    /** 诊断类按钮被点击时若日志打印未开启，自动打开并重建页面，避免结果无处显示 */
    private fun ensureLogPrintOn() {
        if (EventHub.printEnabled) return
        enableLogPrintSilently()
        switchTab(1)
    }

    /** 仅打开日志打印、不重建页面（用于非实时日志页的诊断按钮，避免丢失未保存输入） */
    private fun enableLogPrintSilently() {
        if (EventHub.printEnabled) return
        EventHub.printEnabled = true
        SettingsStore.setLogPrintEnabled(true)
    }

    /** 上次点过「启动日志监听」且 Shizuku 已授权：进入 App 时自动恢复监听 */
    private fun maybeAutoStartMonitor() {
        if (!SettingsStore.isAutoStartMonitor()) {
            autoStartNotified = false
            return
        }
        if (LogcatMonitorService.isRunning) {
            autoStartNotified = false
            return
        }
        if (!ShizukuBridge.isPermissionGranted()) return
        val now = System.currentTimeMillis()
        if (now - lastAutoStartAttemptMs < 3_000L) return
        lastAutoStartAttemptMs = now
        if (!autoStartNotified) {
            autoStartNotified = true
            EventHub.log("服务", "INFO", "Shizuku 已授权，自动恢复上次开启的日志监听")
        }
        LogcatMonitorService.start(applicationContext)
    }

    private fun refreshStatus() {
        maybeAutoStartMonitor()
        val tv = statusText ?: return
        val shizuku = when {
            !ShizukuBridge.isBinderAlive() -> "未启动（请先运行 Shizuku）"
            ShizukuBridge.isPermissionGranted() -> "已授权 ✓"
            else -> "未授权本应用"
        }
        val readLogs = if (checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED)
            "已授予" else "由 Shizuku shell 读取"
        val alertWindow = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)
        tv.text = buildString {
            append("Shizuku：$shizuku  |  日志：$readLogs\n")
            append("悬浮窗权限：${if (alertWindow) "已授予 ✓" else "未授予 ✗"}  |  ")
            append("读取应用列表：${if (isAppListPermissionEnabled(this@MainActivity)) "已授予 ✓" else "未授予 ✗（必需）"}\n")
            append("绘制通道：${OverlayController.currentChannel()}\n")
            append("无障碍（必需）：${if (isAccessibilityEnabled()) "已开启 ✓" else "未开启 ✗"}  |  ")
            append("日志监听：${if (LogcatMonitorService.isRunning) "运行中 ✓" else "未运行"}\n")
            append("系统图标数：${SettingsStore.get().systemIconCount.takeIf { it > 0 } ?: "未首次校准"}  |  ")
            append("运行态几何：${if (ArcLayout.liveGeometry != null) "已就绪" else "未采样"}\n")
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

    override fun onPause() {
        super.onPause()
        // 离开应用时收起编辑轮盘悬浮窗，避免悬浮层残留
        if (WheelVisualEditor.isShowing) WheelVisualEditor.dismiss()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(logRefreshRunnable)
        EventHub.removeListener(eventListener)
        super.onDestroy()
    }
}

private const val LOG_OFF_HINT = "日志打印已关闭\n\n" +
    "默认不记录、不显示日志（不影响手势判定与轮盘使用）。\n" +
    "点击上方「打开日志打印」后，这里会实时显示手势与诊断日志。"
