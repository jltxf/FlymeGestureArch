package com.flyme.gesturearch

import android.app.AlertDialog
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.Collator
import java.util.Locale
import java.util.concurrent.Executors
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
            addView(AppUi.circleButton(activity, 40f, CARD, "←", ACCENT) { activity.closeCustomPage() })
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
        AppUi.pillButton(activity, text, heightDp = 48f, textSize = 14f, onClick = onClick).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(activity, 6f), 0, dp(activity, 6f)) }
        }

    private fun hint(activity: MainActivity, text: String): TextView =
        TextView(activity).apply {
            this.text = text; textSize = 12f; setTextColor(SUB)
            setPadding(0, dp(activity, 4f), 0, 0)
        }

    /** 批量添加目标：按「先填第 3 列，第 3 列满后再填第 1 列」的规则追加，完成后执行 onDone */
    private class BatchTarget(val side: GestureSide, val onDone: () -> Unit)

    /** 动作对应的应用包名（优先使用应用图标包名，其次把形如包名的参数视为包名） */
    private fun actionPackage(a: QuickAction): String {
        if (a.iconPackage.isNotBlank()) return a.iconPackage
        val v = a.value.trim()
        return if (v.contains('.') && !v.startsWith("http") && !v.contains(" ")) v else ""
    }

    /** 应用条目：标签在后台线程解析一次并缓存，列表滚动/搜索时不再反复查询 PackageManager */
    private data class AppEntry(
        val packageName: String,
        val label: String,
        val isSystem: Boolean
    )

    @Volatile private var appEntriesCache: List<AppEntry>? = null
    @Volatile private var appEntriesAtMs: Long = 0L
    private val appLoadExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "app-list-loader").apply { isDaemon = true }
    }
    private val appIconExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "app-icon-loader").apply { isDaemon = true }
    }
    private val pickerMain = Handler(Looper.getMainLooper())
    private val appIconCache = LruCache<String, Drawable>(600)

    /** 指定列可放图标上限（与绘制/管理页共用同一套同心圆几何） */
    private fun zoneLimit(activity: MainActivity, zone: ArcZone): Int {
        val (sw, sh) = OverlayController.screenSize(activity)
        val rings = ArcLayout.ringCapacities(
            SettingsStore.get(), sw, sh, activity.resources.displayMetrics.density
        )
        return if (zone == ArcZone.INNER) (rings.firstOrNull() ?: 3) else rings.drop(1).sum()
    }

    /**
     * 后台加载已安装应用列表（查 PackageManager + 解析标签 + 拼音/语言排序全部放到后台线程）。
     * 有缓存时立即回调，超过 60 秒再后台刷新一次；首次打开显示「正在加载」，不卡主线程。
     */
    private fun loadAppEntries(activity: MainActivity, onLoaded: (List<AppEntry>) -> Unit) {
        val cached = appEntriesCache
        val stale = System.currentTimeMillis() - appEntriesAtMs > 60_000L
        if (cached != null) {
            onLoaded(cached)
            if (!stale) return
        }
        val appCtx = activity.applicationContext
        appLoadExecutor.execute {
            val pm = appCtx.packageManager
            val entries = runCatching {
                val collator = Collator.getInstance(Locale.getDefault())
                pm.getInstalledApplications(0).map { info ->
                    val label = runCatching { info.loadLabel(pm).toString() }
                        .getOrDefault(info.packageName)
                    AppEntry(info.packageName, label, (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
                }.sortedWith { a, b -> collator.compare(a.label, b.label) }
            }.getOrDefault(emptyList())
            if (entries.isNotEmpty()) {
                appEntriesCache = entries
                appEntriesAtMs = System.currentTimeMillis()
            }
            pickerMain.post { onLoaded(entries) }
        }
    }

    /**
     * 多选批量添加：先填充第 3 列（内侧环），第 3 列满了再填充第 1 列（外侧环，首环 7 个后自动外扩），
     * 两列都满后剩余应用跳过。
     */
    private fun batchAddActions(
        activity: MainActivity,
        target: BatchTarget,
        type: ActionType,
        picks: List<Pair<String, String>>
    ) {
        val settings = SettingsStore.get()
        val inner = settings.buttonsFor(target.side, ArcZone.INNER)
        val outer = settings.buttonsFor(target.side, ArcZone.OUTER)
        val innerLimit = zoneLimit(activity, ArcZone.INNER)
        val outerLimit = zoneLimit(activity, ArcZone.OUTER)
        var addedInner = 0
        var addedOuter = 0
        var skipped = 0
        for ((pkg, label) in picks) {
            val action = QuickAction(
                label = label,
                icon = "📱",
                type = type,
                value = pkg,
                iconPackage = pkg
            )
            when {
                inner.size < innerLimit -> { inner.add(action); addedInner++ }
                outer.size < outerLimit -> { outer.add(action); addedOuter++ }
                else -> skipped++
            }
        }
        val added = addedInner + addedOuter
        SettingsStore.save()
        EventHub.log("动作", "INFO",
            "批量添加 $added 个图标（${type.display}）：第 3 列 +$addedInner，第 1 列 +$addedOuter" +
                if (skipped > 0) "，超出容量跳过 $skipped 个" else "")
        val msg = when {
            added == 0 -> "轮盘已满，未添加图标"
            skipped > 0 -> "已添加 $added 个（第3列 $addedInner / 第1列 $addedOuter），超出容量跳过 $skipped 个"
            else -> "已添加 $added 个（第3列 $addedInner / 第1列 $addedOuter）"
        }
        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
        target.onDone()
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
        val sysIcons = ArcLayout.systemIconCount(settings)
        box.addView(hint(activity,
            "当前 ${list.size} / $limit 个图标；${if (zone == ArcZone.INNER) "第 3 列固定只放 3 个图标，与系统图标射线对齐" else "第 1 列首环 $sysIcons 个（对齐系统 $sysIcons 个图标），超过后自动扩到容量更大的下一环：${outerCaps.joinToString(" + ")}"}" +
            "；列数策略：竖屏固定 3 列，横屏装不下时按屏幕安全区最多扩 2 列（共 5 列）"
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
                text = if (action.iconRes.isNotBlank() && action.iconPackage.isBlank())
                    "${idx + 1}.  ${action.label}" else "${idx + 1}. ${action.icon}  ${action.label}"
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
                    textSize = 11.5f
                    isAllCaps = false
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(color)
                    minWidth = 0; minimumWidth = 0
                    minHeight = 0; minimumHeight = 0
                    setPadding(0, 0, 0, 0)
                    background = AppUi.rippleRounded(activity,
                        if (color == AppUi.DANGER) android.graphics.Color.rgb(251, 232, 228) else AppUi.FILL,
                        AppUi.PILL_RADIUS, 1f, android.graphics.Color.rgb(240, 205, 198))
                    stateListAnimator = null
                    elevation = dp(activity, 1f).toFloat()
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
        box.addView(softButton(activity, "☑ 批量添加应用（多选，先填第3列再填第1列）") {
            if (list.size >= limit) {
                Toast.makeText(activity, "该轮盘组已达上限 $limit 个图标", Toast.LENGTH_SHORT).show()
            } else {
                val target = BatchTarget(side) { openZoneManager(activity, side, zone) }
                openAppPicker(
                    activity,
                    onPicked = { pkg, label ->
                        batchAddActions(activity, target, ActionType.OPEN_APP, listOf(pkg to label))
                    },
                    onCancel = { openZoneManager(activity, side, zone) },
                    batch = target,
                    batchType = ActionType.OPEN_APP,
                    startInMulti = true
                )
            }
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
        existing: QuickAction? = null,
        onReturn: (() -> Unit)? = null
    ) {
        val settings = SettingsStore.get()
        val list = settings.buttonsFor(side, zone)
        val draft = existing ?: (list.getOrNull(index)?.copyAction() ?: QuickAction())

        val (scroll, box) = page(activity, "动作设置")
        fun back() {
            if (onReturn != null) onReturn.invoke() else openZoneManager(activity, side, zone)
        }
        (box.getChildAt(0) as? LinearLayout)?.getChildAt(0)?.setOnClickListener { back() }
        box.addView(hint(activity, "轮盘组（左右同套） · ${zone.display} · ${if (create) "新增图标" else "编辑第 ${index + 1} 个图标"}"))
        fun rebuild() { openActionSetup(activity, side, zone, index, create, draft, onReturn) }

        // 更换动作图标：应用图标 / 内置线性图标 / 文字图标 三种来源
        val iconCard = tile(activity, "更换动作图标")
        val iconSize = dp(activity, 76f)
        val iconPreview = android.widget.FrameLayout(activity).apply {
            background = AppUi.rounded(activity, ActionIcons.TILE_BG, 18f, 1f, AppUi.BORDER)
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
            }
            val appIcon = if (draft.iconPackage.isNotBlank()) runCatching {
                activity.packageManager.getApplicationIcon(draft.iconPackage)
            }.getOrNull() else null
            val lineIcon = if (appIcon == null && draft.iconRes.isNotBlank())
                ActionIcons.drawable(activity, draft.iconRes, ActionIcons.INK) else null
            addView(when {
                appIcon != null -> ImageView(activity).apply {
                    setImageDrawable(appIcon)
                    setPadding(dp(activity, 12f), dp(activity, 12f), dp(activity, 12f), dp(activity, 12f))
                }
                lineIcon != null -> ImageView(activity).apply {
                    setImageDrawable(lineIcon)
                    setPadding(dp(activity, 18f), dp(activity, 18f), dp(activity, 18f), dp(activity, 18f))
                }
                else -> TextView(activity).apply {
                    text = draft.icon.ifBlank { "✦" }; textSize = 34f; setTextColor(ACCENT)
                    gravity = android.view.Gravity.CENTER
                }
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
            openActionCatalog(activity, draft, onPicked = {
                openActionSetup(activity, side, zone, index, create, draft, onReturn)
            }, batchTarget = BatchTarget(side) { back() })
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
                openActionSetup(activity, side, zone, index, create, draft, onReturn)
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
                } else if (draft.type == ActionType.OTHER_LINK && draft.value.isBlank()) {
                    Toast.makeText(activity, "请填写链接或 Intent URI", Toast.LENGTH_SHORT).show()
                } else {
                    if (create && index >= list.size) list.add(draft)
                    else if (index < list.size) list[index] = draft
                    else list.add(draft)
                    SettingsStore.save()
                    // 对齐 GestureEVO：保存后回到「编辑轮盘内容」列表（或可视化轮盘编辑页）
                    back()
                }
            })
            if (!create && index < list.size) {
                box.addView(AppUi.pillButton(activity, "删除", danger = true, heightDp = 48f, textSize = 14f) {
                    list.removeAt(index)
                    SettingsStore.save(); back()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, dp(activity, 6f), 0, dp(activity, 6f)) }
                })
            }
        }
        activity.showCustomPage(scroll)
    }

    /** 图四：选择动作（搜索 + GestureEVO 分类目录） */
    private fun openActionCatalog(
        activity: MainActivity,
        draft: QuickAction,
        batchTarget: BatchTarget? = null,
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
                            // 选中后自动把图标改成 APP 图标并回到动作设置；
                            // 带 batchTarget 时该页默认多选，选 1 个仍走原流程，选多个则批量追加到当前列
                            if (type in appPickerTypes()) {
                                openAppPicker(
                                    activity,
                                    onPicked = { pkg, label ->
                                        applyAppIcon(draft, pkg, label)
                                        onPicked()
                                    },
                                    onCancel = { openActionCatalog(activity, draft, batchTarget, onPicked) },
                                    batch = batchTarget,
                                    batchType = type,
                                    startInMulti = batchTarget != null,
                                    singleConfirm = if (batchTarget != null) {
                                        { pkg, label ->
                                            applyAppIcon(draft, pkg, label)
                                            onPicked()
                                        }
                                    } else null
                                )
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
        draft.iconRes = ""
    }

    /** 「更换动作图标」：与 Flyme 内置动作同风格的内置线性图标网格，同时保留应用图标 / 文字图标入口 */
    private fun pickIcon(activity: MainActivity, draft: QuickAction, onPicked: () -> Unit) {
        val (scroll, box) = page(activity, "更换动作图标")
        // 顶部返回箭头回到动作设置页（不改动当前图标）
        (box.getChildAt(0) as? LinearLayout)?.getChildAt(0)?.setOnClickListener { onPicked() }

        fun showTextIconDialog() {
            val input = EditText(activity).apply {
                hint = "输入要显示在图标上的文字"
                setText(draft.icon)
                textSize = 16f
                setTextColor(TEXT)
                setSingleLine(true)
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
                    draft.iconRes = ""
                    draft.icon = input.text.toString().trim().take(2).ifBlank { "✦" }
                    onPicked()
                }.show()
        }

        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(activity, 4f))
        }
        fun topButton(text: String, onClick: () -> Unit) =
            AppUi.pillButton(activity, text, heightDp = 42f, textSize = 13f, onClick = onClick).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(activity, 4f), 0, dp(activity, 4f), 0)
                }
            }
        topRow.addView(topButton("使用应用图标") {
            openAppPicker(activity, { pkg, label ->
                draft.iconPackage = pkg
                draft.iconRes = ""
                draft.icon = "📱"
                draft.label = label
                onPicked()
            }, onPicked)
        })
        topRow.addView(topButton("使用文字图标") { showTextIconDialog() })
        box.addView(topRow)

        val search = EditText(activity).apply {
            hint = "搜索图标…"
            textSize = 15f; setTextColor(TEXT); setHintTextColor(SUB)
            setSingleLine(true)
            setPadding(dp(activity, 16f), dp(activity, 12f), dp(activity, 16f), dp(activity, 12f))
            background = AppUi.rounded(activity, AppUi.FIELD, 12f, 1f, AppUi.STROKE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(activity, 10f), 0, dp(activity, 4f)) }
        }
        box.addView(search)

        val listContainer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        box.addView(listContainer)

        fun cell(entry: ActionIcons.Entry): View {
            val selected = draft.iconRes == entry.name && draft.iconPackage.isBlank()
            val cellView = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(activity, 5f), 0, dp(activity, 5f), dp(activity, 12f))
                }
                setOnClickListener {
                    draft.iconPackage = ""
                    draft.iconRes = entry.name
                    onPicked()
                }
            }
            val tile = android.widget.FrameLayout(activity).apply {
                background = if (selected) AppUi.rippleRounded(activity, AppUi.FILL, 16f, 2f, ACCENT)
                else AppUi.rippleRounded(activity, ActionIcons.TILE_BG, 16f, 0f, ActionIcons.TILE_BG)
                layoutParams = LinearLayout.LayoutParams(dp(activity, 56f), dp(activity, 56f))
                addView(ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = entry.label
                    ActionIcons.apply(this, entry.name, ActionIcons.INK)
                }, android.widget.FrameLayout.LayoutParams(dp(activity, 32f), dp(activity, 32f), Gravity.CENTER))
            }
            cellView.addView(tile)
            cellView.addView(TextView(activity).apply {
                text = entry.label
                textSize = 11f
                setTextColor(if (selected) ACCENT else TEXT)
                gravity = Gravity.CENTER
                maxLines = 2
                setPadding(0, dp(activity, 5f), 0, 0)
            })
            return cellView
        }

        fun render(query: String) {
            listContainer.removeAllViews()
            val q = query.trim().lowercase()
            for (category in ActionIcons.categories) {
                val items = ActionIcons.entries.filter {
                    it.category == category && (q.isBlank() || it.label.lowercase().contains(q))
                }
                if (items.isEmpty()) continue
                listContainer.addView(TextView(activity).apply {
                    text = category
                    textSize = 16f
                    setTextColor(TEXT)
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setPadding(dp(activity, 4f), dp(activity, 8f), 0, dp(activity, 10f))
                })
                val rows = (items.size + 3) / 4
                for (r in 0 until rows) {
                    val rowView = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                    for (c in 0 until 4) {
                        val idx = r * 4 + c
                        if (idx < items.size) rowView.addView(cell(items[idx]))
                        else rowView.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
                    }
                    listContainer.addView(rowView)
                }
            }
            if (listContainer.childCount == 0) listContainer.addView(hint(activity, "没有匹配的图标"))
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

    private class AppRowHolder(
        val icon: ImageView,
        val name: TextView,
        val pkg: TextView,
        val check: TextView
    )

    /**
     * 图二「选择应用」：名称搜索 + 用户应用/系统应用切换 + 真实图标列表。
     * 性能：应用列表与标签在后台线程加载并缓存（首次打开不再把 PackageManager 查询压在主线程），
     * 列表用 ListView 复用行视图、图标后台懒加载 + LruCache，滚动与搜索不再卡顿。
     * 多选：传入 batch 后支持多选，底部一键把选中的应用批量追加到当前列；
     * 多选模式下只选 1 个且提供了 singleConfirm 时仍走原有单选流程（回到动作设置命名保存）。
     */
    private fun openAppPicker(
        activity: MainActivity,
        onPicked: (String, String) -> Unit,
        onCancel: () -> Unit,
        batch: BatchTarget? = null,
        batchType: ActionType = ActionType.OPEN_APP,
        startInMulti: Boolean = false,
        singleConfirm: ((String, String) -> Unit)? = null
    ) {
        val target = batch
        var multiMode = target != null && startInMulti
        val selected = LinkedHashMap<String, String>()   // 包名 -> 应用名，保持点选顺序
        val maxAdd = if (target != null) {
            val st = SettingsStore.get()
            val innerLeft = (zoneLimit(activity, ArcZone.INNER) -
                st.buttonsFor(target.side, ArcZone.INNER).size).coerceAtLeast(0)
            val outerLeft = (zoneLimit(activity, ArcZone.OUTER) -
                st.buttonsFor(target.side, ArcZone.OUTER).size).coerceAtLeast(0)
            innerLeft + outerLeft
        } else Int.MAX_VALUE
        // 已在轮盘中的 App：多选时显示为已选中且不可再勾选
        val inWheel: Set<String> = if (target != null) {
            val st = SettingsStore.get()
            (st.buttonsFor(target.side, ArcZone.INNER) + st.buttonsFor(target.side, ArcZone.OUTER))
                .map { actionPackage(it) }.filter { it.isNotBlank() }.toSet()
        } else emptySet()
        // 单选确认还需要至少能选 1 个（例如编辑已有图标时列已满）
        val selectCap = if (target == null) Int.MAX_VALUE
        else if (singleConfirm != null) maxOf(1, maxAdd) else maxAdd

        var systemOnly = false
        var loaded = false
        var allApps: List<AppEntry> = emptyList()
        val visibleApps = ArrayList<AppEntry>()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(activity, 20f), dp(activity, 8f), dp(activity, 20f), dp(activity, 16f))
        }
        // 顶部返回：回到上一个自定义页面（由调用方重建）
        root.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(activity, 12f))
            addView(AppUi.circleButton(activity, 40f, CARD, "←", ACCENT) { onCancel() })
        })
        root.addView(AppUi.pageTitle(activity, "选择应用"))

        val search = EditText(activity).apply {
            hint = "🔍  输入名称 / 包名筛选"
            textSize = 15f
            isSingleLine = true
            setTextColor(TEXT)
            setHintTextColor(SUB)
            setPadding(dp(activity, 16f), dp(activity, 12f), dp(activity, 16f), dp(activity, 12f))
            background = AppUi.rounded(activity, AppUi.FIELD, 12f, 1f, AppUi.STROKE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(activity, 12f)) }
        }
        root.addView(search)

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
        val multiChip: Button? = if (target != null) Button(activity).apply {
            textSize = 14f
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(activity, 14f), dp(activity, 8f), dp(activity, 14f), dp(activity, 8f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(activity, 10f), 0, 0, 0) }
        } else null

        fun paintChips() {
            userChip.text = if (systemOnly) "用户应用" else "✓  用户应用"
            sysChip.text = if (systemOnly) "✓  系统应用" else "系统应用"
            userChip.background = AppUi.rippleRounded(activity,
                if (systemOnly) AppUi.ITEM else AppUi.FILL, AppUi.PILL_RADIUS,
                if (systemOnly) 1f else 0f, AppUi.BORDER)
            sysChip.background = AppUi.rippleRounded(activity,
                if (systemOnly) AppUi.FILL else AppUi.ITEM, AppUi.PILL_RADIUS,
                if (systemOnly) 0f else 1f, AppUi.BORDER)
            userChip.setTextColor(ACCENT); sysChip.setTextColor(TEXT)
            multiChip?.let {
                it.text = if (multiMode) "✓ 多选" else "多选"
                it.background = AppUi.rippleRounded(activity,
                    if (multiMode) AppUi.FILL else AppUi.ITEM, AppUi.PILL_RADIUS,
                    if (multiMode) 0f else 1f, AppUi.BORDER)
                it.setTextColor(if (multiMode) ACCENT else TEXT)
            }
        }
        paintChips()
        root.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(activity, 10f))
            addView(userChip); addView(sysChip)
            multiChip?.let { addView(it) }
        })

        val info = TextView(activity).apply {
            textSize = 12f; setTextColor(SUB)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(activity, 6f))
        }
        root.addView(info)

        val normalBg = AppUi.rounded(activity, CARD, AppUi.ITEM_RADIUS)
        val selectedBg = AppUi.rounded(activity, AppUi.FILL, AppUi.ITEM_RADIUS, 1.5f, ACCENT)
        val appCtx = activity.applicationContext

        fun bindIcon(iv: ImageView, pkg: String) {
            iv.tag = pkg
            val cached = appIconCache.get(pkg)
            if (cached != null) {
                iv.setImageDrawable(cached)
                return
            }
            iv.setImageDrawable(null)
            appIconExecutor.execute {
                val d = runCatching { appCtx.packageManager.getApplicationIcon(pkg) }.getOrNull()
                if (d != null) appIconCache.put(pkg, d)
                pickerMain.post { if (iv.tag == pkg) iv.setImageDrawable(d) }
            }
        }

        val appAdapter = object : BaseAdapter() {
            override fun getCount(): Int = visibleApps.size
            override fun getItem(position: Int): Any = visibleApps[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val entry = visibleApps[position]
                val holder: AppRowHolder
                val v: View
                if (convertView == null) {
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(activity, 72f)
                        setPadding(dp(activity, 14f), dp(activity, 10f), dp(activity, 14f), dp(activity, 10f))
                    }
                    val icon = ImageView(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(activity, 52f), dp(activity, 52f)).apply {
                            setMargins(0, 0, dp(activity, 14f), 0)
                        }
                        background = AppUi.oval(AppUi.ITEM)
                        setPadding(dp(activity, 6f), dp(activity, 6f), dp(activity, 6f), dp(activity, 6f))
                    }
                    row.addView(icon)
                    val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                    val name = TextView(activity).apply {
                        textSize = 18f; setTextColor(TEXT)
                        isSingleLine = true
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                    val pkg = TextView(activity).apply {
                        textSize = 12f; setTextColor(SUB)
                        isSingleLine = true
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                    texts.addView(name); texts.addView(pkg)
                    row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    val check = TextView(activity).apply {
                        textSize = 20f; gravity = Gravity.CENTER
                        minWidth = dp(activity, 28f)
                    }
                    row.addView(check)
                    holder = AppRowHolder(icon, name, pkg, check)
                    row.tag = holder
                    v = row
                } else {
                    v = convertView
                    holder = convertView.tag as AppRowHolder
                }
                val locked = target != null && inWheel.contains(entry.packageName)
                val isSelected = multiMode && selected.containsKey(entry.packageName)
                v.background = if (isSelected) selectedBg else normalBg
                v.alpha = if (locked) 0.55f else 1f
                holder.name.text = entry.label
                holder.pkg.text = entry.packageName
                holder.check.text = when {
                    locked -> "已添加"
                    multiMode -> if (isSelected) "✓" else "○"
                    else -> ""
                }
                holder.check.textSize = if (locked) 12f else 20f
                holder.check.setTextColor(if (isSelected) ACCENT else SUB)
                bindIcon(holder.icon, entry.packageName)
                return v
            }
        }

        val listView = ListView(activity).apply {
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = dp(activity, 10f)
            setPadding(0, dp(activity, 2f), 0, dp(activity, 2f))
            clipToPadding = false
            adapter = appAdapter
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val loading = TextView(activity).apply {
            text = "正在加载应用列表…"
            textSize = 15f; setTextColor(SUB)
            gravity = Gravity.CENTER
            setPadding(dp(activity, 12f), dp(activity, 12f), dp(activity, 12f), dp(activity, 12f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(listView)
        root.addView(loading)

        // 多选底部操作栏：仅在传入 batch 时显示
        val selInfo = TextView(activity).apply {
            textSize = 13f; setTextColor(SUB)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val selectAllBtn = AppUi.pillButton(activity, "全选", heightDp = 42f, textSize = 13f) {}.apply {
            minimumWidth = dp(activity, 64f)
            minWidth = dp(activity, 64f)
            setPadding(dp(activity, 12f), 0, dp(activity, 12f), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 42f)
            ).apply { setMargins(0, 0, dp(activity, 8f), 0) }
        }
        val confirmBtn = AppUi.pillButton(activity, "✓ 添加", filled = true, heightDp = 42f, textSize = 14f) {}.apply {
            minimumWidth = dp(activity, 104f)
            minWidth = dp(activity, 104f)
            setPadding(dp(activity, 16f), 0, dp(activity, 16f), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 42f)
            )
        }
        val bottomBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(activity, 10f), 0, 0)
            addView(selInfo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(selectAllBtn)
            addView(confirmBtn)
        }
        if (target != null) root.addView(bottomBar)

        fun buildInfoText(): String {
            if (!loaded) return ""
            if (allApps.isEmpty()) return "未读取到应用列表"
            val extra = if (target != null && multiMode) {
                " · 已选 ${selected.size} 个，最多还能添加 ${(maxAdd - selected.size).coerceAtLeast(0)} 个"
            } else ""
            val lockedNote = if (target != null && inWheel.isNotEmpty()) " · 轮盘中已添加 ${inWheel.size} 个应用" else ""
            return "共 ${visibleApps.size} 个应用$extra$lockedNote"
        }

        fun updateListState() {
            if (!loaded) {
                listView.visibility = View.GONE
                loading.visibility = View.VISIBLE
                loading.text = "正在加载应用列表…"
                return
            }
            if (visibleApps.isEmpty()) {
                listView.visibility = View.GONE
                loading.visibility = View.VISIBLE
                loading.text = if (allApps.isEmpty()) "未读取到应用列表"
                else "没有匹配的应用，试试切换「用户应用 / 系统应用」或换个关键词"
            } else {
                listView.visibility = View.VISIBLE
                loading.visibility = View.GONE
            }
        }

        fun updateSelectionUi() {
            if (target == null) return
            bottomBar.visibility = if (multiMode) View.VISIBLE else View.GONE
            selInfo.text = "已选 ${selected.size} 个"
            confirmBtn.text = "✓ 添加 (${selected.size})"
            confirmBtn.alpha = if (selected.isEmpty()) 0.45f else 1f
            info.text = buildInfoText()
        }

        fun toggle(entry: AppEntry) {
            if (target != null && inWheel.contains(entry.packageName)) {
                Toast.makeText(activity, "该应用已在轮盘中，不能重复勾选", Toast.LENGTH_SHORT).show()
                return
            }
            if (selected.containsKey(entry.packageName)) {
                selected.remove(entry.packageName)
            } else {
                if (selected.size >= selectCap) {
                    Toast.makeText(activity, "最多还能添加 $selectCap 个图标", Toast.LENGTH_SHORT).show()
                    return
                }
                selected[entry.packageName] = entry.label
            }
            updateSelectionUi()
            appAdapter.notifyDataSetChanged()
        }

        fun applyFilter() {
            val q = search.text.toString().trim().lowercase()
            visibleApps.clear()
            for (app in allApps) {
                if (app.isSystem != systemOnly) continue
                if (q.isNotEmpty() && !app.label.lowercase().contains(q) &&
                    !app.packageName.lowercase().contains(q)) continue
                visibleApps.add(app)
            }
            updateListState()
            appAdapter.notifyDataSetChanged()
            listView.setSelection(0)
            info.text = buildInfoText()
        }

        listView.setOnItemClickListener { _, _, position, _ ->
            if (position < 0 || position >= visibleApps.size) return@setOnItemClickListener
            val entry = visibleApps[position]
            if (multiMode) toggle(entry) else onPicked(entry.packageName, entry.label)
        }
        userChip.setOnClickListener { systemOnly = false; paintChips(); applyFilter() }
        sysChip.setOnClickListener { systemOnly = true; paintChips(); applyFilter() }
        multiChip?.setOnClickListener {
            multiMode = !multiMode
            paintChips()
            updateSelectionUi()
            appAdapter.notifyDataSetChanged()
        }
        if (target != null) {
            val bt = target
            selectAllBtn.setOnClickListener {
                var reachLimit = false
                for (e in visibleApps) {
                    if (target != null && inWheel.contains(e.packageName)) continue
                    if (selected.size >= selectCap) { reachLimit = true; break }
                    if (!selected.containsKey(e.packageName)) selected[e.packageName] = e.label
                }
                if (reachLimit) {
                    Toast.makeText(activity, "最多还能添加 $selectCap 个图标，已按上限选中", Toast.LENGTH_SHORT).show()
                }
                updateSelectionUi()
                appAdapter.notifyDataSetChanged()
            }
            confirmBtn.setOnClickListener {
                if (selected.isEmpty()) return@setOnClickListener
                val picks = selected.map { it.key to it.value }
                if (picks.size == 1 && singleConfirm != null) {
                    singleConfirm(picks[0].first, picks[0].second)
                } else {
                    batchAddActions(activity, bt, batchType, picks)
                }
            }
        }
        val searchRunnable = Runnable { applyFilter() }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                pickerMain.removeCallbacks(searchRunnable)
                pickerMain.postDelayed(searchRunnable, 120L)
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        updateListState()
        if (target != null) updateSelectionUi()
        activity.showCustomPage(root)

        // 列表加载放到最后：有缓存会同步回调（立即显示），首次则后台加载完成后刷新
        loadAppEntries(activity) { entries ->
            loaded = true
            allApps = entries
            applyFilter()
            if (target != null) updateSelectionUi()
        }
    }
}
