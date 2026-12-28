package com.wayshim.consumer

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.roundToInt

/**
 * Editorial pewter/violet rendering for [VirtualKeyboardView] in both
 * portrait floating and landscape split-arc layouts.
 */
internal class VirtualKeyboardRenderer {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
        color = MD_ON_SURFACE
        clearShadowLayer()
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
        color = MD_ON_SURFACE_VARIANT
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MD_ON_SURFACE_VARIANT }
    private val keyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = MD_OUTLINE_VARIANT
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun drawPortrait(
        canvas: Canvas,
        width: Int,
        height: Int,
        dragHandleHeight: Int,
        keyHeight: Int,
        theme: Int,
        density: Float,
        capsState: Int,
        keys: List<VirtualKeyboardKey>
    ) {
        if (keys.isEmpty()) return

        if (theme != VirtualKeyboardView.THEME_TRANSPARENT_FULL) {
            bgPaint.color = MD_SURFACE
            val rBg = (BACKDROP_CORNER_DP * density).roundToInt().toFloat()
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), rBg, rBg, bgPaint)
        }

        handlePaint.color = MD_ON_SURFACE_VARIANT
        handlePaint.alpha = 0x66
        val hw = (HANDLE_WIDTH_DP * density).roundToInt() / 2f
        val hh = (HANDLE_HEIGHT_DP * density).roundToInt() / 2f
        val hcx = width / 2f
        val hcy = dragHandleHeight / 2f
        canvas.drawRoundRect(hcx - hw, hcy - hh, hcx + hw, hcy + hh, hh, hh, handlePaint)

        val keyRadius = (KEY_CORNER_DP * density).roundToInt().toFloat()
        for (k in keys) {
            val r = k.rect
            drawKeySurface(
                canvas, r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(),
                keyRadius, k, 255, false, theme, density
            )

            if (!VirtualKeyboardIcons.drawKeyIcon(
                    canvas, k.internalLabel, iconPaint, MD_ON_SURFACE_VARIANT, COLOR_PRIMARY,
                    r.centerX().toFloat(), r.centerY().toFloat(),
                    minOf(r.width(), keyHeight) * 0.32f, 255, density, capsState
                )
            ) {
                textPaint.color = resolveKeyTextColor(k)
                val textSize = (keyHeight * 0.4f).let { if (it <= 0f) 20f else it }
                textPaint.textSize = textSize
                textPaint.isFakeBoldText = false
                val cx = r.centerX().toFloat()
                val cy = r.centerY() - ((textPaint.descent() + textPaint.ascent()) / 2f)
                val display = k.currentLabel ?: k.defaultLabel
                canvas.drawText(display, cx, cy, textPaint)
            }
        }
    }

    fun drawSplitArc(
        canvas: Canvas,
        host: VirtualKeyboardView,
        animProgress: Float,
        theme: Int,
        density: Float,
        symbolLayer: Int,
        capsState: Int,
        capsOrShiftActive: Boolean,
        touchScrollEnabled: Boolean
    ) {
        val alpha = (255 * animProgress).roundToInt().coerceIn(0, 255)
        val slideOffset = (1f - animProgress) * 24f * density
        val cr = KEY_CORNER_DP * density

        if (theme != VirtualKeyboardView.THEME_TRANSPARENT_FULL) {
            drawHalfBackdrop(canvas, host.mLeftClusterRect, slideOffset, alpha, density)
            drawHalfBackdrop(canvas, host.mRightClusterRect, slideOffset, alpha, density)
        }

        for (k in host.mArcKeys) {
            val r = k.rect
            val top = r.top + slideOffset
            val bottom = r.bottom + slideOffset

            drawKeySurface(canvas, r.left.toFloat(), top, r.right.toFloat(), bottom, cr, k, alpha, false, theme, density)

            textPaint.color = resolveKeyTextColor(k)
            textPaint.alpha = alpha
            textPaint.textSize = 16f * density
            textPaint.isFakeBoldText = false
            val cx = r.centerX().toFloat()
            val cy = ((top + bottom) / 2f) - ((textPaint.descent() + textPaint.ascent()) / 2f)
            val display = getLetterDisplay(k, symbolLayer, capsOrShiftActive)
            canvas.drawText(display, cx, cy, textPaint)

            k.longPressNumber?.let { num ->
                subTextPaint.alpha = (0xCC * (alpha / 255f)).roundToInt()
                subTextPaint.textSize = 9f * density
                canvas.drawText(num, r.right - 6f * density, top + 11f * density, subTextPaint)
            }
        }

        host.mCapsKey?.let { k ->
            drawSpecialButton(canvas, k, alpha, slideOffset, cr, theme, density)
            VirtualKeyboardIcons.drawShiftIcon(
                canvas, iconPaint, MD_ON_SURFACE_VARIANT,
                k.rect.centerX().toFloat(), k.rect.centerY() + slideOffset,
                k.rect.height() * 0.42f, alpha, density, capsState
            )
        }
        host.mBkspKey?.let { k ->
            drawSpecialButton(canvas, k, alpha, slideOffset, cr, theme, density)
            VirtualKeyboardIcons.drawBackspaceIcon(
                canvas, iconPaint, MD_ON_SURFACE_VARIANT,
                k.rect.centerX().toFloat(), k.rect.centerY() + slideOffset,
                k.rect.height() * 0.40f, alpha, density
            )
        }
        host.mEnterKey?.let { k ->
            drawSpecialButton(canvas, k, alpha, slideOffset, cr, theme, density)
            VirtualKeyboardIcons.drawEnterIcon(
                canvas, iconPaint, MD_ON_SURFACE_VARIANT,
                k.rect.centerX().toFloat(), k.rect.centerY() + slideOffset,
                k.rect.height() * 0.40f, alpha, density
            )
        }
        host.mSymbolToggleKey?.let { k ->
            drawSpecialButton(canvas, k, alpha, slideOffset, cr, theme, density)
            drawCenteredLabel(
                canvas, k.currentLabel.orEmpty(),
                k.rect.centerX().toFloat(), k.rect.centerY() + slideOffset,
                COLOR_SECONDARY, 12.5f * density, alpha
            )
        }
        host.mCommaKey?.let { k ->
            drawSpecialButton(canvas, k, alpha, slideOffset, cr, theme, density)
            drawCenteredLabel(
                canvas, ",",
                k.rect.centerX().toFloat(), k.rect.centerY() + slideOffset,
                COLOR_TEXT_MUTED, 14f * density, alpha
            )
        }
        host.mPeriodKey?.let { k ->
            drawSpecialButton(canvas, k, alpha, slideOffset, cr, theme, density)
            drawCenteredLabel(
                canvas, ".",
                k.rect.centerX().toFloat(), k.rect.centerY() + slideOffset,
                COLOR_TEXT_MUTED, 14f * density, alpha
            )
        }
        host.mLeftSpaceKey?.let { drawSpecialButton(canvas, it, alpha, slideOffset, cr, theme, density) }
        host.mMinusKey?.let { k ->
            drawSpecialButton(canvas, k, alpha, slideOffset, cr, theme, density)
            drawCenteredLabel(
                canvas, "-",
                k.rect.centerX().toFloat(), k.rect.centerY() + slideOffset,
                COLOR_TEXT_MUTED, 14f * density, alpha
            )
        }
        host.mRightSpaceKey?.let { drawSpecialButton(canvas, it, alpha, slideOffset, cr, theme, density) }
        host.mCornerDismissKey?.let { k ->
            drawSpecialButton(canvas, k, alpha, slideOffset, cr, theme, density)
            VirtualKeyboardIcons.drawDismissIcon(
                canvas, iconPaint, COLOR_PRIMARY,
                k.rect.centerX().toFloat(), k.rect.centerY() + slideOffset, alpha, density
            )
        }

        if (touchScrollEnabled) {
            host.mTouchScrollPadKey?.takeIf { it.rect.width() > 0 }?.let { pad ->
                drawSpecialButton(canvas, pad, alpha, slideOffset, cr, theme, density)
                drawScrollPadGlyph(canvas, pad, slideOffset, alpha, density)
            }
        }

        val wingSlideY = (1f - animProgress) * -16f * density
        val wingCr = WING_CORNER_DP * density
        for (k in host.mWingKeys) {
            canvas.save()
            canvas.translate(0f, wingSlideY)
            val r = k.wingBounds
            drawKeySurface(canvas, r.left, r.top, r.right, r.bottom, wingCr, k, alpha, false, theme, density)
            textPaint.color = resolveKeyMutedTextColor(k)
            textPaint.alpha = alpha
            textPaint.textSize = 12f * density
            textPaint.isFakeBoldText = true
            val cx = k.wingBounds.centerX()
            val cy = k.wingBounds.centerY() - ((textPaint.descent() + textPaint.ascent()) / 2f)
            val display = k.currentLabel ?: k.defaultLabel
            canvas.drawText(display, cx, cy, textPaint)
            canvas.restore()
        }
    }

    private fun drawHalfBackdrop(canvas: Canvas, bounds: RectF, slideOffset: Float, alpha: Int, density: Float) {
        if (bounds.isEmpty) return
        bgPaint.color = MD_SURFACE
        bgPaint.alpha = (0.42f * alpha).roundToInt()
        val radius = (BACKDROP_CORNER_DP * density).roundToInt().toFloat()
        canvas.drawRoundRect(bounds.left, bounds.top + slideOffset, bounds.right, bounds.bottom + slideOffset, radius, radius, bgPaint)
    }

    private fun drawCenteredLabel(
        canvas: Canvas,
        label: String,
        cx: Float,
        midY: Float,
        color: Int,
        textSize: Float,
        alpha: Int
    ) {
        textPaint.color = color
        textPaint.alpha = alpha
        textPaint.textSize = textSize
        textPaint.isFakeBoldText = false
        val cy = midY - ((textPaint.descent() + textPaint.ascent()) / 2f)
        canvas.drawText(label, cx, cy, textPaint)
    }

    private fun drawScrollPadGlyph(
        canvas: Canvas,
        pad: VirtualKeyboardKey,
        slideOffset: Float,
        alpha: Int,
        density: Float
    ) {
        val padCx = pad.rect.centerX().toFloat()
        val padCy = pad.rect.centerY() + slideOffset
        val padH = pad.rect.height().toFloat()
        iconPaint.color = COLOR_PRIMARY
        iconPaint.alpha = (0xCC * (alpha / 255f)).roundToInt()
        iconPaint.style = Paint.Style.STROKE
        iconPaint.strokeWidth = 2f * density
        iconPaint.strokeCap = Paint.Cap.ROUND
        val trackH = padH * 0.30f
        canvas.drawLine(padCx, padCy - trackH, padCx, padCy + trackH, iconPaint)
        iconPaint.strokeWidth = 1.6f * density
        canvas.drawLine(padCx - 4f * density, padCy - trackH + 5f * density, padCx, padCy - trackH, iconPaint)
        canvas.drawLine(padCx + 4f * density, padCy - trackH + 5f * density, padCx, padCy - trackH, iconPaint)
        canvas.drawLine(padCx - 4f * density, padCy + trackH - 5f * density, padCx, padCy + trackH, iconPaint)
        canvas.drawLine(padCx + 4f * density, padCy + trackH - 5f * density, padCx, padCy + trackH, iconPaint)
    }

    private fun drawSpecialButton(
        canvas: Canvas,
        k: VirtualKeyboardKey,
        alpha: Int,
        slideOffset: Float,
        cr: Float,
        theme: Int,
        density: Float
    ) {
        val r = k.rect
        drawKeySurface(canvas, r.left.toFloat(), r.top + slideOffset, r.right.toFloat(), r.bottom + slideOffset, cr, k, alpha, true, theme, density)
    }

    private fun drawKeySurface(
        canvas: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        radiusPx: Float,
        k: VirtualKeyboardKey,
        alpha: Int,
        actionKey: Boolean,
        theme: Int,
        density: Float
    ) {
        val highlighted = k.pressed || k.modActive
        keyBgPaint.alpha = alpha
        if (theme == VirtualKeyboardView.THEME_FILLED || highlighted) {
            keyBgPaint.style = Paint.Style.FILL
            keyBgPaint.color = when {
                highlighted -> MD_PRIMARY_CONTAINER
                actionKey -> MD_SURFACE_CONTAINER
                else -> MD_SURFACE_CONTAINER_HIGH
            }
            canvas.drawRoundRect(l, t, r, b, radiusPx, radiusPx, keyBgPaint)
            keyStrokePaint.style = Paint.Style.STROKE
            keyStrokePaint.strokeWidth = maxOf(1f, density.roundToInt().toFloat())
            keyStrokePaint.color = if (highlighted) COLOR_PRIMARY else MD_OUTLINE_VARIANT
            keyStrokePaint.alpha = alpha
            canvas.drawRoundRect(l, t, r, b, radiusPx, radiusPx, keyStrokePaint)
        } else if (theme == VirtualKeyboardView.THEME_BORDER_ONLY) {
            keyStrokePaint.style = Paint.Style.STROKE
            keyStrokePaint.strokeWidth = maxOf(1f, density.roundToInt().toFloat())
            keyStrokePaint.color = MD_OUTLINE_VARIANT
            keyStrokePaint.alpha = alpha
            canvas.drawRoundRect(l, t, r, b, radiusPx, radiusPx, keyStrokePaint)
        }
    }

    private fun resolveKeyTextColor(k: VirtualKeyboardKey): Int =
        if (k.pressed || k.modActive) MD_ON_PRIMARY_CONTAINER else MD_ON_SURFACE

    private fun resolveKeyMutedTextColor(k: VirtualKeyboardKey): Int =
        if (k.pressed || k.modActive) MD_ON_PRIMARY_CONTAINER else MD_ON_SURFACE_VARIANT

    private fun getLetterDisplay(k: VirtualKeyboardKey, symbolLayer: Int, capsOrShiftActive: Boolean): String {
        val label = k.currentLabel ?: k.defaultLabel
        if (symbolLayer > 0) return label
        if (label.length == 1 && label[0].isLetter()) {
            return if (capsOrShiftActive) label.uppercase() else label.lowercase()
        }
        return label
    }

    companion object {
        const val MD_SURFACE = 0xD92B2830.toInt()
        const val MD_SURFACE_CONTAINER_HIGH = 0xEB6E6B75.toInt()
        const val MD_SURFACE_CONTAINER = 0xEB45424C.toInt()
        const val MD_PRIMARY_CONTAINER = 0xFF7B2CBF.toInt()
        const val MD_ON_SURFACE = 0xFFFFFFFF.toInt()
        const val MD_ON_SURFACE_VARIANT = 0xFFE2DCEB.toInt()
        const val MD_ON_PRIMARY_CONTAINER = 0xFFFFFFFF.toInt()
        const val MD_OUTLINE_VARIANT = 0xCC121212.toInt()

        const val KEY_CORNER_DP = 0f
        const val WING_CORNER_DP = 0f
        const val BACKDROP_CORNER_DP = 0f
        const val HANDLE_WIDTH_DP = 40f
        const val HANDLE_HEIGHT_DP = 2f

        const val COLOR_TEXT_MUTED = MD_ON_SURFACE_VARIANT
        const val COLOR_PRIMARY = 0xFFB87BFF.toInt()
        const val COLOR_SECONDARY = 0xFFD8C2FF.toInt()
    }
}
