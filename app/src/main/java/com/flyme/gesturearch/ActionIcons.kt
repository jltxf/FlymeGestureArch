package com.flyme.gesturearch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import kotlin.math.roundToInt

/**
 * 内置动作图标：参照 Flyme 原生「内置动作」的黑色线性图标风格绘制的矢量图（res/drawable/ic_act_*.xml）。
 * QuickAction.iconRes 保存这里的 name；显示优先级：应用图标 > 内置图标 > 文字/Emoji 图标。
 */
object ActionIcons {
    data class Entry(val name: String, val label: String, val res: Int, val category: String)

    val categories: List<String> = listOf("系统", "控制", "屏幕", "剪贴板", "应用")

    val entries: List<Entry> = listOf(
        // 系统
        Entry("back", "返回", R.drawable.ic_act_back, "系统"),
        Entry("home", "桌面", R.drawable.ic_act_home, "系统"),
        Entry("recent", "最近任务", R.drawable.ic_act_recent, "系统"),
        Entry("notif_panel", "通知栏", R.drawable.ic_act_notif_panel, "系统"),
        Entry("notif_collapse", "收起通知", R.drawable.ic_act_notif_collapse, "系统"),
        Entry("notif_clear", "清除通知", R.drawable.ic_act_notif_clear, "系统"),
        Entry("notif_open", "打开通知", R.drawable.ic_act_notif_open, "系统"),
        Entry("control_center", "控制中心", R.drawable.ic_act_control_center, "系统"),
        Entry("power_menu", "电源菜单", R.drawable.ic_act_power_menu, "系统"),
        Entry("lock", "锁屏", R.drawable.ic_act_lock, "系统"),
        Entry("screen_control", "屏幕控制", R.drawable.ic_act_screen_control, "系统"),
        Entry("foreground_small", "前台应用小窗化", R.drawable.ic_act_foreground_small, "系统"),
        Entry("mini_window", "小米迷你小窗", R.drawable.ic_act_mini_window, "系统"),
        Entry("scroll_top", "滚动到顶部", R.drawable.ic_act_scroll_top, "系统"),
        Entry("scroll_bottom", "滚动到底部", R.drawable.ic_act_scroll_bottom, "系统"),
        Entry("quick_switch", "快速切换应用", R.drawable.ic_act_quick_switch, "系统"),
        Entry("prev_app", "上一个应用", R.drawable.ic_act_prev_app, "系统"),
        // 控制
        Entry("vol_up", "音量 +", R.drawable.ic_act_vol_up, "控制"),
        Entry("vol_down", "音量 -", R.drawable.ic_act_vol_down, "控制"),
        Entry("bright_up", "亮度 +", R.drawable.ic_act_bright_up, "控制"),
        Entry("bright_down", "亮度 -", R.drawable.ic_act_bright_down, "控制"),
        Entry("flashlight", "手电筒", R.drawable.ic_act_flashlight, "控制"),
        Entry("play_pause", "播放/暂停", R.drawable.ic_act_play_pause, "控制"),
        Entry("prev_track", "上一曲", R.drawable.ic_act_prev_track, "控制"),
        Entry("next_track", "下一曲", R.drawable.ic_act_next_track, "控制"),
        Entry("sound_mode", "声音模式", R.drawable.ic_act_sound_mode, "控制"),
        Entry("dnd", "勿扰模式", R.drawable.ic_act_dnd, "控制"),
        Entry("auto_rotate", "自动旋转", R.drawable.ic_act_auto_rotate, "控制"),
        Entry("auto_bright", "自动亮度", R.drawable.ic_act_auto_bright, "控制"),
        Entry("keep_on", "屏幕常亮", R.drawable.ic_act_keep_on, "控制"),
        Entry("input_method", "切换输入法", R.drawable.ic_act_input_method, "控制"),
        // 屏幕
        Entry("screenshot", "截屏", R.drawable.ic_act_screenshot, "屏幕"),
        Entry("region_shot", "区域截屏", R.drawable.ic_act_region_shot, "屏幕"),
        Entry("pin_window", "框选钉图", R.drawable.ic_act_pin_window, "屏幕"),
        Entry("pin_mgr", "钉窗管理", R.drawable.ic_act_pin_mgr, "屏幕"),
        Entry("screen_scan", "屏幕扫码", R.drawable.ic_act_screen_scan, "屏幕"),
        Entry("color_picker", "屏幕取色", R.drawable.ic_act_color_picker, "屏幕"),
        Entry("screen_translate", "屏幕翻译", R.drawable.ic_act_screen_translate, "屏幕"),
        Entry("screen_draw", "屏幕绘制", R.drawable.ic_act_screen_draw, "屏幕"),
        Entry("screen_recognize", "屏幕识别", R.drawable.ic_act_screen_recognize, "屏幕"),
        Entry("link_recognize", "链接识别", R.drawable.ic_act_link_recognize, "屏幕"),
        Entry("image_edit", "图片编辑", R.drawable.ic_act_image_edit, "屏幕"),
        Entry("pointer", "指针", R.drawable.ic_act_pointer, "屏幕"),
        // 剪贴板
        Entry("translate", "翻译", R.drawable.ic_act_translate, "剪贴板"),
        Entry("search_clip", "搜剪贴板", R.drawable.ic_act_search_clip, "剪贴板"),
        Entry("pin_text", "钉文本", R.drawable.ic_act_pin_text, "剪贴板"),
        Entry("pin_image", "钉图片", R.drawable.ic_act_pin_image, "剪贴板"),
        Entry("save_gallery", "存到图库", R.drawable.ic_act_save_gallery, "剪贴板"),
        Entry("open_link", "打开链接", R.drawable.ic_act_open_link, "剪贴板"),
        Entry("search_image", "以图搜图", R.drawable.ic_act_search_image, "剪贴板"),
        Entry("share_clip", "分享剪贴板", R.drawable.ic_act_share_clip, "剪贴板"),
        Entry("to_todo", "转待办", R.drawable.ic_act_to_todo, "剪贴板"),
        Entry("word_segment", "智能分词", R.drawable.ic_act_word_segment, "剪贴板"),
        // 应用
        Entry("floating_ball", "悬浮球显隐", R.drawable.ic_act_floating_ball, "应用"),
        Entry("hot_news", "热点资讯", R.drawable.ic_act_hot_news, "应用"),
        Entry("quick_todo", "快速记待办", R.drawable.ic_act_quick_todo, "应用"),
        Entry("todo_recognize", "待办识别", R.drawable.ic_act_todo_recognize, "应用")
    )

    private val byName: Map<String, Entry> = entries.associateBy { it.name }

    fun find(name: String): Entry? = byName[name]

    fun res(name: String): Int = byName[name]?.res ?: 0

    /** 读取可着色图标 Drawable（调用方需在 Canvas 上设置 bounds） */
    fun drawable(context: Context, name: String, tint: Int? = null): Drawable? {
        val id = res(name)
        if (id == 0) return null
        val d = runCatching { context.getDrawable(id) }.getOrNull() ?: return null
        if (tint != null) runCatching { d.mutate().setTint(tint) }
        return d
    }

    /** 给 ImageView 设置内置图标并按颜色着色；未知名称返回 false */
    fun apply(view: ImageView, name: String, tint: Int? = null): Boolean {
        val d = drawable(view.context, name, tint) ?: return false
        view.setImageDrawable(d)
        return true
    }

    /**
     * 将应用图标按「居中裁剪 + 圆形遮罩」处理成指定边长的圆形图标。
     * 轮盘组按钮容器本身是圆形，而应用图标多为方形/圆角方形，直接绘制会有方形四角露出圆底，
     * 因此应用 APP 图标统一剪裁成圆形；处理失败返回 null，由调用方回退原图标。
     */
    fun circleCrop(context: Context, source: Drawable, size: Int): Drawable? {
        if (size <= 0) return null
        return runCatching {
            val iw = source.intrinsicWidth.takeIf { it > 0 } ?: size
            val ih = source.intrinsicHeight.takeIf { it > 0 } ?: size
            // 等比缩放铺满（centerCrop），避免非方形图标被拉伸变形
            val scale = maxOf(size.toFloat() / iw, size.toFloat() / ih)
            val dw = (iw * scale).roundToInt()
            val dh = (ih * scale).roundToInt()
            val square = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            source.setBounds((size - dw) / 2, (size - dh) / 2, (size + dw) / 2, (size + dh) / 2)
            source.draw(Canvas(square))
            val round = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            Canvas(round).drawCircle(size / 2f, size / 2f, size / 2f, paint)
            BitmapDrawable(context.resources, round)
        }.getOrNull()
    }

    /** 旧版默认 emoji/字符图标 → 内置图标名，覆盖安装时让已添加的默认按钮自动换新图标 */
    fun fromLegacyEmoji(icon: String): String = when (icon.trim()) {
        "⬅", "←" -> "back"
        "🏠" -> "home"
        "▤", "▦" -> "recent"
        "✂" -> "screenshot"
        "🔒" -> "lock"
        "☀" -> "bright_up"
        "🌙" -> "dnd"
        "🔍" -> "search_clip"
        "📌" -> "pin_text"
        "🎵" -> "play_pause"
        "🌐" -> "open_link"
        "📋" -> "search_clip"
        "✉" -> "notif_panel"
        "⏰" -> "todo_recognize"
        "🧭" -> "control_center"
        "📺" -> "screen_control"
        else -> ""
    }

    // 供界面渲染复用的颜色：与截图里的黑色线性图标一致
    val INK: Int = Color.rgb(26, 26, 26)
    val TILE_BG: Int = Color.rgb(236, 233, 230)
}
