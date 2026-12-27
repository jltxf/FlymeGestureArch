package com.flyme.gesturearch

import android.app.AlertDialog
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
    private val BG = Color.rgb(250, 240, 238)
    private val CARD = Color.rgb(246, 228, 224)
    private val ITEM = Color.rgb(238, 220, 216)
    private val ACCENT = Color.rgb(150, 70, 62)
    private val TEXT = Color.rgb(60, 42, 40)
    private val SUB = Color.rgb(120, 96, 92)
    private val TEAL = Color.rgb(60, 190, 180)

    private fun dp(c: Context, v: Float): Int = (c.resources.displayMetrics.density * v).roundToInt()

    private fun page(activity: MainActivity, title: String): Pair<ScrollView, LinearLayout> {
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
                setOnClickListener { activity.closeCustomPage() }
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
        GradientDrawable().apply { cornerRadius = dp(c, radiusDp).toFloat(); setColor(color) }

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
        FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bg)
            }
            layoutParams = LinearLayout.LayoutParams(dp(activity, sizeDp), dp(activity, sizeDp)).apply {
                setMargins(dp(activity, 8f), 0, dp(activity, 8f), 0)
            }
            addView(TextView(activity).apply {
                text = content; textSize = sizeDp * 0.34f; setTextColor(color)
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER
            ))
            setOnClickListener { onClick() }
        }

    private fun outerLimit(activity: MainActivity): Int =
        ArcLayout.outerRingCapacities(
            SettingsStore.get(), OverlayController.screenSize(activity).first,
            activity.resources.displayMetrics.density
        ).sum()

    /** ＋号入口：直接进入「添加图标」界面（动作设置 → 选择要触发的事件） */
    private fun openAddIcon(activity: MainActivity) {
        val s = SettingsStore.get()
        val zone = if (s.outerButtons.size < outerLimit(activity)) ArcZone.OUTER else ArcZone.INNER
        val list = s.buttonsFor(GestureSide.LEFT, zone)
        val limit = if (zone == ArcZone.INNER) s.innerMaxCount else outerLimit(activity)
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
            AlertDialog.Builder(activity).setTitle("轮盘组")
                .setMessage("当前使用「默认」轮盘组：左右侧系统手势、所有前台应用统一使用同一套图标，只按侧别镜像位置。\n\n内弧 ${s.innerButtons.size} 个 · 外弧 ${s.outerButtons.size} 个。")
                .setPositiveButton("知道了", null).show()
        })

        box.addView(navCard(activity, "轮盘预览",
            "选择触发器并按实际触发区位置预览当前轮盘组；预览只显示已添加的图标，不显示＋号") {
            AlertDialog.Builder(activity).setTitle("轮盘预览 · 选择触发器")
                .setItems(arrayOf("左侧手势触发区", "右侧手势触发区", "收起预览")) { _, which ->
                    when (which) {
                        0 -> GestureCoordinator.previewSide(GestureSide.LEFT)
                        1 -> GestureCoordinator.previewSide(GestureSide.RIGHT)
                        else -> OverlayController.dismiss()
                    }
                }.setNegativeButton("取消", null).show()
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
            "调整二级轮盘（外侧弧）的环数、间距与张角") { openSecondaryStyle(activity) })
        inner.addView(settingRow(activity, "杂项设置",
            "调整轮盘提示、震动等辅助表现与收起手势的方式") {
            AlertDialog.Builder(activity).setTitle("杂项设置")
                .setMessage("「取消系统手势方式」「点击空白延迟」「淡入动画」等在「轮盘组」配置页中调整。")
                .setNegativeButton("取消", null)
                .setPositiveButton("前往轮盘组设置") { _, _ -> activity.closeCustomPage() }.show()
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
        val (scroll, box) = page(activity, "编辑轮盘内容")
        val s = SettingsStore.get()
        box.addView(navCard(activity, "内侧弧（一级轮盘）",
            "最多 ${s.innerMaxCount} 个图标；当前 ${s.innerButtons.size} 个，点此增删图标、调整顺序") {
            ActionSetupPages.openZoneManager(activity, GestureSide.LEFT, ArcZone.INNER)
        })
        box.addView(navCard(activity, "外侧弧（二级轮盘）",
            "按 GestureEVO 环容量动态扩展；当前 ${s.outerButtons.size} / ${outerLimit(activity)} 个") {
            ActionSetupPages.openZoneManager(activity, GestureSide.LEFT, ArcZone.OUTER)
        })
        activity.showCustomPage(scroll)
    }

    private fun openPrimaryStyle(activity: MainActivity) {
        val s = SettingsStore.get()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20f), dp(activity, 12f), dp(activity, 20f), dp(activity, 8f))
        }
        box.addView(TextView(activity).apply {
            text = "内/外弧相对系统图标间距（单位：按钮格）"
            textSize = 14f; setTextColor(TEXT)
        })
        box.addView(seekRow(activity, "间距", (s.dualArcGapRings * 10).roundToInt(), 4, 30, " ×0.1") {
            s.dualArcGapRings = it / 10f
            SettingsStore.save()
        })
        AlertDialog.Builder(activity).setTitle("一级轮盘样式").setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("完成") { _, _ -> SettingsStore.save() }.show()
    }

    private fun openSecondaryStyle(activity: MainActivity) {
        val s = SettingsStore.get()
        AlertDialog.Builder(activity).setTitle("二级轮盘样式")
            .setItems(arrayOf(
                "外弧张角：跟随系统图标弧",
                "外弧张角：象限弧 90°",
                "外弧张角：宽弧 140°",
                "外弧环数：${s.outerMaxRings} 环（点此 +1，最多 6）"
            )) { _, which ->
                when (which) {
                    0 -> s.outerSweepAngle = 0f
                    1 -> s.outerSweepAngle = 90f
                    2 -> s.outerSweepAngle = 140f
                    3 -> s.outerMaxRings = (s.outerMaxRings % 6) + 1
                }
                SettingsStore.save()
            }.setNegativeButton("取消", null).show()
    }
}
