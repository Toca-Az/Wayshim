package com.wayshim.consumer.hud

import android.graphics.RectF
import kotlin.math.abs

/**
 * Magnetic snapping engine for HUD widget positioning against screen bounds and sibling widgets.
 */
class SnapGeometryEngine(density: Float) {
    class SnapResult {
        @JvmField var snappedX: Float = 0f
        @JvmField var snappedY: Float = 0f
        @JvmField var hasSnapX: Boolean = false
        @JvmField var hasSnapY: Boolean = false
        @JvmField val verticalGuidelines: MutableList<Float> = ArrayList(1)
        @JvmField val horizontalGuidelines: MutableList<Float> = ArrayList(1)
    }

    private val snapThresholdPx = 6f * density
    private val gapPx = 4f * density
    private val result = SnapResult()

    fun computeSnap(
        candidate: RectF,
        siblings: List<RectF>?,
        screenWidth: Float,
        screenHeight: Float,
        dockTopBoundary: Float
    ): SnapResult {
        var x = candidate.left
        var y = candidate.top
        val w = candidate.width()
        val h = candidate.height()
        val effectiveMaxY = if (dockTopBoundary > 0) dockTopBoundary - h else screenHeight - h

        var bestXDist = snapThresholdPx
        var bestXTarget = 0f
        var bestXGuide = 0f
        var hasBestX = false

        var bestYDist = snapThresholdPx
        var bestYTarget = 0f
        var bestYGuide = 0f
        var hasBestY = false

        fun tryX(target: Float, guide: Float, dist: Float) {
            if (dist < bestXDist) {
                bestXDist = dist
                bestXTarget = target
                bestXGuide = guide
                hasBestX = true
            }
        }

        fun tryY(target: Float, guide: Float, dist: Float) {
            if (dist < bestYDist) {
                bestYDist = dist
                bestYTarget = target
                bestYGuide = guide
                hasBestY = true
            }
        }

        tryX(0f, 0f, abs(x))
        tryX(screenWidth - w, screenWidth, abs(x + w - screenWidth))
        val screenMidX = screenWidth * 0.5f
        tryX(screenMidX - w * 0.5f, screenMidX, abs((x + w * 0.5f) - screenMidX))

        tryY(0f, 0f, abs(y))
        tryY(effectiveMaxY, effectiveMaxY + h, abs(y - effectiveMaxY))
        val screenMidY = screenHeight * 0.5f
        tryY(screenMidY - h * 0.5f, screenMidY, abs((y + h * 0.5f) - screenMidY))

        if (siblings != null) {
            for (i in 0 until siblings.size) {
                val s = siblings[i]
                val sCx = s.centerX()
                val sCy = s.centerY()
                tryX(s.left, s.left, abs(x - s.left))
                tryX(s.right - w, s.right, abs((x + w) - s.right))
                tryX(sCx - w * 0.5f, sCx, abs((x + w * 0.5f) - sCx))
                tryX(s.right, s.right, abs(x - s.right))
                tryX(s.right + gapPx, s.right, abs(x - (s.right + gapPx)))
                tryX(s.left - w, s.left, abs((x + w) - s.left))
                tryX(s.left - gapPx - w, s.left, abs((x + w) - (s.left - gapPx)))

                tryY(s.top, s.top, abs(y - s.top))
                tryY(s.bottom - h, s.bottom, abs((y + h) - s.bottom))
                tryY(sCy - h * 0.5f, sCy, abs((y + h * 0.5f) - sCy))
                tryY(s.bottom, s.bottom, abs(y - s.bottom))
                tryY(s.bottom + gapPx, s.bottom, abs(y - (s.bottom + gapPx)))
                tryY(s.top - h, s.top, abs((y + h) - s.top))
                tryY(s.top - gapPx - h, s.top, abs((y + h) - (s.top - gapPx)))
            }
        }

        val res = result
        res.verticalGuidelines.clear()
        res.horizontalGuidelines.clear()
        res.hasSnapX = hasBestX
        res.hasSnapY = hasBestY
        if (hasBestX) {
            x = bestXTarget
            res.verticalGuidelines.add(bestXGuide)
        }
        if (hasBestY) {
            y = bestYTarget
            res.horizontalGuidelines.add(bestYGuide)
        }

        res.snappedX = x.coerceIn(0f, maxOf(0f, screenWidth - w))
        res.snappedY = y.coerceIn(0f, maxOf(0f, effectiveMaxY))
        return res
    }
}
