package com.flyme.gesturearch

import android.app.AlertDialog
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/**
 * 参考 GestureEVO 的动作配置流程：
 * 图三「动作设置」：更换动作图标 / 短按 → 选择要触发的事件 / 高级配置
 * 图四「选择动作」：搜索动作或分类 + 分类动作目录
 */
object ActionSetupPages {
    private val BG = Color.rgb(250, 240, 238)
    private val CARD = Color.rgb(246, 228, 224)
    private val ACCENT = Color.rgb(150, 70, 62)
    private val TEXT = Color.rgb(60, 42, 40)
    private val SUB = Color.rgb(130, 105, 100)

    private val EMOJIS = listOf(
        "💬", "🐧", "💳", "📷", "🔍", "⬅", "🏠", "▦", "⚙", "📋", "📌",
        "🎵", "🛒", "📰", "🎮", "🔋", "🧮", "📞", "✉", "🌐", "🗒", "✦",
        "🔒", "🧭", "☀", "🌙", "⏰", "🎯", "🚀", "📺", "🧰", "❤"
    )

    private fun dp(ctx: android.content.Context, v: Float): Int =
        (ctx.resources.displayMetrics.density * v).roundToInt()

    private fun page(activity: MainActivity, title: String): Pair<ScrollView, LinearLayout> {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(activity, 16f), dp(activity, 12f), dp(activity, 16f), dp(activity, 24f))
        }
        box.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(activity, 14f))
            addView(Button(activity).apply {
                text = "←"; textSize = 18f; setTextColor(ACCENT)
                background = null
                setPadding(dp(activity, 4f), 0, dp(activity, 12f), 0)
                setOnClickListener { activity.closeCustomPage() }
            })
            addView(TextView(activity).apply {
                text = title
                textSize = 22f
                setTextColor(TEXT)
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
        })
        val scroll = ScrollView(activity).apply { setBackgroundColor(BG); addView(box) }
        return scroll to box
    }

    private fun tile(activity: MainActivity, title: String): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 16f), dp(activity, 14f), dp(activity, 16f), dp(activity, 16f))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 16f).toFloat()
                setColor(CARD)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(activity, 12f)) }
            addView(TextView(activity).apply {
                text = title; textSize = 15f; setTextColor(TEXT)
                setPadding(0, 0, 0, dp(activity, 8f))
            })
        }

    private fun softButton(activity: MainActivity, text: String, onClick: () -> Unit): Button =
        Button(activity).apply {
            this.text = text
            textSize = 14f
            setTextColor(ACCENT)
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 22f).toFloat()
                setColor(Color.rgb(252, 222, 218))
            }
            setOnClickListener { onClick() }
        }

    private fun hint(activity: MainActivity, text: String): TextView =
        TextView(activity).apply {
            this.text = text; textSize = 12f; setTextColor(SUB)
            setPadding(0, dp(activity, 4f), 0, 0)
        }

    /** 区域管理页：列出当前区域的图标，支持编辑/删除/排序/新增 */
    fun openZoneManager(activity: MainActivity, side: GestureSide, zone: ArcZone) {
        val (scroll, box) = page(activity, "编辑轮盘组 · ${zone.display}")
        val settings = SettingsStore.get()
        val list = settings.buttonsFor(side, zone)
        val caps = ArcLayout.outerRingCapacities(
            settings, OverlayController.screenSize(activity).first, activity.resources.displayMetrics.density
        )
        val limit = if (zone == ArcZone.INNER) settings.innerMaxCount else caps.sum()
        box.addView(hint(activity,
            "当前 ${list.size} / $limit 个图标；${if (zone == ArcZone.INNER) "区域3 最多 $limit 个" else "区域1 按 GestureEVO 环容量动态扩展：${caps.joinToString("+")}（${caps.size} 环）"}"
        ))
        val card = tile(activity, "已添加的动作（${list.size}）")
        list.forEachIndexed { idx, action ->
            // 不使用 layout_weight：Flyme 主题下 Button 默认最小宽度较大，会把文字列压成 0 宽，
            // 导致文字逐字换行撑高整行、末尾按钮被挤出屏幕（旧版「界面是空的」根因）
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(activity, 12f), dp(activity, 10f), dp(activity, 12f), dp(activity, 8f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 12f).toFloat()
                    setColor(Color.rgb(252, 244, 241))
                    setStroke(1, Color.rgb(230, 202, 196))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, dp(activity, 10f)) }
            }
            item.addView(TextView(activity).apply {
                text = "${idx + 1}. ${action.icon}  ${action.label}"
                textSize = 16f
                setTextColor(if (action.enabled) TEXT else SUB)
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            item.addView(TextView(activity).apply {
                val param = if (action.value.isBlank()) "" else " · ${action.value}"
                val state = if (action.enabled) "" else " · 已禁用"
                text = "${action.type.display}$param$state"
                textSize = 12f
                setTextColor(SUB)
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            val buttons = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(activity, 8f), 0, 0)
            }
            fun small(text: String, color: Int, onClick: () -> Unit) {
                buttons.addView(Button(activity).apply {
                    this.text = text
                    textSize = 12f
                    setTextColor(color)
                    minWidth = 0; minimumWidth = 0
                    minHeight = 0; minimumHeight = 0
                    setPadding(0, 0, 0, 0)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 10f).toFloat()
                        setColor(Color.WHITE)
                        setStroke(1, Color.rgb(226, 198, 192))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(activity, 56f), dp(activity, 32f)).apply {
                        setMargins(0, 0, dp(activity, 8f), 0)
                    }
                    setOnClickListener { onClick() }
                })
            }
            small("编辑", ACCENT) { openActionSetup(activity, side, zone, idx, false) }
            small("↑", ACCENT) {
                if (idx > 0) {
                    java.util.Collections.swap(list, idx, idx - 1)
                    SettingsStore.save(); openZoneManager(activity, side, zone)
                }
            }
            small("↓", ACCENT) {
                if (idx < list.size - 1) {
                    java.util.Collections.swap(list, idx, idx + 1)
                    SettingsStore.save(); openZoneManager(activity, side, zone)
                }
            }
            small("删除", Color.rgb(190, 60, 50)) {
                list.removeAt(idx)
                SettingsStore.save(); openZoneManager(activity, side, zone)
            }
            item.addView(buttons)
            card.addView(item)
        }
        if (list.isEmpty()) card.addView(hint(activity, "暂无图标，点下方＋号添加"))
        box.addView(card)
        box.addView(softButton(activity, "＋ 添加图标（${list.size} / $limit）") {
            if (list.size < limit) openActionSetup(activity, side, zone, list.size, true)
            else Toast.makeText(activity, "该轮盘组已达上限 $limit 个图标", Toast.LENGTH_SHORT).show()
        })
        activity.showCustomPage(scroll)
    }

    /** 图三：动作设置 */
    fun openActionSetup(
        activity: MainActivity,
        side: GestureSide,
        zone: ArcZone,
        index: Int,
        create: Boolean,
        existing: QuickAction? = null
    ) {
        val settings = SettingsStore.get()
        val list = settings.buttonsFor(side, zone)
        val draft = existing ?: (list.getOrNull(index)?.copyAction() ?: QuickAction())

        val (scroll, box) = page(activity, "动作设置")
        box.addView(hint(activity, "轮盘组（左右同套） · ${zone.display} · ${if (create) "新增图标" else "编辑第 ${index + 1} 个图标"}"))

        // 更换动作图标
        val iconCard = tile(activity, "更换动作图标")
        val iconPreview = TextView(activity).apply {
            text = draft.icon.ifBlank { "✦" }; textSize = 34f; setTextColor(ACCENT)
            setPadding(dp(activity, 12f), dp(activity, 6f), dp(activity, 12f), dp(activity, 6f))
        }
        iconCard.addView(iconPreview)
        iconCard.addView(softButton(activity, "更换动作图标") { pickIcon(activity, draft) { iconPreview.text = draft.icon } })
        box.addView(iconCard)

        // 短按
        val shortCard = tile(activity, "短按")
        val input = EditText(activity).apply {
            hint = paramHint(draft.type)
            setText(draft.value)
            textSize = 14f; setTextColor(TEXT)
        }
        val eventButton = softButton(activity,
            if (draft.type == ActionType.NONE) "选择要触发的事件" else "已选：${draft.type.display}（点击更换）"
        ) {
            draft.value = input.text.toString().trim()
            openActionCatalog(activity, draft) {
                openActionSetup(activity, side, zone, index, create, draft)
            }
        }
        shortCard.addView(eventButton)
        shortCard.addView(hint(activity,
            if (draft.type == ActionType.NONE) "尚未选择动作" else "参数：${draft.value.ifBlank { "无需参数" }}"
        ))
        if (needsParam(draft.type)) shortCard.addView(input)
        if (draft.type in setOf(ActionType.OPEN_APP, ActionType.OPEN_APP_SMALL_WINDOW,
                ActionType.FREEZE_APP, ActionType.FREEFORM_FOREGROUND, ActionType.SIDE_APP_INDEX)) {
            shortCard.addView(softButton(activity, "从已安装应用中选择") {
                pickApp(activity) { pkg, label ->
                    input.setText(pkg)
                    draft.value = pkg
                    if (draft.iconPackage.isBlank()) {
                        draft.iconPackage = pkg
                        draft.label = label
                        draft.icon = "📱"
                    }
                }
            })
        }
        box.addView(shortCard)

        // 高级配置
        val advCard = tile(activity, "高级配置")
        val nameInput = EditText(activity).apply {
            hint = "按钮名称（可选）"; setText(draft.label); textSize = 14f; setTextColor(TEXT)
        }
        advCard.addView(nameInput)
        advCard.addView(hint(activity, "长按触发事件"))
        val longButton = softButton(activity,
            if (draft.longPressType == ActionType.NONE) "未设置长按动作" else "长按：${draft.longPressType.display}（点击更换）"
        ) {
            val longDraft = QuickAction().apply { type = draft.longPressType }
            openActionCatalog(activity, longDraft) {
                draft.longPressType = longDraft.type
                draft.longPressValue = longDraft.value
                openActionSetup(activity, side, zone, index, create, draft)
            }
        }
        advCard.addView(longButton)
        val longInput = EditText(activity).apply {
            hint = "长按参数（可选）"; setText(draft.longPressValue); textSize = 14f; setTextColor(TEXT)
        }
        if (needsParam(draft.longPressType)) advCard.addView(longInput)
        val smallSwitch = Switch(activity).apply {
            text = "打开应用时使用 Flyme 小窗"
            isChecked = draft.smallWindow || draft.type == ActionType.OPEN_APP_SMALL_WINDOW
            setTextColor(TEXT); textSize = 13f
        }
        advCard.addView(smallSwitch)
        box.addView(advCard)

        box.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(softButton(activity, "保存") {
                draft.label = nameInput.text.toString().trim().ifBlank {
                    draft.value.ifBlank { draft.type.display }
                }
                draft.value = input.text.toString().trim()
                draft.longPressValue = longInput.text.toString().trim()
                draft.smallWindow = smallSwitch.isChecked
                if (draft.type == ActionType.NONE) {
                    Toast.makeText(activity, "请先选择要触发的事件", Toast.LENGTH_SHORT).show()
                } else {
                    if (create && index >= list.size) list.add(draft)
                    else if (index < list.size) list[index] = draft
                    else list.add(draft)
                    SettingsStore.save()
                    activity.closeCustomPage()
                }
            })
            if (!create && index < list.size) {
                addView(Button(activity).apply {
                    text = "删除"; textSize = 14f; setTextColor(Color.rgb(190, 60, 50)); background = null
                    setOnClickListener {
                        list.removeAt(index)
                        SettingsStore.save(); activity.closeCustomPage()
                    }
                })
            }
        })
        activity.showCustomPage(scroll)
    }

    /** 图四：选择动作（搜索 + GestureEVO 分类目录） */
    fun openActionCatalog(
        activity: MainActivity,
        draft: QuickAction,
        onPicked: () -> Unit
    ) {
        val (scroll, box) = page(activity, "选择动作")
        val search = EditText(activity).apply {
            hint = "搜索动作或分类"; textSize = 15f; setTextColor(TEXT)
            setPadding(dp(activity, 12f), dp(activity, 10f), dp(activity, 12f), dp(activity, 10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 10f).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(activity, 1f), Color.rgb(200, 175, 170))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(activity, 12f)) }
        }
        box.addView(search)

        val groups = linkedMapOf<String, MutableList<ActionType>>()
        ActionType.values().forEach { t ->
            groups.getOrPut(t.category) { mutableListOf() }.add(t)
        }
        val listContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        box.addView(listContainer)

        fun render(query: String) {
            listContainer.removeAllViews()
            val q = query.trim().lowercase()
            for (category in ActionType.categories()) {
                val items = (groups[category] ?: emptyList()).filter {
                    q.isBlank() || category.lowercase().contains(q) ||
                        it.display.lowercase().contains(q) || it.name.lowercase().contains(q)
                }
                if (items.isEmpty()) continue
                listContainer.addView(TextView(activity).apply {
                    text = category; textSize = 17f; setTextColor(ACCENT)
                    setPadding(0, dp(activity, 14f), 0, dp(activity, 6f))
                })
                items.forEach { type ->
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        minimumHeight = dp(activity, 58f)
                        setPadding(dp(activity, 14f), dp(activity, 10f), dp(activity, 14f), dp(activity, 10f))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(activity, 12f).toFloat()
                            setColor(CARD)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { setMargins(0, 0, 0, dp(activity, 8f)) }
                        setOnClickListener {
                            draft.type = type
                            draft.value = defaultParam(type)
                            onPicked()
                        }
                    }
                    val txt = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                    txt.addView(TextView(activity).apply {
                        text = type.display; textSize = 16f; setTextColor(TEXT)
                    })
                    txt.addView(TextView(activity).apply {
                        text = if (needsParam(type)) "选择后设置应用或参数" else "选择此动作"
                        textSize = 12f; setTextColor(SUB)
                    })
                    row.addView(txt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    listContainer.addView(row)
                }
            }
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                render(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        render("")
        activity.showCustomPage(scroll)
    }

    private fun needsParam(type: ActionType): Boolean = when (type) {
        ActionType.OPEN_APP, ActionType.OPEN_APP_SMALL_WINDOW, ActionType.ACTIVITY,
        ActionType.OTHER_SHORTCUT, ActionType.FREEZE_APP, ActionType.FREEFORM_FOREGROUND,
        ActionType.SIDE_APP_INDEX, ActionType.SEARCH, ActionType.SCREEN_SEARCH,
        ActionType.SHELL, ActionType.OTHER_LINK, ActionType.CLIPBOARD, ActionType.PIN,
        ActionType.KEY_EVENT, ActionType.TEMP_DND -> true
        else -> false
    }

    private fun paramHint(type: ActionType): String = when (type) {
        ActionType.OPEN_APP, ActionType.OPEN_APP_SMALL_WINDOW, ActionType.FREEZE_APP,
        ActionType.FREEFORM_FOREGROUND, ActionType.SIDE_APP_INDEX -> "应用包名，如 com.tencent.mm"
        ActionType.ACTIVITY, ActionType.OTHER_SHORTCUT -> "组件名或 am start 命令"
        ActionType.SHELL -> "Shell 命令"
        ActionType.OTHER_LINK -> "链接或 Intent URI"
        ActionType.SEARCH, ActionType.SCREEN_SEARCH -> "搜索关键词"
        ActionType.CLIPBOARD -> "文本；填「读取剪贴板并显示」可读取"
        ActionType.PIN -> "便签内容"
        ActionType.KEY_EVENT -> "按键码：4 返回 / 3 主页 / 187 最近任务"
        ActionType.TEMP_DND -> "分钟数，如 10"
        else -> "无需参数"
    }

    private fun defaultParam(type: ActionType): String = when (type) {
        ActionType.KEY_EVENT -> "4"
        ActionType.TEMP_DND -> "10"
        ActionType.CLIPBOARD -> "读取剪贴板并显示"
        ActionType.PIN -> "快捷备忘录"
        else -> ""
    }

    private fun pickIcon(activity: MainActivity, draft: QuickAction, onPicked: () -> Unit) {
        val items = arrayOf("使用应用图标") + EMOJIS.toTypedArray()
        AlertDialog.Builder(activity).setTitle("更换动作图标").setItems(items) { _, which ->
            if (which == 0) {
                pickApp(activity) { pkg, label ->
                    draft.iconPackage = pkg
                    draft.icon = "📱"
                    draft.label = label
                    onPicked()
                }
            } else {
                draft.iconPackage = ""
                draft.icon = EMOJIS[which - 1]
                onPicked()
            }
        }.setNegativeButton("取消", null).show()
    }

    private fun pickApp(activity: MainActivity, onPicked: (String, String) -> Unit) {
        val pm = activity.packageManager
        val apps = pm.getInstalledApplications(0).filter {
            (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 || it.packageName.startsWith("com.flyme")
        }.sortedBy { it.loadLabel(pm).toString() }
        val names = apps.map { "${it.loadLabel(pm)}  (${it.packageName})" }.toTypedArray()
        AlertDialog.Builder(activity).setTitle("选择应用（共 ${apps.size} 个）")
            .setItems(names) { _, which ->
                val app = apps[which]
                onPicked(app.packageName, app.loadLabel(pm).toString())
            }.setNegativeButton("取消", null).show()
    }
}
