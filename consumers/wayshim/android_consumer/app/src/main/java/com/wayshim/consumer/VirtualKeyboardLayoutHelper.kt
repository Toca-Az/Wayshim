package com.wayshim.consumer

import android.content.SharedPreferences
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Geometry, cluster offset, and hit-testing calculations for [VirtualKeyboardView].
 */
internal object VirtualKeyboardLayoutHelper {
    @JvmStatic
    fun layoutPortraitKeys(
        viewW: Int,
        viewH: Int,
        dragHandleHeight: Int,
        padding: Int,
        keys: List<VirtualKeyboardKey>
    ): Int {
        val totalRows = KeyboardKeySpecs.STANDARD_ROWS.size
        if (totalRows == 0) return 20

        val availH = maxOf(20, viewH - dragHandleHeight - padding * (totalRows + 1))
        val keyHeight = maxOf(20, availH / totalRows)

        var keyIndex = 0
        for (row in 0 until totalRows) {
            val numKeys = KeyboardKeySpecs.STANDARD_ROWS[row].size
            var totalWeight = 0f
            for (c in 0 until numKeys) totalWeight += keys[keyIndex + c].weight
            if (totalWeight <= 0f) totalWeight = 1.0f

            val rowWidth = (viewW - padding * (numKeys + 1)).let { if (it < 10) viewW else it }
            val unit = rowWidth / totalWeight
            val rowY = maxOf(0, dragHandleHeight + padding + row * (keyHeight + padding))

            var x = padding
            for (c in 0 until numKeys) {
                val k = keys[keyIndex + c]
                val rawW = if (c == numKeys - 1) viewW - x - padding else (unit * k.weight).toInt()
                val w = maxOf(25, rawW)
                k.rect.set(x, rowY, x + w, rowY + keyHeight)
                x += w + padding
            }
            keyIndex += numKeys
        }
        return keyHeight
    }

    @JvmStatic
    fun layoutSplitArc(
        host: VirtualKeyboardView,
        viewW: Int,
        viewH: Int,
        prefs: SharedPreferences,
        density: Float,
        symbolLayer: Int,
        rh: Boolean,
        touchScrollEnabled: Boolean
    ) {
        if (viewW <= 0 || viewH <= 0) return

        val bottomMarginDp = prefs.getFloat("keyboard_bottom_margin_dp", 8f)
        val customKeyHDp = prefs.getFloat("keyboard_key_height_dp", 42f)

        val u = 38f * density
        val keyH = customKeyHDp * density
        val gap = 5f * density
        val indent = 0.5f * u
        val capsW = 1.5f * u
        val bkspW = 1.5f * u
        val enterW = 1.5f * u
        val margin = 8f * density
        val rightMargin = viewW - margin

        val row3Bottom = viewH - bottomMarginDp * density
        val row3Top = row3Bottom - keyH
        val row2Bottom = row3Top - gap
        val row2Top = row2Bottom - keyH
        val row1Bottom = row2Top - gap
        val row1Top = row1Bottom - keyH
        val row0Bottom = row1Top - gap
        val row0Top = row0Bottom - keyH

        val spaceW = maxOf(76f * density, 2.0f * u)
        val commaLeft = margin + capsW + gap
        val spaceLeft = commaLeft + u + gap
        val minusLeft = spaceLeft + spaceW + gap
        val periodRight = rightMargin - enterW - gap
        val spaceRRight = periodRight - u - gap
        val disW = 52f * density
        val disRight = spaceRRight - spaceW - gap

        for (k in host.mArcKeys) {
            if (k.isArc) {
                k.keyHeight = keyH
                k.keyWidth = u
                if (!k.isRight) {
                    val (kLeft, kTop) = when (k.ringIndex) {
                        2 -> (margin + k.colIndex * (u + gap)) to row0Top
                        1 -> (margin + indent + k.colIndex * (u + gap)) to row1Top
                        else -> (margin + capsW + gap + k.colIndex * (u + gap)) to row2Top
                    }
                    k.rect.set(kLeft.roundToInt(), kTop.roundToInt(), (kLeft + u).roundToInt(), (kTop + keyH).roundToInt())
                } else {
                    val (kRight, kTop) = when (k.ringIndex) {
                        2 -> (rightMargin - (k.ringTotalKeys - 1 - k.colIndex) * (u + gap)) to row0Top
                        1 -> ((rightMargin - indent) - (k.ringTotalKeys - 1 - k.colIndex) * (u + gap)) to row1Top
                        else -> ((rightMargin - bkspW - gap) - (k.ringTotalKeys - 1 - k.colIndex) * (u + gap)) to row2Top
                    }
                    k.rect.set((kRight - u).roundToInt(), kTop.roundToInt(), kRight.roundToInt(), (kTop + keyH).roundToInt())
                }
                k.currentCx = k.rect.centerX().toFloat()
                k.currentCy = k.rect.centerY().toFloat()
                continue
            }

            when (k.internalLabel) {
                "Caps" -> {
                    setActionRect(k, margin, row2Top, capsW, keyH)
                    k.currentLabel = when (symbolLayer) {
                        1 -> "=\\<"
                        2 -> "?123"
                        else -> "Caps"
                    }
                }
                "SymbolToggle" -> {
                    setActionRect(k, margin, row3Top, capsW, keyH)
                    k.currentLabel = if (symbolLayer == 0) "?123" else "ABC"
                }
                "," -> setActionRect(k, commaLeft, row3Top, u, keyH, ",")
                "SpaceL" -> setActionRect(k, spaceLeft, row3Top, spaceW, keyH, "")
                "-" -> setActionRect(k, minusLeft, row3Top, u, keyH, "-")
                "BKSP" -> setActionRect(k, rightMargin - bkspW, row2Top, bkspW, keyH)
                "Enter" -> setActionRect(k, rightMargin - enterW, row3Top, enterW, keyH)
                "." -> setActionRect(k, periodRight - u, row3Top, u, keyH, ".")
                "SpaceR" -> setActionRect(k, spaceRRight - spaceW, row3Top, spaceW, keyH, "")
                "HIDE" -> setActionRect(k, disRight - disW, row3Top, disW, keyH)
                "SCROLL" -> {
                    k.isRight = !rh
                    if (touchScrollEnabled) {
                        val padH = 2 * keyH + gap
                        val padLeft = if (rh) {
                            margin + indent + 3 * (u + gap) + u + gap
                        } else {
                            (rightMargin - indent) - 3 * (u + gap) - u - gap - u
                        }
                        setActionRect(k, padLeft, row1Top, u, padH)
                    } else {
                        k.rect.set(0, 0, 0, 0)
                        k.currentCx = -1000f
                        k.currentCy = -1000f
                    }
                }
            }
        }

        val wingColW = 44f * density
        val wingBtnH = 32f * density
        val wingSpacing = 4f * density
        val wingBottom = row0Top - 10f * density
        val wingRow1Top = wingBottom - wingBtnH
        val wingRow0Top = wingRow1Top - wingSpacing - wingBtnH
        val wingTop = maxOf(8f * density, wingRow0Top)

        for (k in host.mWingKeys) {
            k.beveledPath = null
            if (!k.isRight) {
                val col = k.wingIndex % 3
                val row = k.wingIndex / 3
                val kLeft = margin + col * (wingColW + wingSpacing)
                val kTop = wingTop + row * (wingBtnH + wingSpacing)
                k.wingBounds.set(kLeft, kTop, kLeft + wingColW, kTop + wingBtnH)
            } else {
                val col: Int
                val row: Int
                if (k.wingIndex >= 12) {
                    col = -1
                    row = k.wingIndex - 12
                } else {
                    val idx = k.wingIndex - 6
                    col = idx % 3
                    row = idx / 3
                }
                val kRight = rightMargin - (2 - col) * (wingColW + wingSpacing)
                val kLeft = kRight - wingColW
                val kTop = wingTop + row * (wingBtnH + wingSpacing)
                k.wingBounds.set(kLeft, kTop, kRight, kTop + wingBtnH)
            }
        }

        applyHalfOffset(host, false, host.mSplitLeftPctX * viewW, host.mSplitLeftPctY * viewH, density)
        applyHalfOffset(host, true, host.mSplitRightPctX * viewW, host.mSplitRightPctY * viewH, density)
    }

    private fun applyHalfOffset(
        host: VirtualKeyboardView,
        right: Boolean,
        dx: Float,
        dy: Float,
        density: Float
    ) {
        val bounds = if (right) host.mRightClusterRect else host.mLeftClusterRect
        bounds.setEmpty()
        val idx = dx.roundToInt()
        val idy = dy.roundToInt()

        for (k in host.mArcKeys) {
            if (k.isRight != right || k.rect.isEmpty) continue
            offsetKey(k, idx, idy)
            unionRect(bounds, k.rect)
        }
        for (k in host.mWingKeys) {
            if (k.isRight != right) continue
            k.wingBounds.offset(dx, dy)
            if (!k.wingBounds.isEmpty) {
                if (bounds.isEmpty) bounds.set(k.wingBounds) else bounds.union(k.wingBounds)
            }
        }
        if (!bounds.isEmpty) {
            val pad = (6f * density).roundToInt().toFloat()
            bounds.inset(-pad, -pad)
        }
    }

    private fun setActionRect(
        k: VirtualKeyboardKey,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        label: String? = null
    ) {
        k.keyWidth = width
        k.keyHeight = height
        k.rect.set(left.roundToInt(), top.roundToInt(), (left + width).roundToInt(), (top + height).roundToInt())
        k.currentCx = k.rect.centerX().toFloat()
        k.currentCy = k.rect.centerY().toFloat()
        if (label != null) k.currentLabel = label
    }

    private fun offsetKey(k: VirtualKeyboardKey, dx: Int, dy: Int) {
        if (k.rect.isEmpty) return
        k.rect.offset(dx, dy)
        if (k.isArc || k.isTouchScrollPad) {
            k.currentCx += dx
            k.currentCy += dy
        }
    }

    private fun unionRect(bounds: RectF, r: Rect) {
        if (r.isEmpty) return
        if (bounds.isEmpty) {
            bounds.set(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
            return
        }
        if (r.left < bounds.left) bounds.left = r.left.toFloat()
        if (r.top < bounds.top) bounds.top = r.top.toFloat()
        if (r.right > bounds.right) bounds.right = r.right.toFloat()
        if (r.bottom > bounds.bottom) bounds.bottom = r.bottom.toFloat()
    }

    @JvmStatic
    fun findKeyAt(
        host: VirtualKeyboardView,
        x: Float,
        y: Float,
        splitArcMode: Boolean,
        touchScrollEnabled: Boolean
    ): VirtualKeyboardKey? {
        val ix = x.toInt()
        val iy = y.toInt()
        if (splitArcMode) {
            host.mWingKeys.firstOrNull { it.wingBounds.contains(x, y) }?.let { return it }
            return host.mArcKeys.firstOrNull {
                !it.rect.isEmpty && (touchScrollEnabled || !it.isTouchScrollPad) && it.rect.contains(ix, iy)
            }
        }
        return host.keys.firstOrNull { it.rect.contains(ix, iy) }
    }

    @JvmStatic
    fun distanceToRect(r: RectF?, x: Float, y: Float): Float {
        if (r == null || r.isEmpty) return Float.MAX_VALUE
        val dx = maxOf(maxOf(r.left - x, 0f), x - r.right)
        val dy = maxOf(maxOf(r.top - y, 0f), y - r.bottom)
        return hypot(dx.toDouble(), dy.toDouble()).toFloat()
    }

    @JvmStatic
    fun clampHalfOffset(
        current: RectF,
        oldPctX: Float,
        oldPctY: Float,
        pctX: Float,
        pctY: Float,
        w: Int,
        h: Int,
        tmp: RectF,
        keepPx: Int
    ): FloatArray {
        if (current.isEmpty) return floatArrayOf(pctX, pctY)
        tmp.set(current)
        tmp.offset((pctX - oldPctX) * w, (pctY - oldPctY) * h)

        var shiftX = 0f
        var shiftY = 0f
        if (tmp.right < keepPx) shiftX = keepPx - tmp.right
        else if (tmp.left > w - keepPx) shiftX = (w - keepPx) - tmp.left
        if (tmp.bottom < keepPx) shiftY = keepPx - tmp.bottom
        else if (tmp.top > h - keepPx) shiftY = (h - keepPx) - tmp.top

        return floatArrayOf(pctX + shiftX / w, pctY + shiftY / h)
    }
}
