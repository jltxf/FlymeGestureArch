package com.flyme.gesturearch

import android.content.Context
import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import kotlin.math.roundToInt

internal fun dp(ctx: Context, value: Float): Int = (value * ctx.resources.displayMetrics.density).roundToInt()

/** GestureEVO 风格大圆角卡片：淡粉底、无描边、20sp 粗体卡片标题 */
internal fun card(ctx: Context, title: String? = null): LinearLayout = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL
    background = AppUi.rounded(ctx, AppUi.CARD, AppUi.CARD_RADIUS)
    setPadding(dp(ctx, 20f), dp(ctx, 18f), dp(ctx, 20f), dp(ctx, 18f))
    layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(0, 0, 0, dp(ctx, 14f)) }
    if (title != null) addView(AppUi.cardTitle(ctx, title))
}

internal fun label(ctx: Context, text: String, size: Float = 13f, color: Int = AppUi.SUB) =
    TextView(ctx).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setLineSpacing(2f, 1.2f)
    }

internal fun sectionTitle(ctx: Context, text: String) = TextView(ctx).apply {
    this.text = text
    textSize = 16f
    setTextColor(AppUi.ACCENT)
    setTypeface(null, android.graphics.Typeface.BOLD)
    setPadding(0, dp(ctx, 12f), 0, dp(ctx, 6f))
}

/** 胶囊按钮：现代圆角 + 水波纹 + 轻阴影（用于并排操作按钮） */
internal fun primaryButton(ctx: Context, text: String, onClick: () -> Unit): Button =
    AppUi.pillButton(ctx, text, heightDp = 46f, textSize = 12.5f, onClick = onClick).apply {
        isSingleLine = false
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(ctx, 10f), dp(ctx, 6f), dp(ctx, 10f), dp(ctx, 6f))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(ctx, 4f), dp(ctx, 5f), dp(ctx, 4f), dp(ctx, 5f))
        }
    }

/** 通栏现代胶囊按钮（强调实心） */
internal fun accentButton(ctx: Context, text: String, onClick: () -> Unit): Button =
    AppUi.pillButton(ctx, text, filled = true, heightDp = 48f, textSize = 14f, onClick = onClick).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(ctx, 6f), 0, dp(ctx, 6f)) }
    }

/** 圆角描边输入框（对齐 GestureEVO「选择应用」的搜索框） */
internal fun editText(ctx: Context, value: String, hint: String = "", singleLine: Boolean = true) =
    EditText(ctx).apply {
        setText(value)
        this.hint = hint
        setHintTextColor(AppUi.SUB)
        textSize = 14f
        if (singleLine) inputType = InputType.TYPE_CLASS_TEXT
        setTextColor(AppUi.TEXT)
        background = AppUi.rounded(ctx, AppUi.FIELD, 12f, 1f, AppUi.STROKE)
        setPadding(dp(ctx, 14f), dp(ctx, 12f), dp(ctx, 14f), dp(ctx, 12f))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(ctx, 4f), 0, dp(ctx, 10f)) }
    }

/** 勾选栏统一改为开关按钮（Switch）样式，保持原有文字与颜色风格 */
internal fun checkBox(ctx: Context, text: String, checked: Boolean, onChange: (Boolean) -> Unit): android.widget.Switch =
    android.widget.Switch(ctx).apply {
        this.text = text
        isChecked = checked
        textSize = 14f
        setTextColor(AppUi.TEXT)
        thumbTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(AppUi.ACCENT, AppUi.STROKE)
        )
        trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(android.graphics.Color.argb(140, 150, 70, 62), AppUi.BORDER)
        )
        setPadding(0, dp(ctx, 8f), 0, dp(ctx, 8f))
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }

internal fun seekRow(
    ctx: Context,
    title: String,
    value: Int,
    min: Int,
    max: Int,
    unit: String = "",
    onValue: (Int) -> Unit
): LinearLayout {
    val valueText = TextView(ctx).apply {
        text = "$value$unit"
        textSize = 13f
        setTextColor(AppUi.ACCENT)
        setTypeface(null, android.graphics.Typeface.BOLD)
        gravity = Gravity.END
        minWidth = dp(ctx, 56f)
    }
    val seek = SeekBar(ctx).apply {
        this.max = max - min
        progress = value - min
        AppUi.tintSeek(this)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                val actual = p + min
                valueText.text = "$actual$unit"
                if (fromUser) onValue(actual)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }
    return LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(ctx, 4f), 0, dp(ctx, 4f))
        addView(label(ctx, title, 13f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
        addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f))
        addView(valueText)
    }
}

internal fun row(ctx: Context, vararg views: android.view.View): LinearLayout = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    views.forEach { addView(it) }
}

/** 圆角描边下拉框，代替系统下划线样式 */
internal fun spinner(ctx: Context, items: Array<String>, selected: Int): Spinner =
    Spinner(ctx, android.R.attr.spinnerStyle).apply {
        val adapter = android.widget.ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, items)
        this.adapter = adapter
        background = AppUi.rounded(ctx, AppUi.FIELD, 12f, 1f, AppUi.BORDER)
        setPadding(dp(ctx, 12f), dp(ctx, 8f), dp(ctx, 12f), dp(ctx, 8f))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(ctx, 4f), 0, dp(ctx, 10f)) }
        setSelection(selected.coerceIn(0, items.size - 1))
    }
