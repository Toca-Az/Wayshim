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
        @JvmField val verticalGuidelines: MutableList<Float> = ArrayList()
        @JvmField val horizontalGuidelines: MutableList<Float> = ArrayList()
    }

    private class SnapCandidate(
        val targetCoord: Float,
        val guideCoord: Float,
        val distance: Float
    )

    private val snapThresholdPx = 6f * density
    private val gapPx = 4f * density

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

        val candidatesX = ArrayList<SnapCandidate>()
        val candidatesY = ArrayList<SnapCandidate>()

        fun addX(target: Float, guide: Float, dist: Float) {
            if (dist < snapThresholdPx) candidatesX.add(SnapCandidate(target, guide, dist))
        }

        fun addY(target: Float, guide: Float, dist: Float) {
            if (dist < snapThresholdPx) candidatesY.add(SnapCandidate(target, guide, dist))
        }

        // Screen alignment targets
        addX(0f, 0f, abs(x))
        addX(screenWidth - w, screenWidth, abs(x + w - screenWidth))
        val screenMidX = screenWidth * 0.5f
        addX(screenMidX - w * 0.5f, screenMidX, abs((x + w * 0.5f) - screenMidX))

        addY(0f, 0f, abs(y))
        addY(effectiveMaxY, effectiveMaxY + h, abs(y - effectiveMaxY))
        val screenMidY = screenHeight * 0.5f
        addY(screenMidY - h * 0.5f, screenMidY, abs((y + h * 0.5f) - screenMidY))

        // Sibling alignment targets
        siblings?.forEach { s ->
            addX(s.left, s.left, abs(x - s.left))
            addX(s.right - w, s.right, abs((x + w) - s.right))
            addX(s.centerX() - w * 0.5f, s.centerX(), abs((x + w * 0.5f) - s.centerX()))
            addX(s.right, s.right, abs(x - s.right))
            addX(s.right + gapPx, s.right, abs(x - (s.right + gapPx)))
            addX(s.left - w, s.left, abs((x + w) - s.left))
            addX(s.left - gapPx - w, s.left, abs((x + w) - (s.left - gapPx)))

            addY(s.top, s.top, abs(y - s.top))
            addY(s.bottom - h, s.bottom, abs((y + h) - s.bottom))
            addY(s.centerY() - h * 0.5f, s.centerY(), abs((y + h * 0.5f) - s.centerY()))
            addY(s.bottom, s.bottom, abs(y - s.bottom))
            addY(s.bottom + gapPx, s.bottom, abs(y - (s.bottom + gapPx)))
            addY(s.top - h, s.top, abs((y + h) - s.top))
            addY(s.top - gapPx - h, s.top, abs((y + h) - (s.top - gapPx)))
        }

        val bestX = candidatesX.minByOrNull { it.distance }
        val bestY = candidatesY.minByOrNull { it.distance }

        val res = SnapResult()
        if (bestX != null) {
            x = bestX.targetCoord
            res.verticalGuidelines.add(bestX.guideCoord)
            res.hasSnapX = true
        }
        if (bestY != null) {
            y = bestY.targetCoord
            res.horizontalGuidelines.add(bestY.guideCoord)
            res.hasSnapY = true
        }

        res.snappedX = x.coerceIn(0f, maxOf(0f, screenWidth - w))
        res.snappedY = y.coerceIn(0f, maxOf(0f, effectiveMaxY))
        return res
    }
}
