package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import com.wayshim.consumer.R
import kotlin.math.roundToInt

/**
 * Vector icons backed by Android [android.graphics.drawable.VectorDrawable] XML resources.
 */
object HudVectorIcons {
    const val ICON_NONE = "none"
    const val ICON_SAVE = "save"
    const val ICON_ADD = "add"
    const val ICON_SNAP = "snap"
    const val ICON_LAYOUT = "layout"
    const val ICON_EXIT = "exit"
    const val ICON_COPY = "copy"
    const val ICON_PASTE = "paste"
    const val ICON_DELETE = "delete"
    const val ICON_CUSTOM = "custom"
    const val ICON_SETTINGS = "settings"

    const val ICON_UP = "up"
    const val ICON_DOWN = "down"
    const val ICON_LEFT = "left"
    const val ICON_RIGHT = "right"
    const val ICON_FULLSCREEN = "fullscreen"
    const val ICON_MENU = "menu"
    const val ICON_MOUSE_L = "mouse_l"
    const val ICON_MOUSE_R = "mouse_r"
    const val ICON_TOUCHPAD = "touchpad"
    const val ICON_KEYBOARD = "keyboard"
    const val ICON_KEYBOARD_OFF = "keyboard_off"
    const val ICON_SLIDER = "slider"
    const val ICON_EYE = "eye"

    @JvmField
    val ALL_ICONS = arrayOf(
        ICON_UP, ICON_DOWN, ICON_LEFT, ICON_RIGHT,
        ICON_MOUSE_L, ICON_MOUSE_R, ICON_COPY, ICON_PASTE,
        ICON_KEYBOARD, ICON_FULLSCREEN, ICON_MENU, ICON_SETTINGS
    )

    @JvmField
    val ICON_LABELS = intArrayOf(
        R.string.hud_direction_up, R.string.hud_direction_down, R.string.hud_direction_left, R.string.hud_direction_right,
        R.string.hud_editor_icon_mouse_l, R.string.hud_editor_icon_mouse_r, R.string.hud_editor_copy, R.string.hud_editor_icon_paste,
        R.string.hud_editor_icon_keyboard, R.string.hud_editor_icon_fullscreen, R.string.hud_editor_icon_menu, R.string.hud_editor_icon_settings
    )

    private val DRAWABLE_CACHE = HashMap<Int, Drawable>(24)

    private fun drawableResFor(iconId: String?): Int = when (iconId) {
        ICON_SAVE -> R.drawable.ic_hud_save
        ICON_ADD -> R.drawable.ic_hud_add
        ICON_SNAP -> R.drawable.ic_hud_snap
        ICON_LAYOUT -> R.drawable.ic_hud_layout
        ICON_EXIT -> R.drawable.ic_hud_exit
        ICON_COPY -> R.drawable.ic_hud_copy
        ICON_PASTE -> R.drawable.ic_hud_paste
        ICON_DELETE -> R.drawable.ic_hud_delete
        ICON_CUSTOM -> R.drawable.ic_hud_custom
        ICON_SETTINGS -> R.drawable.ic_hud_settings
        ICON_UP -> R.drawable.ic_hud_up
        ICON_DOWN -> R.drawable.ic_hud_down
        ICON_LEFT -> R.drawable.ic_hud_left
        ICON_RIGHT -> R.drawable.ic_hud_right
        ICON_FULLSCREEN -> R.drawable.ic_hud_fullscreen
        ICON_MENU -> R.drawable.ic_hud_menu
        ICON_MOUSE_L -> R.drawable.ic_hud_mouse_l
        ICON_MOUSE_R -> R.drawable.ic_hud_mouse_r
        ICON_TOUCHPAD -> R.drawable.ic_hud_touchpad
        ICON_KEYBOARD -> R.drawable.ic_hud_keyboard
        ICON_KEYBOARD_OFF -> R.drawable.ic_hud_keyboard_off
        ICON_SLIDER -> R.drawable.ic_hud_slider
        ICON_EYE -> R.drawable.ic_hud_eye
        else -> 0
    }

    @JvmStatic
    fun drawIcon(ctx: Context, canvas: Canvas, iconId: String?, cx: Float, cy: Float, size: Float, paint: Paint) {
        if (iconId.isNullOrEmpty() || ICON_NONE == iconId) return
        val resId = drawableResFor(iconId)
        if (resId == 0) return
        val drawable = DRAWABLE_CACHE[resId] ?: (ctx.getDrawable(resId)?.mutate()?.also { DRAWABLE_CACHE[resId] = it } ?: return)
        val half = size * 0.5f
        drawable.setBounds(
            (cx - half).roundToInt(),
            (cy - half).roundToInt(),
            (cx + half).roundToInt(),
            (cy + half).roundToInt()
        )
        drawable.setTint(paint.color)
        drawable.draw(canvas)
    }
}
