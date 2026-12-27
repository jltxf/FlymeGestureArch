package com.flyme.gesturearch

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import kotlin.math.roundToInt

internal fun dp(ctx: Context, value: Float): Int = (value * ctx.resources.displayMetrics.density).roundToInt()

internal fun card(ctx: Context, title: String? = null): LinearLayout = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL
    background = GradientDrawable().apply {
        cornerRadius = dp(ctx, 14f).toFloat()
        setColor(Color.WHITE)
        setStroke(dp(ctx, 1f), Color.rgb(226, 232, 240))
    }
    setPadding(dp(ctx, 16f), dp(ctx, 14f), dp(ctx, 16f), dp(ctx, 14f))
    layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(0, 0, 0, dp(ctx, 12f)) }
    if (title != null) {
        addView(TextView(ctx).apply {
            text = title
            textSize = 15f
            setTextColor(Color.rgb(15, 23, 42))
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, dp(ctx, 10f))
        })
    }
}

internal fun label(ctx: Context, text: String, size: Float = 13f, color: Int = Color.rgb(71, 85, 105)) =
    TextView(ctx).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setLineSpacing(2f, 1.2f)
    }

internal fun sectionTitle(ctx: Context, text: String) = TextView(ctx).apply {
    this.text = text
    textSize = 14f
    setTextColor(Color.rgb(37, 99, 235))
    setTypeface(null, android.graphics.Typeface.BOLD)
    setPadding(0, dp(ctx, 12f), 0, dp(ctx, 6f))
}

internal fun primaryButton(ctx: Context, text: String, onClick: () -> Unit) = Button(ctx).apply {
    this.text = text
    textSize = 13f
    setOnClickListener { onClick() }
    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        setMargins(dp(ctx, 4f), 0, dp(ctx, 4f), 0)
    }
}

internal fun editText(ctx: Context, value: String, hint: String = "", singleLine: Boolean = true) =
    EditText(ctx).apply {
        setText(value)
        this.hint = hint
        textSize = 13f
        if (singleLine) inputType = InputType.TYPE_CLASS_TEXT
        setTextColor(Color.rgb(15, 23, 42))
        setBackgroundColor(Color.rgb(241, 245, 249))
        setPadding(dp(ctx, 10f), dp(ctx, 8f), dp(ctx, 10f), dp(ctx, 8f))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(ctx, 4f), 0, dp(ctx, 4f)) }
    }

internal fun checkBox(ctx: Context, text: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    CheckBox(ctx).apply {
        this.text = text
        isChecked = checked
        textSize = 13f
        setTextColor(Color.rgb(30, 41, 59))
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
        setTextColor(Color.rgb(37, 99, 235))
        gravity = Gravity.END
        minWidth = dp(ctx, 56f)
    }
    val seek = SeekBar(ctx).apply {
        this.max = max - min
        progress = value - min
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

internal fun spinner(ctx: Context, items: Array<String>, selected: Int): Spinner =
    Spinner(ctx, android.R.attr.spinnerStyle).apply {
        val adapter = android.widget.ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, items)
        this.adapter = adapter
        setSelection(selected.coerceIn(0, items.size - 1))
    }
