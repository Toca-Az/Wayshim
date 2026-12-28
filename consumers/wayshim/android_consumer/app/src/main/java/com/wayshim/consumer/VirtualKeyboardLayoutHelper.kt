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

        for (k in host.mArcKeys) {
            if (k.isRight) continue
            k.keyHeight = keyH
            k.keyWidth = u
            val (kLeft, kTop) = when (k.ringIndex) {
                2 -> (margin + k.colIndex * (u + gap)) to row0Top
                1 -> (margin + indent + k.colIndex * (u + gap)) to row1Top
                else -> (margin + capsW + gap + k.colIndex * (u + gap)) to row2Top
            }
            k.rect.set(kLeft.roundToInt(), kTop.roundToInt(), (kLeft + u).roundToInt(), (kTop + keyH).roundToInt())
            k.currentCx = k.rect.centerX().toFloat()
            k.currentCy = k.rect.centerY().toFloat()
        }

        host.mCapsKey?.let { k ->
            k.keyHeight = keyH
            k.keyWidth = capsW
            k.rect.set(margin.roundToInt(), row2Top.roundToInt(), (margin + capsW).roundToInt(), row2Bottom.roundToInt())
            k.currentCx = k.rect.centerX().toFloat()
            k.currentCy = k.rect.centerY().toFloat()
            k.currentLabel = when (symbolLayer) {
                1 -> "=\\<"
                2 -> "?123"
                else -> "Caps"
            }
        }

        host.mSymbolToggleKey?.let { k ->
            k.keyHeight = keyH
            k.keyWidth = capsW
            k.rect.set(margin.roundToInt(), row3Top.roundToInt(), (margin + capsW).roundToInt(), row3Bottom.roundToInt())
            k.currentLabel = if (symbolLayer == 0) "?123" else "ABC"
        }

        val commaLeft = margin + capsW + gap
        host.mCommaKey?.let { k ->
            k.keyHeight = keyH
            k.keyWidth = u
            k.rect.set(commaLeft.roundToInt(), row3Top.roundToInt(), (commaLeft + u).roundToInt(), row3Bottom.roundToInt())
            k.currentLabel = ","
        }

        val spaceLeft = commaLeft + u + gap
        val spaceW = maxOf(76f * density, 2.0f * u)
        host.mLeftSpaceKey?.let { k ->
            k.keyHeight = keyH
            k.keyWidth = spaceW
            k.rect.set(spaceLeft.roundToInt(), row3Top.roundToInt(), (spaceLeft + spaceW).roundToInt(), row3Bottom.roundToInt())
            k.currentLabel = ""
        }

        val minusLeft = spaceLeft + spaceW + gap
        host.mMinusKey?.let { k ->
            k.keyHeight = keyH
            k.keyWidth = u
            k.rect.set(minusLeft.roundToInt(), row3Top.roundToInt(), (minusLeft + u).roundToInt(), row3Bottom.roundToInt())
            k.currentLabel = "-"
        }

        for (k in host.mArcKeys) {
            if (!k.isRight) continue
            k.keyHeight = keyH
            k.keyWidth = u
            val (kRight, kTop) = when (k.ringIndex) {
                2 -> (rightMargin - (k.ringTotalKeys - 1 - k.colIndex) * (u + gap)) to row0Top
                1 -> ((rightMargin - indent) - (k.ringTotalKeys - 1 - k.colIndex) * (u + gap)) to row1Top
                else -> ((rightMargin - bkspW - gap) - (k.ringTotalKeys - 1 - k.colIndex) * (u + gap)) to row2Top
            }
            val kLeft = kRight - u
            k.rect.set(kLeft.roundToInt(), kTop.roundToInt(), kRight.roundToInt(), (kTop + keyH).roundToInt())
            k.currentCx = k.rect.centerX().toFloat()
            k.currentCy = k.rect.centerY().toFloat()
        }

        host.mBkspKey?.let { k ->
            k.keyHeight = keyH
            k.keyWidth = bkspW
            k.rect.set((rightMargin - bkspW).roundToInt(), row2Top.roundToInt(), rightMargin.roundToInt(), row2Bottom.roundToInt())
            k.currentCx = k.rect.centerX().toFloat()
            k.currentCy = k.rect.centerY().toFloat()
        }

        host.mEnterKey?.let { k ->
            k.keyHeight = keyH
            k.keyWidth = enterW
            k.rect.set((rightMargin - enterW).roundToInt(), row3Top.roundToInt(), rightMargin.roundToInt(), row3Bottom.roundToInt())
            k.currentCx = k.rect.centerX().toFloat()
            k.currentCy = k.rect.centerY().toFloat()
        }

        val periodRight = rightMargin - enterW - gap
        host.mPeriodKey?.let { k ->
            k.keyHeight = keyH
            k.keyWidth = u
            k.rect.set((periodRight - u).roundToInt(), row3Top.roundToInt(), periodRight.roundToInt(), row3Bottom.roundToInt())
            k.currentLabel = "."
        }

        val spaceRRight = periodRight - u - gap
        host.mRightSpaceKey?.let { k ->
            k.keyHeight = keyH
            k.keyWidth = spaceW
            k.rect.set((spaceRRight - spaceW).roundToInt(), row3Top.roundToInt(), spaceRRight.roundToInt(), row3Bottom.roundToInt())
            k.currentLabel = ""
        }

        val disW = 52f * density
        val disRight = spaceRRight - spaceW - gap
        host.mCornerDismissKey?.let { k ->
            k.keyHeight = keyH
            k.keyWidth = disW
            k.rect.set((disRight - disW).roundToInt(), row3Top.roundToInt(), disRight.roundToInt(), row3Bottom.roundToInt())
        }

        host.mTouchScrollPadKey?.let { k ->
            if (touchScrollEnabled) {
                k.keyHeight = 2 * keyH + gap
                k.keyWidth = u
                k.isRight = !rh
                if (rh) {
                    val fRight = margin + indent + 3 * (u + gap) + u
                    val padLeft = fRight + gap
                    k.rect.set(padLeft.roundToInt(), row1Top.roundToInt(), (padLeft + u).roundToInt(), row2Bottom.roundToInt())
                } else {
                    val hLeft = (rightMargin - indent) - 3 * (u + gap) - u
                    val padRight = hLeft - gap
                    k.rect.set((padRight - u).roundToInt(), row1Top.roundToInt(), padRight.roundToInt(), row2Bottom.roundToInt())
                }
                k.currentCx = k.rect.centerX().toFloat()
                k.currentCy = k.rect.centerY().toFloat()
            } else {
                k.rect.set(0, 0, 0, 0)
                k.currentCx = -1000f
                k.currentCy = -1000f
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
            if (k.isRight != right) continue
            offsetKey(host, k, idx, idy)
            unionRect(bounds, k.rect)
        }
        for (k in host.mWingKeys) {
            if (k.isRight != right) continue
            k.wingBounds.offset(dx, dy)
            if (!k.wingBounds.isEmpty) {
                if (bounds.isEmpty) bounds.set(k.wingBounds) else bounds.union(k.wingBounds)
            }
        }
        val halfKeys = if (right) {
            listOf(host.mBkspKey, host.mEnterKey, host.mPeriodKey, host.mRightSpaceKey, host.mCornerDismissKey)
        } else {
            listOf(host.mCapsKey, host.mSymbolToggleKey, host.mCommaKey, host.mLeftSpaceKey, host.mMinusKey)
        }
        halfKeys.forEach { addHalfKey(host, bounds, it, idx, idy) }
        if (host.mTouchScrollPadKey?.isRight == right) {
            addHalfKey(host, bounds, host.mTouchScrollPadKey, idx, idy)
        }
        if (!bounds.isEmpty) {
            val pad = (6f * density).roundToInt().toFloat()
            bounds.inset(-pad, -pad)
        }
    }

    private fun addHalfKey(
        host: VirtualKeyboardView,
        bounds: RectF,
        k: VirtualKeyboardKey?,
        dx: Int,
        dy: Int
    ) {
        if (k == null || k.rect.isEmpty) return
        offsetKey(host, k, dx, dy)
        unionRect(bounds, k.rect)
    }

    private fun offsetKey(host: VirtualKeyboardView, k: VirtualKeyboardKey, dx: Int, dy: Int) {
        if (k.rect.isEmpty) return
        k.rect.offset(dx, dy)
        if (k.isArc || k === host.mTouchScrollPadKey) {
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
            if (touchScrollEnabled && host.mTouchScrollPadKey?.rect?.contains(ix, iy) == true) {
                return host.mTouchScrollPadKey
            }
            val specials = listOf(
                host.mCapsKey, host.mBkspKey, host.mEnterKey,
                host.mLeftSpaceKey, host.mRightSpaceKey, host.mCommaKey,
                host.mMinusKey, host.mPeriodKey, host.mSymbolToggleKey, host.mCornerDismissKey
            )
            specials.firstOrNull { it != null && it.rect.contains(ix, iy) }?.let { return it }
            host.mWingKeys.firstOrNull { it.wingBounds.contains(x, y) }?.let { return it }
            return host.mArcKeys.firstOrNull { it.rect.contains(ix, iy) }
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
