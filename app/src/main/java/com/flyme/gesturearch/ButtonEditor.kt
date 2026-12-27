package com.flyme.gesturearch

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

object ButtonEditor {

    fun edit(context: Context, original: QuickAction, title: String, onSaved: (QuickAction) -> Unit) {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20f), dp(context, 12f), dp(context, 20f), dp(context, 8f))
        }
        val rowIcon = row(context,
            label(context, "图标", 13f).apply {
                layoutParams = LinearLayout.LayoutParams(dp(context, 60f), ViewGroup.LayoutParams.WRAP_CONTENT)
            },
            editText(context, original.icon, "例如 💬 / ⬅ / ✦")
        )
        val rowLabel = row(context,
            label(context, "名称", 13f).apply {
                layoutParams = LinearLayout.LayoutParams(dp(context, 60f), ViewGroup.LayoutParams.WRAP_CONTENT)
            },
            editText(context, original.label, "按钮显示文字")
        )
        val types = ActionType.values().map { "${it.name} · ${it.display}" }.toTypedArray()
        val typeSpinner = spinner(context, types, ActionType.values().indexOf(original.type))
        val valueEdit = editText(context, original.value, "包名 / Shell 命令 / Intent / 按键码", singleLine = false).apply {
            minLines = 2
            maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val enabledBox = checkBox(context, "启用该按钮", original.enabled) {}

        root.addView(label(context, "图标（支持 Emoji 或单字符）", 12f))
        root.addView(rowIcon)
        root.addView(label(context, "按钮名称", 12f))
        root.addView(rowLabel)
        root.addView(label(context, "动作类型（参考 GestureEVO）", 12f))
        root.addView(typeSpinner)
        root.addView(label(context, "动作参数", 12f))
        root.addView(valueEdit)
        root.addView(enabledBox)

        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(root)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val edited = QuickAction(
                    label = rowLabel.getChildAt(1).let { (it as android.widget.EditText).text.toString() }.ifBlank { "按钮" },
                    icon = rowIcon.getChildAt(1).let { (it as android.widget.EditText).text.toString() }.ifBlank { "✦" },
                    type = ActionType.values()[typeSpinner.selectedItemPosition.coerceIn(0, types.size - 1)],
                    value = valueEdit.text.toString(),
                    enabled = enabledBox.isChecked
                )
                onSaved(edited)
            }
            .show()
    }

    fun buildListEditor(
        context: Context,
        title: String,
        list: MutableList<QuickAction>,
        onChanged: () -> Unit
    ): LinearLayout {
        val container = card(context, title)
        val itemsBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        container.addView(itemsBox)

        fun refresh() {
            itemsBox.removeAllViews()
            list.forEachIndexed { idx, action ->
                val itemRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(context, 5f), 0, dp(context, 5f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(context, 8f).toFloat()
                        setColor(Color.rgb(248, 250, 252))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 0, 0, dp(context, 6f)) }
                }
                val info = TextView(context).apply {
                    text = "${action.icon} ${action.label}  [${action.type.display}]\n${action.value.take(46)}"
                    textSize = 12f
                    setTextColor(if (action.enabled) Color.rgb(30, 41, 59) else Color.rgb(148, 163, 184))
                    setLineSpacing(2f, 1.15f)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val editBtn = Button(context).apply { text = "编辑"; textSize = 11f; minimumWidth = 0; minWidth = 0 }
                val upBtn = Button(context).apply { text = "↑"; textSize = 11f; minimumWidth = 0; minWidth = 0 }
                val downBtn = Button(context).apply { text = "↓"; textSize = 11f; minimumWidth = 0; minWidth = 0 }
                val delBtn = Button(context).apply { text = "✕"; textSize = 11f; minimumWidth = 0; minWidth = 0 }
                listOf(editBtn, upBtn, downBtn, delBtn).forEach {
                    it.layoutParams = LinearLayout.LayoutParams(
                        dp(context, 40f), dp(context, 32f)
                    )
                }
                editBtn.setOnClickListener {
                    edit(context, action.copyAction(), "编辑 ${action.label}（第 ${idx + 1} 位）") { saved ->
                        list[idx] = saved
                        SettingsStore.save()
                        refresh()
                        onChanged()
                    }
                }
                upBtn.setOnClickListener {
                    if (idx > 0) {
                        val tmp = list[idx - 1]; list[idx - 1] = list[idx]; list[idx] = tmp
                        SettingsStore.save(); refresh(); onChanged()
                    }
                }
                downBtn.setOnClickListener {
                    if (idx < list.size - 1) {
                        val tmp = list[idx + 1]; list[idx + 1] = list[idx]; list[idx] = tmp
                        SettingsStore.save(); refresh(); onChanged()
                    }
                }
                delBtn.setOnClickListener {
                    list.removeAt(idx)
                    SettingsStore.save(); refresh(); onChanged()
                }
                itemRow.addView(info)
                itemRow.addView(editBtn)
                itemRow.addView(upBtn)
                itemRow.addView(downBtn)
                itemRow.addView(delBtn)
                itemsBox.addView(itemRow)
            }
            val addBtn = Button(context).apply {
                text = "＋ 添加按钮（当前 ${list.size} 个）"
                textSize = 12f
                setOnClickListener {
                    edit(context, QuickAction(), "新增快捷按钮") { saved ->
                        list.add(saved)
                        SettingsStore.save()
                        refresh()
                        onChanged()
                    }
                }
            }
            itemsBox.addView(addBtn)
        }
        refresh()
        return container
    }
}
