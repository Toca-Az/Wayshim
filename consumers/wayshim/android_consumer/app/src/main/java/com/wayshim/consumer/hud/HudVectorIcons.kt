package com.wayshim.consumer.hud

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.wayshim.consumer.R
import kotlin.math.cos
import kotlin.math.sin

/**
 * Official Lucide Icons rendered via native Canvas and Path.
 */
object HudVectorIcons {
    private val sPath = Path()
    private val sRect = RectF()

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

    @JvmStatic
    fun drawIcon(canvas: Canvas, iconId: String?, cx: Float, cy: Float, size: Float, paint: Paint) {
        if (iconId.isNullOrEmpty() || ICON_NONE == iconId) return

        val scale = size / 24f
        val originalColor = paint.color
        val origStyle = paint.style
        val origStroke = paint.strokeWidth

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * scale
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND

        when (iconId) {
            ICON_SAVE -> {
                sPath.reset()
                sPath.moveTo(p(cx, 15.2f, scale), p(cy, 3f, scale))
                sPath.lineTo(p(cx, 19f, scale), p(cy, 6.8f, scale))
                sPath.lineTo(p(cx, 21f, scale), p(cy, 8.8f, scale))
                sPath.lineTo(p(cx, 21f, scale), p(cy, 19f, scale))
                sPath.lineTo(p(cx, 19f, scale), p(cy, 21f, scale))
                sPath.lineTo(p(cx, 5f, scale), p(cy, 21f, scale))
                sPath.lineTo(p(cx, 3f, scale), p(cy, 19f, scale))
                sPath.lineTo(p(cx, 3f, scale), p(cy, 5f, scale))
                sPath.lineTo(p(cx, 5f, scale), p(cy, 3f, scale))
                sPath.close()
                canvas.drawPath(sPath, paint)

                sPath.reset()
                sPath.moveTo(p(cx, 17f, scale), p(cy, 21f, scale))
                sPath.lineTo(p(cx, 17f, scale), p(cy, 14f, scale))
                sPath.lineTo(p(cx, 7f, scale), p(cy, 14f, scale))
                sPath.lineTo(p(cx, 7f, scale), p(cy, 21f, scale))
                canvas.drawPath(sPath, paint)

                sPath.reset()
                sPath.moveTo(p(cx, 7f, scale), p(cy, 3f, scale))
                sPath.lineTo(p(cx, 7f, scale), p(cy, 8f, scale))
                sPath.lineTo(p(cx, 15f, scale), p(cy, 8f, scale))
                canvas.drawPath(sPath, paint)
            }
            ICON_ADD -> {
                canvas.drawLine(p(cx, 5f, scale), p(cy, 12f, scale), p(cx, 19f, scale), p(cy, 12f, scale), paint)
                canvas.drawLine(p(cx, 12f, scale), p(cy, 5f, scale), p(cx, 12f, scale), p(cy, 19f, scale), paint)
            }
            ICON_SNAP -> {
                sPath.reset()
                sPath.moveTo(p(cx, 4f, scale), p(cy, 5f, scale))
                sPath.lineTo(p(cx, 4f, scale), p(cy, 13f, scale))
                sRect.set(p(cx, 4f, scale), p(cy, 5f, scale), p(cx, 20f, scale), p(cy, 21f, scale))
                sPath.arcTo(sRect, 180f, -180f, false)
                sPath.lineTo(p(cx, 20f, scale), p(cy, 5f, scale))
                canvas.drawPath(sPath, paint)

                sPath.reset()
                sPath.moveTo(p(cx, 8.5f, scale), p(cy, 5f, scale))
                sPath.lineTo(p(cx, 8.5f, scale), p(cy, 13f, scale))
                sRect.set(p(cx, 8.5f, scale), p(cy, 8.5f, scale), p(cx, 15.5f, scale), p(cy, 15.5f, scale))
                sPath.arcTo(sRect, 180f, -180f, false)
                sPath.lineTo(p(cx, 15.5f, scale), p(cy, 5f, scale))
                canvas.drawPath(sPath, paint)

                canvas.drawLine(p(cx, 4f, scale), p(cy, 5f, scale), p(cx, 8.5f, scale), p(cy, 5f, scale), paint)
                canvas.drawLine(p(cx, 15.5f, scale), p(cy, 5f, scale), p(cx, 20f, scale), p(cy, 5f, scale), paint)
                canvas.drawLine(p(cx, 4f, scale), p(cy, 9f, scale), p(cx, 8.5f, scale), p(cy, 9f, scale), paint)
                canvas.drawLine(p(cx, 15.5f, scale), p(cy, 9f, scale), p(cx, 20f, scale), p(cy, 9f, scale), paint)
            }
            ICON_LAYOUT -> {
                drawLucideRect(canvas, cx, cy, 3f, 3f, 7f, 7f, 1.5f, scale, paint)
                drawLucideRect(canvas, cx, cy, 14f, 3f, 7f, 7f, 1.5f, scale, paint)
                drawLucideRect(canvas, cx, cy, 14f, 14f, 7f, 7f, 1.5f, scale, paint)
                drawLucideRect(canvas, cx, cy, 3f, 14f, 7f, 7f, 1.5f, scale, paint)
            }
            ICON_EXIT -> {
                sPath.reset()
                sPath.moveTo(p(cx, 16f, scale), p(cy, 17f, scale))
                sPath.lineTo(p(cx, 21f, scale), p(cy, 12f, scale))
                sPath.lineTo(p(cx, 16f, scale), p(cy, 7f, scale))
                canvas.drawPath(sPath, paint)
                canvas.drawLine(p(cx, 21f, scale), p(cy, 12f, scale), p(cx, 9f, scale), p(cy, 12f, scale), paint)
                sPath.reset()
                sPath.moveTo(p(cx, 9f, scale), p(cy, 21f, scale))
                sPath.lineTo(p(cx, 5f, scale), p(cy, 21f, scale))
                sPath.lineTo(p(cx, 3f, scale), p(cy, 19f, scale))
                sPath.lineTo(p(cx, 3f, scale), p(cy, 5f, scale))
                sPath.lineTo(p(cx, 5f, scale), p(cy, 3f, scale))
                sPath.lineTo(p(cx, 9f, scale), p(cy, 3f, scale))
                canvas.drawPath(sPath, paint)
            }
            ICON_COPY -> {
                drawLucideRect(canvas, cx, cy, 8f, 8f, 13f, 13f, 2f, scale, paint)
                sPath.reset()
                sPath.moveTo(p(cx, 4f, scale), p(cy, 16f, scale))
                sPath.lineTo(p(cx, 2f, scale), p(cy, 14f, scale))
                sPath.lineTo(p(cx, 2f, scale), p(cy, 4f, scale))
                sPath.lineTo(p(cx, 4f, scale), p(cy, 2f, scale))
                sPath.lineTo(p(cx, 14f, scale), p(cy, 2f, scale))
                sPath.lineTo(p(cx, 16f, scale), p(cy, 4f, scale))
                canvas.drawPath(sPath, paint)
            }
            ICON_PASTE -> {
                drawLucideRect(canvas, cx, cy, 5f, 4f, 14f, 17f, 2f, scale, paint)
                drawLucideRect(canvas, cx, cy, 9f, 2f, 6f, 4f, 1f, scale, paint)
                canvas.drawLine(p(cx, 8f, scale), p(cy, 11f, scale), p(cx, 16f, scale), p(cy, 11f, scale), paint)
                canvas.drawLine(p(cx, 8f, scale), p(cy, 15f, scale), p(cx, 16f, scale), p(cy, 15f, scale), paint)
            }
            ICON_DELETE -> {
                canvas.drawLine(p(cx, 3f, scale), p(cy, 6f, scale), p(cx, 21f, scale), p(cy, 6f, scale), paint)
                canvas.drawLine(p(cx, 10f, scale), p(cy, 11f, scale), p(cx, 10f, scale), p(cy, 17f, scale), paint)
                canvas.drawLine(p(cx, 14f, scale), p(cy, 11f, scale), p(cx, 14f, scale), p(cy, 17f, scale), paint)
                sPath.reset()
                sPath.moveTo(p(cx, 19f, scale), p(cy, 6f, scale))
                sPath.lineTo(p(cx, 19f, scale), p(cy, 19f, scale))
                sPath.lineTo(p(cx, 17f, scale), p(cy, 21f, scale))
                sPath.lineTo(p(cx, 7f, scale), p(cy, 21f, scale))
                sPath.lineTo(p(cx, 5f, scale), p(cy, 19f, scale))
                sPath.lineTo(p(cx, 5f, scale), p(cy, 6f, scale))
                canvas.drawPath(sPath, paint)
                sPath.reset()
                sPath.moveTo(p(cx, 9f, scale), p(cy, 6f, scale))
                sPath.lineTo(p(cx, 9f, scale), p(cy, 3f, scale))
                sPath.lineTo(p(cx, 15f, scale), p(cy, 3f, scale))
                sPath.lineTo(p(cx, 15f, scale), p(cy, 6f, scale))
                canvas.drawPath(sPath, paint)
            }
            ICON_CUSTOM -> {
                sPath.reset()
                sPath.moveTo(p(cx, 17.19f, scale), p(cy, 2.82f, scale))
                sPath.lineTo(p(cx, 21.17f, scale), p(cy, 6.81f, scale))
                sPath.lineTo(p(cx, 7.34f, scale), p(cy, 20.65f, scale))
                sPath.lineTo(p(cx, 2.52f, scale), p(cy, 21.98f, scale))
                sPath.lineTo(p(cx, 3.84f, scale), p(cy, 17.17f, scale))
                sPath.close()
                canvas.drawPath(sPath, paint)
                canvas.drawLine(p(cx, 15f, scale), p(cy, 5f, scale), p(cx, 19f, scale), p(cy, 9f, scale), paint)
            }
            ICON_SETTINGS -> {
                canvas.drawCircle(cx, cy, 3f * scale, paint)
                canvas.drawCircle(cx, cy, 7.5f * scale, paint)
                var a = 0
                while (a < 360) {
                    val rad = Math.toRadians(a.toDouble())
                    canvas.drawLine(
                        cx + cos(rad).toFloat() * 7.5f * scale,
                        cy + sin(rad).toFloat() * 7.5f * scale,
                        cx + cos(rad).toFloat() * 10.5f * scale,
                        cy + sin(rad).toFloat() * 10.5f * scale,
                        paint
                    )
                    a += 60
                }
            }
            ICON_UP -> {
                sPath.reset()
                sPath.moveTo(p(cx, 5f, scale), p(cy, 12f, scale))
                sPath.lineTo(p(cx, 12f, scale), p(cy, 5f, scale))
                sPath.lineTo(p(cx, 19f, scale), p(cy, 12f, scale))
                canvas.drawPath(sPath, paint)
                canvas.drawLine(p(cx, 12f, scale), p(cy, 19f, scale), p(cx, 12f, scale), p(cy, 5f, scale), paint)
            }
            ICON_DOWN -> {
                sPath.reset()
                sPath.moveTo(p(cx, 5f, scale), p(cy, 12f, scale))
                sPath.lineTo(p(cx, 12f, scale), p(cy, 19f, scale))
                sPath.lineTo(p(cx, 19f, scale), p(cy, 12f, scale))
                canvas.drawPath(sPath, paint)
                canvas.drawLine(p(cx, 12f, scale), p(cy, 5f, scale), p(cx, 12f, scale), p(cy, 19f, scale), paint)
            }
            ICON_LEFT -> {
                sPath.reset()
                sPath.moveTo(p(cx, 12f, scale), p(cy, 19f, scale))
                sPath.lineTo(p(cx, 5f, scale), p(cy, 12f, scale))
                sPath.lineTo(p(cx, 12f, scale), p(cy, 5f, scale))
                canvas.drawPath(sPath, paint)
                canvas.drawLine(p(cx, 19f, scale), p(cy, 12f, scale), p(cx, 5f, scale), p(cy, 12f, scale), paint)
            }
            ICON_RIGHT -> {
                sPath.reset()
                sPath.moveTo(p(cx, 12f, scale), p(cy, 5f, scale))
                sPath.lineTo(p(cx, 19f, scale), p(cy, 12f, scale))
                sPath.lineTo(p(cx, 12f, scale), p(cy, 19f, scale))
                canvas.drawPath(sPath, paint)
                canvas.drawLine(p(cx, 5f, scale), p(cy, 12f, scale), p(cx, 19f, scale), p(cy, 12f, scale), paint)
            }
            ICON_MOUSE_L -> {
                drawLucideRect(canvas, cx, cy, 5f, 2f, 14f, 20f, 7f, scale, paint)
                canvas.drawLine(p(cx, 12f, scale), p(cy, 2f, scale), p(cx, 12f, scale), p(cy, 9f, scale), paint)
                canvas.drawLine(p(cx, 5f, scale), p(cy, 9f, scale), p(cx, 19f, scale), p(cy, 9f, scale), paint)
                paint.style = Paint.Style.FILL
                sRect.set(p(cx, 6f, scale), p(cy, 3f, scale), p(cx, 11f, scale), p(cy, 8f, scale))
                canvas.drawRoundRect(sRect, 2f * scale, 2f * scale, paint)
            }
            ICON_MOUSE_R -> {
                drawLucideRect(canvas, cx, cy, 5f, 2f, 14f, 20f, 7f, scale, paint)
                canvas.drawLine(p(cx, 12f, scale), p(cy, 2f, scale), p(cx, 12f, scale), p(cy, 9f, scale), paint)
                canvas.drawLine(p(cx, 5f, scale), p(cy, 9f, scale), p(cx, 19f, scale), p(cy, 9f, scale), paint)
                paint.style = Paint.Style.FILL
                sRect.set(p(cx, 13f, scale), p(cy, 3f, scale), p(cx, 18f, scale), p(cy, 8f, scale))
                canvas.drawRoundRect(sRect, 2f * scale, 2f * scale, paint)
            }
            ICON_FULLSCREEN -> {
                canvas.drawLine(p(cx, 15f, scale), p(cy, 9f, scale), p(cx, 21f, scale), p(cy, 3f, scale), paint)
                sPath.reset()
                sPath.moveTo(p(cx, 16f, scale), p(cy, 3f, scale))
                sPath.lineTo(p(cx, 21f, scale), p(cy, 3f, scale))
                sPath.lineTo(p(cx, 21f, scale), p(cy, 8f, scale))
                canvas.drawPath(sPath, paint)

                canvas.drawLine(p(cx, 15f, scale), p(cy, 15f, scale), p(cx, 21f, scale), p(cy, 21f, scale), paint)
                sPath.reset()
                sPath.moveTo(p(cx, 21f, scale), p(cy, 16f, scale))
                sPath.lineTo(p(cx, 21f, scale), p(cy, 21f, scale))
                sPath.lineTo(p(cx, 16f, scale), p(cy, 21f, scale))
                canvas.drawPath(sPath, paint)

                canvas.drawLine(p(cx, 9f, scale), p(cy, 15f, scale), p(cx, 3f, scale), p(cy, 21f, scale), paint)
                sPath.reset()
                sPath.moveTo(p(cx, 3f, scale), p(cy, 16f, scale))
                sPath.lineTo(p(cx, 3f, scale), p(cy, 21f, scale))
                sPath.lineTo(p(cx, 8f, scale), p(cy, 21f, scale))
                canvas.drawPath(sPath, paint)

                canvas.drawLine(p(cx, 9f, scale), p(cy, 9f, scale), p(cx, 3f, scale), p(cy, 3f, scale), paint)
                sPath.reset()
                sPath.moveTo(p(cx, 8f, scale), p(cy, 3f, scale))
                sPath.lineTo(p(cx, 3f, scale), p(cy, 3f, scale))
                sPath.lineTo(p(cx, 3f, scale), p(cy, 8f, scale))
                canvas.drawPath(sPath, paint)
            }
            ICON_MENU -> {
                canvas.drawLine(p(cx, 4f, scale), p(cy, 6f, scale), p(cx, 20f, scale), p(cy, 6f, scale), paint)
                canvas.drawLine(p(cx, 4f, scale), p(cy, 12f, scale), p(cx, 20f, scale), p(cy, 12f, scale), paint)
                canvas.drawLine(p(cx, 4f, scale), p(cy, 18f, scale), p(cx, 20f, scale), p(cy, 18f, scale), paint)
            }
            ICON_TOUCHPAD -> {
                drawLucideRect(canvas, cx, cy, 3f, 4f, 18f, 16f, 3f, scale, paint)
                canvas.drawCircle(cx, cy, 2.5f * scale, paint)
            }
            ICON_KEYBOARD -> {
                drawLucideRect(canvas, cx, cy, 2f, 4f, 20f, 16f, 2.5f, scale, paint)
                canvas.drawLine(p(cx, 7f, scale), p(cy, 16f, scale), p(cx, 17f, scale), p(cy, 16f, scale), paint)
                for (kx in floatArrayOf(6f, 10f, 14f, 18f)) canvas.drawCircle(p(cx, kx, scale), p(cy, 8f, scale), 0.8f * scale, paint)
                for (kx in floatArrayOf(8f, 12f, 16f)) canvas.drawCircle(p(cx, kx, scale), p(cy, 12f, scale), 0.8f * scale, paint)
            }
            ICON_KEYBOARD_OFF -> {
                canvas.drawLine(p(cx, 2f, scale), p(cy, 2f, scale), p(cx, 22f, scale), p(cy, 22f, scale), paint)
                sPath.reset()
                sPath.moveTo(p(cx, 9.69f, scale), p(cy, 4f, scale))
                sPath.lineTo(p(cx, 20f, scale), p(cy, 4f, scale))
                sPath.lineTo(p(cx, 22f, scale), p(cy, 6f, scale))
                sPath.lineTo(p(cx, 22f, scale), p(cy, 16.41f, scale))
                canvas.drawPath(sPath, paint)
                sPath.reset()
                sPath.moveTo(p(cx, 20f, scale), p(cy, 20f, scale))
                sPath.lineTo(p(cx, 4f, scale), p(cy, 20f, scale))
                sPath.lineTo(p(cx, 2f, scale), p(cy, 18f, scale))
                sPath.lineTo(p(cx, 2f, scale), p(cy, 6f, scale))
                sPath.lineTo(p(cx, 4f, scale), p(cy, 4f, scale))
                canvas.drawPath(sPath, paint)
                canvas.drawLine(p(cx, 7f, scale), p(cy, 16f, scale), p(cx, 16f, scale), p(cy, 16f, scale), paint)
            }
            ICON_SLIDER -> {
                canvas.drawLine(p(cx, 3f, scale), p(cy, 6f, scale), p(cx, 10f, scale), p(cy, 6f, scale), paint)
                canvas.drawLine(p(cx, 14f, scale), p(cy, 6f, scale), p(cx, 21f, scale), p(cy, 6f, scale), paint)
                canvas.drawLine(p(cx, 12f, scale), p(cy, 3f, scale), p(cx, 12f, scale), p(cy, 9f, scale), paint)
                canvas.drawLine(p(cx, 3f, scale), p(cy, 18f, scale), p(cx, 12f, scale), p(cy, 18f, scale), paint)
                canvas.drawLine(p(cx, 16f, scale), p(cy, 18f, scale), p(cx, 21f, scale), p(cy, 18f, scale), paint)
                canvas.drawLine(p(cx, 14f, scale), p(cy, 15f, scale), p(cx, 14f, scale), p(cy, 21f, scale), paint)
            }
            ICON_EYE -> {
                canvas.drawCircle(cx, cy, 3f * scale, paint)
                sRect.set(p(cx, 2f, scale), p(cy, 4f, scale), p(cx, 22f, scale), p(cy, 20f, scale))
                canvas.drawArc(sRect, 30f, 120f, false, paint)
                canvas.drawArc(sRect, 210f, 120f, false, paint)
            }
        }

        paint.color = originalColor
        paint.style = origStyle
        paint.strokeWidth = origStroke
    }

    private fun p(center: Float, svgCoord: Float, scale: Float): Float = center + (svgCoord - 12f) * scale

    private fun drawLucideRect(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        r: Float,
        scale: Float,
        paint: Paint
    ) {
        val l = p(cx, x, scale)
        val t = p(cy, y, scale)
        sRect.set(l, t, l + w * scale, t + h * scale)
        canvas.drawRoundRect(sRect, r * scale, r * scale, paint)
    }
}
