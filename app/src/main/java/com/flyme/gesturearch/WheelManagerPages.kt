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
        val (scroll, box) = page(activity, title,
            if (backToHome) { { openHome(activity) } } else { { activity.closeCustomPage() } })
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

    /** ＋号入口：直接进入「添加图标」界面（动作设置 → 选择要触发的事件） */
    private fun openAddIcon(activity: MainActivity) {
        val s = SettingsStore.get()
        // 优先填第 1 列（外侧环）：首环固定 7 个（与系统 7 个图标径向对齐），铺满后自动扩到 9 个的下一环；
        // 第 3 列固定 3 个，一般通过「编辑轮盘内容」单独调整。
        val limits = ringLimits(activity)
        val outerCap = limits.drop(1).sum()
        val zone = if (s.outerButtons.size < outerCap) ArcZone.OUTER else ArcZone.INNER
        val list = s.buttonsFor(GestureSide.LEFT, zone)
        val limit = if (zone == ArcZone.INNER) (limits.firstOrNull() ?: 3) else outerCap
        if (list.size >= limit) {
            Toast.makeText(activity, "轮盘已放满，请先删除或调整轮盘样式", Toast.LENGTH_SHORT).show()
            return
        }
        ActionSetupPages.openActionSetup(activity, GestureSide.LEFT, zone, list.size, true)
    }

    fun openHome(activity: MainActivity) {
        val (scroll, box) = page(activity, "轮盘 - 默认")
        val s = SettingsStore.get()

        box.addView(navCard(activity, "轮盘组",
            "你可以创建多个轮盘组，其中每个轮盘组的数据都是独立的，你可以通过下面的卡片分别设置其内容，然后通过不同的手势调用不同的轮盘组") {
            infoPage(activity, "轮盘组",
                "当前使用「默认」轮盘组：左右侧系统手势、所有前台应用统一使用同一套图标，只按侧别镜像位置。\n\n以系统第 4 个图标所在射线为同心圆对齐基点：第 3 列 ${s.innerButtons.size} 个 · 第 2 列为系统 7 个图标 · 第 1 列 ${s.outerButtons.size} 个（首环 7 个，铺满扩到 9、11…）。")
        })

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
            text = "在这里统一管理当前轮盘组的内容与外观。二级轮盘内容从一级编辑界面进入，二级轮盘样式仍可单独调整。"
            textSize = 14f; setTextColor(SUB)
            setPadding(0, dp(activity, 4f), 0, dp(activity, 6f))
        })
        val inner = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(settingRow(activity, "编辑轮盘内容",
            "进入轮盘编辑界面，增删图标、调整顺序，并从一级图标进入对应二级轮盘") {
            openContent(activity)
        })
        inner.addView(settingRow(activity, "一级轮盘样式",
            "调整主轮盘的大小、偏移、圆角、矩形布局等视觉参数") { openPrimaryStyle(activity) })
        inner.addView(settingRow(activity, "二级轮盘样式",
            "调整第 1 列（外侧环）的环数与数量分布") { openSecondaryStyle(activity) })
        inner.addView(settingRow(activity, "杂项设置",
            "调整轮盘提示、震动等辅助表现与收起手势的方式") {
            infoPage(activity, "杂项设置",
                "「取消系统手势方式」「点击空白延迟」「淡入动画」「绘制通道」等在「轮盘组」配置页中调整。")
        })
        settingsCard.addView(inner)
        titleRow.setOnClickListener {
            val show = inner.visibility != android.view.View.VISIBLE
            inner.visibility = if (show) android.view.View.VISIBLE else android.view.View.GONE
            arrow.text = if (show) "⌃" else "⌄"
        }
        box.addView(settingsCard)

        // 当前轮盘内容示意：已添加图标 + 大号＋号入口
        val contentCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(ITEM, 16f, activity)
            setPadding(dp(activity, 14f), dp(activity, 14f), dp(activity, 14f), dp(activity, 16f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        contentCard.addView(TextView(activity).apply {
            text = "当前轮盘内容（${s.innerButtons.size + s.outerButtons.size} 个）"
            textSize = 15f; setTextColor(TEXT)
        })
        contentCard.addView(TextView(activity).apply {
            text = "点＋号直接进入「添加图标」界面：选择要触发的事件 → 选择应用 → 保存"
            textSize = 12f; setTextColor(SUB)
            setPadding(0, dp(activity, 4f), 0, dp(activity, 10f))
        })
        val icons = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
        }
        (s.innerButtons + s.outerButtons).take(6).forEach { action ->
            val chip = FrameLayout(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(252, 246, 243))
                }
                layoutParams = LinearLayout.LayoutParams(dp(activity, 48f), dp(activity, 48f)).apply {
                    setMargins(0, 0, dp(activity, 10f), 0)
                }
            }
            val appIcon = if (action.iconPackage.isNotBlank()) runCatching {
                activity.packageManager.getApplicationIcon(action.iconPackage)
            }.getOrNull() else null
            chip.addView(if (appIcon != null) ImageView(activity).apply {
                setImageDrawable(appIcon)
                setPadding(dp(activity, 8f), dp(activity, 8f), dp(activity, 8f), dp(activity, 8f))
            } else TextView(activity).apply {
                text = action.icon.ifBlank { "✦" }; textSize = 20f; gravity = Gravity.CENTER
                setTextColor(ACCENT)
            }, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER
            ))
            icons.addView(chip)
        }
        icons.addView(circle(activity, 56f, Color.WHITE, "＋", ACCENT) { openAddIcon(activity) })
        contentCard.addView(icons)
        box.addView(contentCard)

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
            activity.closeCustomPage()
        })
        box.addView(footer)
        activity.showCustomPage(scroll)
    }

    /** 编辑轮盘内容：先选一级/二级轮盘，再进入增删排序界面 */
    fun openContent(activity: MainActivity) {
        val (scroll, box) = page(activity, "编辑轮盘内容") { openHome(activity) }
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
        box.addView(finishBar(activity))
        activity.showCustomPage(scroll)
    }

    private fun openPrimaryStyle(activity: MainActivity) {
        val s = SettingsStore.get()
        val (scroll, box) = page(activity, "一级轮盘样式") { openHome(activity) }
        val styleCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, AppUi.CARD_RADIUS, activity)
            setPadding(dp(activity, 20f), dp(activity, 18f), dp(activity, 20f), dp(activity, 18f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(activity, 14f)) }
            addView(TextView(activity).apply {
                text = "第 1 / 3 列相对第 2 列（系统图标弧）的间距（1.0 = 系统相邻图标间距）"
                textSize = 17f; setTextColor(TEXT)
                setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(activity).apply {
                text = "第 2 列为系统手势绘制的 7 个图标；以第 4 个图标所在射线为基点，辅助图标在第 1 列（外侧）与第 3 列（内侧）同心对齐"
                textSize = 13f; setTextColor(SUB)
                setPadding(0, dp(activity, 6f), 0, dp(activity, 10f))
            })
            addView(seekRow(activity, "间距", (s.dualArcGapRings * 10).roundToInt(), 4, 30, " ×0.1") {
                s.dualArcGapRings = it / 10f
                SettingsStore.save()
            })
        }
        box.addView(styleCard)
        box.addView(finishBar(activity, { SettingsStore.save() }))
        activity.showCustomPage(scroll)
    }

    private fun openSecondaryStyle(activity: MainActivity) {
        val s = SettingsStore.get()
        val (scroll, box) = page(activity, "二级轮盘样式") { openHome(activity) }
        fun option(title: String, desc: String, onClick: () -> Unit) =
            box.addView(settingRow(activity, title, desc) {
                onClick()
                SettingsStore.save()
                Toast.makeText(activity, "已应用：$title", Toast.LENGTH_SHORT).show()
                openSecondaryStyle(activity)
            })
        option("第 1 列最多环数：${s.outerMaxRings} 环（点此 +1，最多 6）",
            "首环固定 7 个，与系统 7 个图标一一径向对齐；超过 7 个扩到 9 个的下一环、再扩 11 个；实际环数由屏幕安全区自动收敛") {
            s.outerMaxRings = (s.outerMaxRings % 6) + 1
        }
        box.addView(finishBar(activity))
        activity.showCustomPage(scroll)
    }
}
