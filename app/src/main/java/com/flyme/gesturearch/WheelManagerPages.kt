package com.flyme.gesturearch

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/**
 * 轮盘组管理（对齐 GestureEVO「轮盘 - 默认」设置页的卡片式结构）：
 * 轮盘组 / 轮盘预览 / 轮盘设置（可折叠）/ 编辑轮盘内容，＋号直接进入「添加图标」界面。
 * 轮盘预览本身只显示已添加图标，＋号入口放在本页。
 */
object WheelManagerPages {
    private val BG = AppUi.BG
    private val CARD = AppUi.CARD
    private val ITEM = AppUi.ITEM
    private val ACCENT = AppUi.ACCENT
    private val TEXT = AppUi.TEXT
    private val SUB = AppUi.SUB
    private val TEAL = AppUi.TEAL

    private fun dp(c: Context, v: Float): Int = (c.resources.displayMetrics.density * v).roundToInt()

    private fun page(activity: MainActivity, title: String,
                     onBack: () -> Unit = { activity.closeCustomPage() }): Pair<ScrollView, LinearLayout> {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(activity, 20f), dp(activity, 8f), dp(activity, 20f), dp(activity, 28f))
        }
        box.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(activity, 22f))
            addView(Button(activity).apply {
                text = "←"; textSize = 22f; setTextColor(ACCENT); background = null
                minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                setPadding(0, 0, dp(activity, 16f), 0)
                setOnClickListener { onBack() }
            })
        })
        box.addView(TextView(activity).apply {
            text = title
            textSize = 28f
            setTextColor(TEXT)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(activity, 20f))
        })
        val scroll = ScrollView(activity).apply { setBackgroundColor(BG); addView(box) }
        return scroll to box
    }

    private fun rounded(color: Int, radiusDp: Float, c: Context): GradientDrawable =
        AppUi.rounded(c, color, radiusDp)

    private fun navCard(activity: MainActivity, title: String, desc: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(CARD, 18f, activity)
            setPadding(dp(activity, 20f), dp(activity, 18f), dp(activity, 16f), dp(activity, 18f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(activity, 14f)) }
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(activity).apply {
                    text = title; textSize = 21f; setTextColor(TEXT)
                    setTypeface(null, Typeface.BOLD)
                })
                addView(TextView(activity).apply {
                    text = desc; textSize = 14f; setTextColor(SUB)
                    setPadding(0, dp(activity, 4f), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(activity).apply { text = "›"; textSize = 26f; setTextColor(ACCENT) })
            setOnClickListener { onClick() }
        }

    private fun settingRow(activity: MainActivity, title: String, desc: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(ITEM, 14f, activity)
            setPadding(dp(activity, 16f), dp(activity, 12f), dp(activity, 12f), dp(activity, 12f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(activity, 10f)) }
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(activity).apply {
                    text = title; textSize = 17f; setTextColor(TEXT)
                    setTypeface(null, Typeface.BOLD)
                })
                addView(TextView(activity).apply {
                    text = desc; textSize = 13f; setTextColor(SUB)
                    setPadding(0, dp(activity, 3f), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(activity).apply { text = "›"; textSize = 24f; setTextColor(ACCENT) })
            setOnClickListener { onClick() }
        }

    private fun circle(activity: MainActivity, sizeDp: Float, bg: Int, content: String,
                       color: Int, onClick: () -> Unit): FrameLayout =
        AppUi.circleButton(activity, sizeDp, bg, content, color, onClick)

    /** 底部青色 ✓ 圆钮：完成并回到主界面（与轮盘 - 默认页风格一致） */
    private fun finishBar(activity: MainActivity, vararg before: () -> Unit): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(activity, 24f), 0, 0)
            addView(circle(activity, 72f, TEAL, "✓", AppUi.WHITE) {
                before.forEach { it() }
                OverlayController.dismiss()
                activity.closeCustomPage()
            })
        }

    /** 卡片式信息页，替代系统 AlertDialog */
    private fun infoPage(activity: MainActivity, title: String, message: String,
                         rows: List<Pair<String, () -> Unit>> = emptyList(), backToHome: Boolean = true) {
        val (scroll, box) = page(activity, title) { activity.closeCustomPage() }
        box.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, AppUi.CARD_RADIUS, activity)
            setPadding(dp(activity, 20f), dp(activity, 18f), dp(activity, 20f), dp(activity, 18f))
            addView(TextView(activity).apply {
                text = message; textSize = 15f; setTextColor(TEXT)
                setLineSpacing(2f, 1.2f)
            })
        })
        rows.forEach { (name, action) ->
            box.addView(settingRow(activity, name, "点击立即执行", action))
        }
        box.addView(finishBar(activity))
        activity.showCustomPage(scroll)
    }

    /** 各列容量：第 1 项 = 第 3 列（3 个），后续 = 第 1 列及向外扩展各环（与实际绘制共用同一套几何） */
    private fun ringLimits(activity: MainActivity): List<Int> {
        val (sw, sh) = OverlayController.screenSize(activity)
        return ArcLayout.ringCapacities(
            SettingsStore.get(), sw, sh, activity.resources.displayMetrics.density
        )
    }

    private fun outerLimit(activity: MainActivity): Int = ringLimits(activity).drop(1).sum()

    /**
     * 轮盘 - 默认 页全部内容（直接嵌入主界面「轮盘组」页，不再作为独立二级页）。
     * box 需为纵向 LinearLayout。
     */
    fun appendHomeContent(activity: MainActivity, box: LinearLayout) {
        val s = SettingsStore.get()

        box.addView(navCard(activity, "轮盘组",
            "你可以创建多个轮盘组，其中每个轮盘组的数据都是独立的，你可以通过下面的卡片分别设置其内容，然后通过不同的手势调用不同的轮盘组") {
            infoPage(activity, "轮盘组",
                "当前使用「默认」轮盘组：左右侧系统手势、所有前台应用统一使用同一套图标，只按侧别镜像位置。\n\n以系统第 4 个图标所在射线为同心圆对齐基点：第 3 列 ${s.innerButtons.size} 个 · 第 2 列为系统 7 个图标 · 第 1 列 ${s.outerButtons.size} 个（首环 7 个，铺满扩到 9、11…）。")
        })

        // 顶部主开关与校准：放在「轮盘组」一栏下方
        val toggleCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, 18f, activity)
            setPadding(dp(activity, 20f), dp(activity, 8f), dp(activity, 20f), dp(activity, 8f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(activity, 14f)) }
        }
        var suppressSwitch = false
        val s0 = SettingsStore.get()
        toggleCard.addView(checkBox(activity, "启用手势增强", s0.enabled) {
            s0.enabled = it
            SettingsStore.save()
        })
        lateinit var calibrateSwitch: android.widget.Switch
        calibrateSwitch = checkBox(activity, "重新校准拱形（唤起一次系统手势）",
            ArcCalibrator.isPending) { checked ->
            if (suppressSwitch) return@checkBox
            if (checked) {
                ArcCalibrator.start { result ->
                    suppressSwitch = true
                    calibrateSwitch.isChecked = false
                    suppressSwitch = false
                    Toast.makeText(activity,
                        if (result.ok) "拱形已微调并按新位置重绘" else "校准未完成，已保留当前参数",
                        Toast.LENGTH_LONG).show()
                }
            } else {
                ArcCalibrator.cancel()
                Toast.makeText(activity, "已停止校准并收起提示条", Toast.LENGTH_SHORT).show()
            }
        }
        toggleCard.addView(calibrateSwitch)
        lateinit var stopSwitch: android.widget.Switch
        stopSwitch = checkBox(activity, "停止校准", false) { checked ->
            if (suppressSwitch) return@checkBox
            if (checked) {
                suppressSwitch = true
                stopSwitch.isChecked = false
                suppressSwitch = false
                calibrateSwitch.isChecked = false
                ArcCalibrator.cancel()
                Toast.makeText(activity, "已停止校准并收起提示条", Toast.LENGTH_SHORT).show()
            }
        }
        toggleCard.addView(stopSwitch)
        box.addView(toggleCard)

        box.addView(navCard(activity, "轮盘预览",
            "选择触发器并按实际触发区位置预览当前轮盘组；预览只显示已添加的图标，不显示＋号") {
            infoPage(activity, "轮盘预览", "选择触发器，按实际触发区位置预览当前轮盘组；预览不显示＋号。",
                listOf(
                    "左侧手势触发区" to { GestureCoordinator.previewSide(GestureSide.LEFT) },
                    "右侧手势触发区" to { GestureCoordinator.previewSide(GestureSide.RIGHT) },
                    "收起预览" to { OverlayController.dismiss() }
                ))
        })

        val settingsCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, 18f, activity)
            setPadding(dp(activity, 20f), dp(activity, 18f), dp(activity, 20f), dp(activity, 12f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(activity, 14f)) }
        }
        val arrow = TextView(activity).apply { text = "⌄"; textSize = 24f; setTextColor(ACCENT) }
        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(activity).apply {
                text = "轮盘设置"; textSize = 21f; setTextColor(TEXT)
                setTypeface(null, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(arrow)
        }
        settingsCard.addView(titleRow)
        settingsCard.addView(TextView(activity).apply {
            text = "在这里统一管理当前轮盘组的内容与杂项设置。"
            textSize = 14f; setTextColor(SUB)
            setPadding(0, dp(activity, 4f), 0, dp(activity, 6f))
        })
        val inner = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(settingRow(activity, "编辑轮盘内容",
            "进入轮盘编辑界面，增删图标、调整顺序与清空全部图标") {
            openContent(activity)
        })
        inner.addView(settingRow(activity, "杂项设置",
            "主开关与轮盘组几何、绘制通道、动画、点击空白与取消系统手势方式等") {
            openMiscSettings(activity)
        })
        settingsCard.addView(inner)
        titleRow.setOnClickListener {
            val show = inner.visibility != android.view.View.VISIBLE
            inner.visibility = if (show) android.view.View.VISIBLE else android.view.View.GONE
            arrow.text = if (show) "⌃" else "⌄"
        }
        box.addView(settingsCard)

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(activity, 22f), 0, 0)
        }
        var nextSide = GestureSide.LEFT
        footer.addView(circle(activity, 72f, Color.WHITE, "⇅", ACCENT) {
            GestureCoordinator.previewSide(nextSide)
            nextSide = nextSide.opposite()
        })
        footer.addView(circle(activity, 72f, TEAL, "✓", Color.WHITE) {
            OverlayController.dismiss()
        })
        box.addView(footer)
    }

    /** 编辑轮盘内容：先选一级/二级轮盘，再进入增删排序界面 */
    fun openContent(activity: MainActivity) {
        val (scroll, box) = page(activity, "编辑轮盘内容") { activity.closeCustomPage() }
        val s = SettingsStore.get()
        val limits = ringLimits(activity)
        box.addView(navCard(activity, "第 3 列（内侧环）",
            "系统图标弧内侧一列，固定只放 3 个图标；已添加 ${s.innerButtons.size} 个，点此增删图标、调整顺序") {
            ActionSetupPages.openZoneManager(activity, GestureSide.LEFT, ArcZone.INNER)
        })
        box.addView(navCard(activity, "第 1 列（外侧环）",
            "系统图标弧外侧，首环固定 7 个并与系统 7 个图标径向对齐；超过 7 个自动扩到下一环且容量递增：${limits.drop(1).joinToString(" + ")}；已添加 ${s.outerButtons.size} / ${limits.drop(1).sum()} 个") {
            ActionSetupPages.openZoneManager(activity, GestureSide.LEFT, ArcZone.OUTER)
        })
        box.addView(row(activity,
            primaryButton(activity, "清空全部图标") {
                s.innerButtons.clear()
                s.outerButtons.clear()
                SettingsStore.save()
                Toast.makeText(activity, "已清空全部图标", Toast.LENGTH_SHORT).show()
                openContent(activity)
            }
        ))
        box.addView(finishBar(activity))
        activity.showCustomPage(scroll)
    }

    private fun openMiscSettings(activity: MainActivity) {
        val (scroll, box) = page(activity, "杂项设置") { activity.closeCustomPage() }
        activity.appendMiscSettings(box)
        box.addView(finishBar(activity, { SettingsStore.save() }))
        activity.showCustomPage(scroll)
    }
}
