package com.flyme.gesturearch

import android.app.AlertDialog
import android.content.pm.ApplicationInfo
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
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
    private val BG = AppUi.BG
    private val CARD = AppUi.CARD
    private val ACCENT = AppUi.ACCENT
    private val TEXT = AppUi.TEXT
    private val SUB = AppUi.SUB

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
            setPadding(dp(activity, 20f), dp(activity, 8f), dp(activity, 20f), dp(activity, 28f))
        }
        box.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(activity, 22f))
            addView(Button(activity).apply {
                text = "←"; textSize = 22f; setTextColor(ACCENT)
                background = null
                minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                setPadding(0, 0, dp(activity, 16f), 0)
                setOnClickListener { activity.closeCustomPage() }
            })
        })
        box.addView(AppUi.pageTitle(activity, title))
        val scroll = ScrollView(activity).apply { setBackgroundColor(BG); addView(box) }
        return scroll to box
    }

    private fun tile(activity: MainActivity, title: String): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20f), dp(activity, 18f), dp(activity, 20f), dp(activity, 18f))
            background = AppUi.rounded(activity, CARD, AppUi.CARD_RADIUS)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(activity, 14f)) }
            addView(TextView(activity).apply {
                text = title; textSize = 18f; setTextColor(TEXT)
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(0, 0, 0, dp(activity, 10f))
            })
        }

    private fun softButton(activity: MainActivity, text: String, onClick: () -> Unit): Button =
        Button(activity).apply {
            this.text = text
            textSize = 14f
            isAllCaps = false
            setTextColor(ACCENT)
            background = AppUi.rounded(activity, AppUi.FILL, AppUi.PILL_RADIUS)
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 46f)
            ).apply { setMargins(0, dp(activity, 6f), 0, dp(activity, 6f)) }
            setOnClickListener { onClick() }
        }

    private fun hint(activity: MainActivity, text: String): TextView =
        TextView(activity).apply {
            this.text = text; textSize = 12f; setTextColor(SUB)
            setPadding(0, dp(activity, 4f), 0, 0)
        }

    /** 区域管理页：列出当前区域的图标，支持编辑/删除/排序/新增 */
    fun openZoneManager(activity: MainActivity, side: GestureSide, zone: ArcZone) {
        val (scroll, box) = page(activity, "编辑轮盘内容 · ${zone.display}")
        (box.getChildAt(0) as? LinearLayout)?.getChildAt(0)?.setOnClickListener {
            WheelManagerPages.openContent(activity)
        }
        val settings = SettingsStore.get()
        val list = settings.buttonsFor(side, zone)
        val (sw, sh) = OverlayController.screenSize(activity)
        val rings = ArcLayout.ringCapacities(
            settings, sw, sh, activity.resources.displayMetrics.density
        )
        val outerCaps = rings.drop(1)
        val limit = if (zone == ArcZone.INNER) (rings.firstOrNull() ?: 3) else outerCaps.sum()
        box.addView(hint(activity,
            "当前 ${list.size} / $limit 个图标；${if (zone == ArcZone.INNER) "第 3 列固定只放 3 个图标，与系统第 2/4/6 个图标径向对齐" else "第 1 列首环固定 7 个（对齐系统 7 个图标），超过 7 个自动扩到容量更大的下一环：${outerCaps.joinToString(" + ")}"}"
        ))
        val card = tile(activity, "已添加的动作（${list.size}）")
        list.forEachIndexed { idx, action ->
            // 不使用 layout_weight：Flyme 主题下 Button 默认最小宽度较大，会把文字列压成 0 宽，
            // 导致文字逐字换行撑高整行、末尾按钮被挤出屏幕（旧版「界面是空的」根因）
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(activity, 16f), dp(activity, 12f), dp(activity, 16f), dp(activity, 10f))
                background = AppUi.rounded(activity, AppUi.ITEM, AppUi.ITEM_RADIUS)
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
                    background = AppUi.rounded(activity, AppUi.FILL, AppUi.PILL_RADIUS)
                    layoutParams = LinearLayout.LayoutParams(dp(activity, 56f), dp(activity, 34f)).apply {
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
            small("删除", AppUi.DANGER) {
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
        (box.getChildAt(0) as? LinearLayout)?.getChildAt(0)?.setOnClickListener {
            openZoneManager(activity, side, zone)
        }
        box.addView(hint(activity, "轮盘组（左右同套） · ${zone.display} · ${if (create) "新增图标" else "编辑第 ${index + 1} 个图标"}"))
        fun rebuild() { openActionSetup(activity, side, zone, index, create, draft) }

        // 更换动作图标：选中应用后这里直接显示真实 APP 图标（对齐 GestureEVO 的 RoundImageTextView）
        val iconCard = tile(activity, "更换动作图标")
        val iconSize = dp(activity, 76f)
        val iconPreview = android.widget.FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AppUi.FIELD)
                setStroke(dp(activity, 1f), AppUi.BORDER)
            }
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
            }
            val appIcon = if (draft.iconPackage.isNotBlank()) runCatching {
                activity.packageManager.getApplicationIcon(draft.iconPackage)
            }.getOrNull() else null
            addView(if (appIcon != null) ImageView(activity).apply {
                setImageDrawable(appIcon)
                setPadding(dp(activity, 12f), dp(activity, 12f), dp(activity, 12f), dp(activity, 12f))
            } else TextView(activity).apply {
                text = draft.icon.ifBlank { "✦" }; textSize = 34f; setTextColor(ACCENT)
                gravity = android.view.Gravity.CENTER
            }, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.Gravity.CENTER
            ))
        }
        iconCard.addView(iconPreview)
        iconCard.addView(softButton(activity, "更换动作图标") { pickIcon(activity, draft) { rebuild() } })
        iconPreview.setOnClickListener { pickIcon(activity, draft) { rebuild() } }
        box.addView(iconCard)

        // 短按
        val shortCard = tile(activity, "短按")
        val input = EditText(activity).apply {
            hint = paramHint(draft.type)
            setText(draft.value)
            textSize = 14f; setTextColor(TEXT)
            setHintTextColor(SUB)
            background = AppUi.rounded(activity, AppUi.FIELD, 12f, 1f, AppUi.STROKE)
            setPadding(dp(activity, 14f), dp(activity, 12f), dp(activity, 14f), dp(activity, 12f))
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
                openAppPicker(activity, { pkg, label ->
                    applyAppIcon(draft, pkg, label)
                    rebuild()
                }, { rebuild() })
            })
        }
        box.addView(shortCard)

        // 高级配置
        val advCard = tile(activity, "高级配置")
        val nameInput = EditText(activity).apply {
            hint = "按钮名称（可选）"; setText(draft.label); textSize = 14f; setTextColor(TEXT)
            setHintTextColor(SUB)
            background = AppUi.rounded(activity, AppUi.FIELD, 12f, 1f, AppUi.STROKE)
            setPadding(dp(activity, 14f), dp(activity, 12f), dp(activity, 14f), dp(activity, 12f))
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
            setHintTextColor(SUB)
            background = AppUi.rounded(activity, AppUi.FIELD, 12f, 1f, AppUi.STROKE)
            setPadding(dp(activity, 14f), dp(activity, 12f), dp(activity, 14f), dp(activity, 12f))
        }
        if (needsParam(draft.longPressType)) advCard.addView(longInput)
        val smallSwitch = Switch(activity).apply {
            text = "打开应用时使用 Flyme 小窗"
            isChecked = draft.smallWindow || draft.type == ActionType.OPEN_APP_SMALL_WINDOW
            setTextColor(TEXT); textSize = 13f
        }
        advCard.addView(smallSwitch)
        box.addView(advCard)

        run {
            box.addView(softButton(activity, "✓ 保存") {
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
                    // 对齐 GestureEVO：保存后回到「编辑轮盘内容」列表，而不是直接退出到 Tab
                    openZoneManager(activity, side, zone)
                }
            })
            if (!create && index < list.size) {
                box.addView(Button(activity).apply {
                    text = "删除"; textSize = 14f; setTextColor(AppUi.DANGER)
                    isAllCaps = false
                    background = AppUi.rounded(activity, AppUi.FILL, AppUi.PILL_RADIUS)
                    minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 46f)
                    ).apply { setMargins(0, dp(activity, 6f), 0, dp(activity, 6f)) }
                    setOnClickListener {
                        list.removeAt(index)
                        SettingsStore.save(); openZoneManager(activity, side, zone)
                    }
                })
            }
        }
        activity.showCustomPage(scroll)
    }

    /** 图四：选择动作（搜索 + GestureEVO 分类目录） */
    fun openActionCatalog(
        activity: MainActivity,
        draft: QuickAction,
        onPicked: () -> Unit
    ) {
        val (scroll, box) = page(activity, "选择动作")
        (box.getChildAt(0) as? LinearLayout)?.getChildAt(0)?.setOnClickListener { onPicked() }
        val search = EditText(activity).apply {
            hint = "🔍  搜索动作或分类"; textSize = 15f; setTextColor(TEXT)
            setHintTextColor(SUB)
            setPadding(dp(activity, 16f), dp(activity, 12f), dp(activity, 16f), dp(activity, 12f))
            background = AppUi.rounded(activity, AppUi.FIELD, 12f, 1f, AppUi.STROKE)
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
                        background = AppUi.rounded(activity, CARD, AppUi.ITEM_RADIUS)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { setMargins(0, 0, 0, dp(activity, 10f)) }
                        setOnClickListener {
                            draft.type = type
                            draft.value = defaultParam(type)
                            // 对齐 GestureEVO：选择「打开应用/其他应用的快捷方式」等事件后直接进「选择应用」，
                            // 选中后自动把图标改成 APP 图标并回到动作设置
                            if (type in appPickerTypes()) {
                                openAppPicker(activity, { pkg, label ->
                                    applyAppIcon(draft, pkg, label)
                                    onPicked()
                                }, { openActionCatalog(activity, draft, onPicked) })
                            } else onPicked()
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

    /** 需要进入「选择应用」页的动作类型（对齐 GestureEVO GestureAddActionActivity.selectAction） */
    private fun appPickerTypes(): Set<ActionType> = setOf(
        ActionType.OPEN_APP, ActionType.OPEN_APP_SMALL_WINDOW, ActionType.FREEZE_APP,
        ActionType.FREEFORM_FOREGROUND, ActionType.SIDE_APP_INDEX, ActionType.OTHER_SHORTCUT
    )

    /** 选中应用后：写入动作参数并自动把图标改为该 APP 图标（对齐 GestureEVO gestureActionIcon 的 OTHER 分支） */
    private fun applyAppIcon(draft: QuickAction, pkg: String, label: String) {
        draft.value = pkg
        draft.label = label
        draft.icon = "📱"
        draft.iconPackage = pkg
    }

    /** 图三「更换动作图标」：应用图标 / 文字图标 / Emoji */
    private fun pickIcon(activity: MainActivity, draft: QuickAction, onPicked: () -> Unit) {
        val items = arrayOf("使用应用图标", "使用文字图标") + EMOJIS.toTypedArray()
        AlertDialog.Builder(activity).setTitle("更换动作图标").setItems(items) { _, which ->
            when {
                which == 0 -> openAppPicker(activity, { pkg, label ->
                    draft.iconPackage = pkg
                    draft.icon = "📱"
                    draft.label = label
                    onPicked()
                }, onPicked)
                which == 1 -> {
                    val input = EditText(activity).apply {
                        hint = "输入要显示在图标上的文字"
                        setText(draft.icon)
                        textSize = 16f
                        setTextColor(TEXT)
                    }
                    val wrap = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(activity, 20f), dp(activity, 12f), dp(activity, 20f), dp(activity, 8f))
                        addView(input)
                    }
                    AlertDialog.Builder(activity).setTitle("文字图标").setView(wrap)
                        .setNegativeButton("取消", null)
                        .setPositiveButton("确定") { _, _ ->
                            draft.iconPackage = ""
                            draft.icon = input.text.toString().trim().take(2).ifBlank { "✦" }
                            onPicked()
                        }.show()
                }
                else -> {
                    draft.iconPackage = ""
                    draft.icon = EMOJIS[which - 2]
                    onPicked()
                }
            }
        }.setNegativeButton("取消", null).show()
    }

    /**
     * 图二「选择应用」：名称搜索 + 用户应用/系统应用切换 + 真实图标列表卡片。
     * 对齐 GestureEVO BaseSelectAPPBottomSheet 的筛选、搜索与列表结构。
     */
    private fun openAppPicker(
        activity: MainActivity,
        onPicked: (String, String) -> Unit,
        onCancel: () -> Unit
    ) {
        val (scroll, box) = page(activity, "选择应用")
        // 顶部返回：回到上一个自定义页面（由调用方重建）
        (box.getChildAt(0) as? LinearLayout)?.getChildAt(0)?.setOnClickListener { onCancel() }
        val pm = activity.packageManager
        val apps = pm.getInstalledApplications(0).sortedBy {
            runCatching { it.loadLabel(pm).toString() }.getOrDefault(it.packageName)
        }

        val search = EditText(activity).apply {
            hint = "🔍  名称"
            textSize = 15f
            setTextColor(TEXT)
            setHintTextColor(SUB)
            setPadding(dp(activity, 16f), dp(activity, 12f), dp(activity, 16f), dp(activity, 12f))
            background = AppUi.rounded(activity, AppUi.FIELD, 12f, 1f, AppUi.STROKE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(activity, 12f)) }
        }
        box.addView(search)

        var systemOnly = false
        val userChip = Button(activity).apply {
            textSize = 15f
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(activity, 18f), dp(activity, 8f), dp(activity, 18f), dp(activity, 8f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, dp(activity, 12f), 0) }
        }
        val sysChip = Button(activity).apply {
            textSize = 15f
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(activity, 18f), dp(activity, 8f), dp(activity, 18f), dp(activity, 8f))
        }
        fun paintChips() {
            userChip.text = if (systemOnly) "用户应用" else "✓  用户应用"
            sysChip.text = if (systemOnly) "✓  系统应用" else "系统应用"
            userChip.background = AppUi.rounded(activity,
                if (systemOnly) AppUi.ITEM else AppUi.FILL, AppUi.PILL_RADIUS,
                if (systemOnly) 1f else 0f, AppUi.STROKE)
            sysChip.background = AppUi.rounded(activity,
                if (systemOnly) AppUi.FILL else AppUi.ITEM, AppUi.PILL_RADIUS,
                if (systemOnly) 0f else 1f, AppUi.STROKE)
            userChip.setTextColor(ACCENT); sysChip.setTextColor(TEXT)
        }
        paintChips()
        val chips = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(activity, 12f))
            addView(userChip); addView(sysChip)
        }
        box.addView(chips)

        val listBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        box.addView(listBox)

        val iconCache = HashMap<String, android.graphics.drawable.Drawable?>()
        fun appIcon(app: ApplicationInfo): android.graphics.drawable.Drawable? =
            iconCache.getOrPut(app.packageName) { runCatching { app.loadIcon(pm) }.getOrNull() }
        val searchHandler = android.os.Handler(android.os.Looper.getMainLooper())
        fun render() {
            listBox.removeAllViews()
            val q = search.text.toString().trim().lowercase()
            var shown = 0
            for (app in apps) {
                val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                if (isSystem != systemOnly) continue
                val label = runCatching { app.loadLabel(pm).toString() }.getOrDefault(app.packageName)
                if (q.isNotBlank() && !label.lowercase().contains(q) &&
                    !app.packageName.lowercase().contains(q)) continue
                if (shown >= 60) break
                shown++
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = AppUi.rounded(activity, CARD, AppUi.ITEM_RADIUS)
                    minimumHeight = dp(activity, 76f)
                    setPadding(dp(activity, 16f), dp(activity, 12f), dp(activity, 16f), dp(activity, 12f))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 0, 0, dp(activity, 10f)) }
                }
                row.addView(ImageView(activity).apply {
                    setImageDrawable(appIcon(app))
                    layoutParams = LinearLayout.LayoutParams(dp(activity, 56f), dp(activity, 56f)).apply {
                        setMargins(0, 0, dp(activity, 16f), 0)
                    }
                })
                val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                texts.addView(TextView(activity).apply {
                    text = label; textSize = 19f; setTextColor(TEXT)
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                texts.addView(TextView(activity).apply {
                    text = app.packageName; textSize = 13f; setTextColor(SUB)
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.setOnClickListener { onPicked(app.packageName, label) }
                listBox.addView(row)
            }
            if (shown == 0) listBox.addView(hint(activity, "没有匹配的应用，试试切换「用户应用 / 系统应用」或换个关键词"))
            else if (shown >= 60) listBox.addView(hint(activity, "仅显示前 60 个结果，输入名称可快速筛选"))
        }
        val renderRunnable = Runnable { render() }
        userChip.setOnClickListener { systemOnly = false; paintChips(); render() }
        sysChip.setOnClickListener { systemOnly = true; paintChips(); render() }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchHandler.removeCallbacks(renderRunnable)
                searchHandler.postDelayed(renderRunnable, 150L)
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        render()
        activity.showCustomPage(scroll)
    }
}
