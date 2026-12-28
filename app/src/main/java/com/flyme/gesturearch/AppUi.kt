package com.flyme.gesturearch

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * 全 App 统一视觉规范，对齐 GestureEVO 设置页：
 * 淡粉背景 / 大圆角卡片 / 胶囊按钮与圆形悬浮钮 / 暗红强调色 / 青绿确认色。
 * 所有页面（Tab、引导、轮盘组管理、动作设置、选择应用）共用这里的颜色与形状。
 */
internal object AppUi {
    val BG = Color.rgb(250, 240, 238)
    val CARD = Color.rgb(246, 228, 224)
    val ITEM = Color.rgb(238, 220, 216)
    val FIELD = Color.rgb(252, 246, 243)
    val FILL = Color.rgb(252, 222, 218)
    val ACCENT = Color.rgb(150, 70, 62)
    val TEXT = Color.rgb(60, 42, 40)
    val SUB = Color.rgb(130, 105, 100)
    val TEAL = Color.rgb(60, 190, 180)
    val BORDER = Color.rgb(220, 190, 184)
    val STROKE = Color.rgb(150, 130, 126)
    val WHITE = Color.WHITE
    val DANGER = Color.rgb(190, 60, 50)

    const val CARD_RADIUS = 20f
    const val ITEM_RADIUS = 16f
    const val PILL_RADIUS = 24f

    fun dp(ctx: Context, v: Float): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun rounded(ctx: Context, color: Int, radiusDp: Float, strokeDp: Float = 0f, strokeColor: Int = STROKE) =
        GradientDrawable().apply {
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setColor(color)
            if (strokeDp > 0f) setStroke(dp(ctx, strokeDp), strokeColor)
        }

    fun oval(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    /** GestureEVO 风格大标题：独占一行、28sp 粗体 */
    fun pageTitle(ctx: Context, text: String, size: Float = 28f) = TextView(ctx).apply {
        this.text = text
        textSize = size
        setTextColor(TEXT)
        setTypeface(null, Typeface.BOLD)
        setPadding(0, 0, 0, dp(ctx, 20f))
    }

    /** 卡片标题：20sp 粗体 */
    fun cardTitle(ctx: Context, text: String) = TextView(ctx).apply {
        this.text = text
        textSize = 20f
        setTextColor(TEXT)
        setTypeface(null, Typeface.BOLD)
        setPadding(0, 0, 0, dp(ctx, 10f))
    }

    fun tintSeek(seek: SeekBar) {
        val tint = ColorStateList.valueOf(ACCENT)
        seek.progressTintList = tint
        seek.thumbTintList = tint
        seek.progressBackgroundTintList = ColorStateList.valueOf(ITEM)
    }

    /** 现代风格水波纹圆角背景：底色 + 涟漪 + 可选描边 */
    fun rippleRounded(ctx: Context, color: Int, radiusDp: Float, strokeDp: Float = 0f,
                      strokeColor: Int = BORDER,
                      rippleColor: Int = Color.argb(46, 90, 40, 34)):
            android.graphics.drawable.RippleDrawable {
        val content = rounded(ctx, color, radiusDp, strokeDp, strokeColor)
        val mask = rounded(ctx, Color.WHITE, radiusDp)
        return android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(rippleColor), content, mask
        )
    }

    /**
     * 现代胶囊按钮：统一大圆角、水波纹、轻阴影、居中粗体文字。
     * filled=true 为强调实心按钮（白字），danger=true 为危险浅底红字，否则为浅粉底强调字。
     */
    fun pillButton(ctx: Context, text: String, filled: Boolean = false, danger: Boolean = false,
                   heightDp: Float = 46f, textSize: Float = 13.5f,
                   onClick: () -> Unit): android.widget.Button = android.widget.Button(ctx).apply {
        this.text = text
        this.textSize = textSize
        isAllCaps = false
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTypeface(null, Typeface.BOLD)
        setTextColor(when {
            filled -> WHITE
            danger -> DANGER
            else -> ACCENT
        })
        background = rippleRounded(
            ctx,
            when {
                filled -> ACCENT
                danger -> Color.rgb(251, 232, 228)
                else -> FILL
            },
            PILL_RADIUS,
            if (filled) 0f else 1f,
            when {
                filled -> ACCENT
                danger -> Color.rgb(232, 188, 182)
                else -> Color.rgb(240, 205, 198)
            }
        )
        stateListAnimator = null
        elevation = dp(ctx, if (filled) 2f else 1f).toFloat()
        minWidth = 0; minimumWidth = 0
        minHeight = dp(ctx, heightDp); minimumHeight = dp(ctx, heightDp)
        setPadding(dp(ctx, 16f), 0, dp(ctx, 16f), 0)
        setOnClickListener { onClick() }
    }

    /** 底部/页面内的圆形操作钮（＋ / ✓ / ⇅ / ←），同样带水波纹与轻阴影 */
    fun circleButton(ctx: Context, sizeDp: Float, bg: Int, content: String,
                      color: Int, onClick: () -> Unit) = android.widget.FrameLayout(ctx).apply {
        background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(Color.argb(40, 90, 40, 34)), oval(bg), oval(Color.WHITE)
        )
        stateListAnimator = null
        elevation = dp(ctx, 3f).toFloat()
        layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp)).apply {
            setMargins(dp(ctx, 8f), 0, dp(ctx, 8f), 0)
        }
        addView(TextView(ctx).apply {
            text = content
            textSize = sizeDp * 0.34f
            setTextColor(color)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER
        ))
        setOnClickListener { onClick() }
    }
}
