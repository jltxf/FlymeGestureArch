package com.flyme.gesturearch

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/**
 * 校准期间的屏幕常驻提示条：
 * 用户离开 App 去唤出 Flyme 手势时，仍能直接看到「是否正在校准、采样到多少节点、成功或失败原因」。
 * 悬浮条不可触摸、不抢焦点，不拦截任何手势与原生面板点击；仅在校准等待期间存在。
 */
object CalibrationBanner {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var view: TextView? = null
    private var wm: WindowManager? = null
    private var hideRunnable: Runnable? = null
    private var lastToastMs = 0L

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block()
        else mainHandler.post(block)
    }

    @Volatile var isVisible: Boolean = false
        private set

    fun show(status: String, success: Boolean = false, autoHideMs: Long = 0L) {
        runOnMain {
            hideRunnable?.let { mainHandler.removeCallbacks(it) }
            hideRunnable = null
            val host = OverlayController.resolveHostSimple()
            if (host == null) {
                val now = System.currentTimeMillis()
                if (now - lastToastMs > 2_000L) {
                    lastToastMs = now
                    Toast.makeText(App.appContext, status, Toast.LENGTH_LONG).show()
                }
                return@runOnMain
            }
            val (ctx, manager, type) = host
            wm = manager
            val tv = view ?: TextView(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(Color.WHITE)
                textSize = 13f
                val pad = (10f * ctx.resources.displayMetrics.density).roundToInt()
                setPadding(pad * 2, pad, pad * 2, pad)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 12f * ctx.resources.displayMetrics.density
                    setColor(Color.rgb(30, 41, 59))
                    setStroke(1, Color.rgb(96, 165, 250))
                }
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = (28f * ctx.resources.displayMetrics.density).roundToInt()
                }
                runCatching { manager.addView(this, lp) }
                view = this
            }
            tv.text = status
            tv.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * ctx.resources.displayMetrics.density
                setColor(if (success) Color.rgb(21, 128, 61) else Color.rgb(30, 41, 59))
                setStroke(1, if (success) Color.rgb(74, 222, 128) else Color.rgb(96, 165, 250))
            }
            isVisible = true
            if (autoHideMs > 0L) {
                hideRunnable = Runnable { hide() }.also { mainHandler.postDelayed(it, autoHideMs) }
            }
        }
    }

    fun hide() {
        runOnMain {
            hideRunnable?.let { mainHandler.removeCallbacks(it) }
            hideRunnable = null
            val v = view ?: return@runOnMain
            runCatching { (wm ?: OverlayController.resolveHostSimple()?.second)?.removeViewImmediate(v) }
            view = null
            wm = null
            isVisible = false
        }
    }
}
