package com.wayshim.consumer

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface

/** Static vector keycap icon drawing helpers for [VirtualKeyboardView]. */
internal object VirtualKeyboardIcons {
    @JvmStatic
    fun drawKeyIcon(
        canvas: Canvas,
        internalLabel: String?,
        iconPaint: Paint,
        iconColor: Int,
        primaryColor: Int,
        cx: Float,
        cy: Float,
        size: Float,
        alpha: Int,
        density: Float,
        capsState: Int
    ): Boolean = when (internalLabel) {
        "Caps" -> { drawShiftIcon(canvas, iconPaint, iconColor, cx, cy, size, alpha, density, capsState); true }
        "BKSP" -> { drawBackspaceIcon(canvas, iconPaint, iconColor, cx, cy, size, alpha, density); true }
        "Enter" -> { drawEnterIcon(canvas, iconPaint, iconColor, cx, cy, size, alpha, density); true }
        "HIDE" -> { drawDismissIcon(canvas, iconPaint, primaryColor, cx, cy, alpha, density); true }
        else -> false
    }

    @JvmStatic
    fun drawDismissIcon(
        canvas: Canvas,
        iconPaint: Paint,
        primaryColor: Int,
        cx: Float,
        cy: Float,
        alpha: Int,
        density: Float
    ) {
        iconPaint.color = primaryColor
        iconPaint.style = Paint.Style.STROKE
        iconPaint.strokeWidth = 2f * density
        iconPaint.strokeCap = Paint.Cap.ROUND
        iconPaint.strokeJoin = Paint.Join.ROUND
        iconPaint.alpha = alpha

        val w = 12f * density
        val h = 4.5f * density
        val top = cy - h - 8f * density
        val bottom = cy - 2f * density

        canvas.drawRoundRect(cx - w, top, cx + w, bottom, 3f * density, 3f * density, iconPaint)
        canvas.drawLine(cx - w * 0.55f, top + 3f * density, cx + w * 0.55f, top + 3f * density, iconPaint)
        canvas.drawLine(cx - 5f * density, cy + 1f * density, cx, cy + 5f * density, iconPaint)
        canvas.drawLine(cx, cy + 5f * density, cx + 5f * density, cy + 1f * density, iconPaint)

        iconPaint.style = Paint.Style.FILL
        iconPaint.textAlign = Paint.Align.CENTER
        iconPaint.typeface = Typeface.DEFAULT_BOLD
        iconPaint.textSize = 8.5f * density
        canvas.drawText("HIDE", cx, cy + 15f * density, iconPaint)
    }

    private fun setupIconPaint(iconPaint: Paint, iconColor: Int, density: Float, alpha: Int) {
        iconPaint.style = Paint.Style.STROKE
        iconPaint.strokeWidth = maxOf(1.5f, 1.6f * density)
        iconPaint.strokeCap = Paint.Cap.ROUND
        iconPaint.strokeJoin = Paint.Join.ROUND
        iconPaint.color = iconColor
        iconPaint.alpha = alpha
    }

    @JvmStatic
    fun drawShiftIcon(
        canvas: Canvas,
        iconPaint: Paint,
        iconColor: Int,
        cx: Float,
        cy: Float,
        s: Float,
        alpha: Int,
        density: Float,
        capsState: Int
    ) {
        setupIconPaint(iconPaint, iconColor, density, alpha)
        val p = Path().apply {
            moveTo(cx - 0.55f * s, cy + 0.35f * s)
            lineTo(cx, cy - 0.45f * s)
            lineTo(cx + 0.55f * s, cy + 0.35f * s)
        }
        if (capsState == 0) {
            canvas.drawPath(p, iconPaint)
            canvas.drawLine(cx, cy - 0.45f * s, cx, cy + 0.45f * s, iconPaint)
        } else {
            p.lineTo(cx + 0.28f * s, cy + 0.35f * s)
            p.lineTo(cx + 0.28f * s, cy + 0.55f * s)
            p.lineTo(cx - 0.28f * s, cy + 0.55f * s)
            p.lineTo(cx - 0.28f * s, cy + 0.35f * s)
            p.close()
            iconPaint.style = Paint.Style.FILL
            canvas.drawPath(p, iconPaint)
            iconPaint.style = Paint.Style.STROKE
            if (capsState == 2) {
                canvas.drawLine(cx - 0.55f * s, cy + 0.75f * s, cx + 0.55f * s, cy + 0.75f * s, iconPaint)
            }
        }
    }

    @JvmStatic
    fun drawBackspaceIcon(
        canvas: Canvas,
        iconPaint: Paint,
        iconColor: Int,
        cx: Float,
        cy: Float,
        s: Float,
        alpha: Int,
        density: Float
    ) {
        setupIconPaint(iconPaint, iconColor, density, alpha)
        val hw = 0.62f * s
        val hh = 0.42f * s
        val nose = 0.22f * s
        val p = Path().apply {
            moveTo(cx - hw + nose, cy - hh)
            lineTo(cx + hw - nose, cy - hh)
            lineTo(cx + hw, cy)
            lineTo(cx + hw - nose, cy + hh)
            lineTo(cx - hw + nose, cy + hh)
            lineTo(cx - hw, cy)
            close()
        }
        canvas.drawPath(p, iconPaint)
        val ix = cx + 0.02f * s
        val ih = 0.16f * s
        canvas.drawLine(ix - ih, cy - ih, ix + ih, cy + ih, iconPaint)
        canvas.drawLine(ix - ih, cy + ih, ix + ih, cy - ih, iconPaint)
    }

    @JvmStatic
    fun drawEnterIcon(
        canvas: Canvas,
        iconPaint: Paint,
        iconColor: Int,
        cx: Float,
        cy: Float,
        s: Float,
        alpha: Int,
        density: Float
    ) {
        setupIconPaint(iconPaint, iconColor, density, alpha)
        val p = Path().apply {
            moveTo(cx + 0.45f * s, cy - 0.5f * s)
            lineTo(cx + 0.45f * s, cy + 0.25f * s)
            quadTo(cx + 0.45f * s, cy + 0.45f * s, cx + 0.2f * s, cy + 0.45f * s)
            lineTo(cx - 0.35f * s, cy + 0.45f * s)
        }
        canvas.drawPath(p, iconPaint)
        canvas.drawLine(cx - 0.35f * s, cy + 0.45f * s, cx - 0.05f * s, cy + 0.15f * s, iconPaint)
        canvas.drawLine(cx - 0.35f * s, cy + 0.45f * s, cx - 0.05f * s, cy + 0.75f * s, iconPaint)
    }
}
