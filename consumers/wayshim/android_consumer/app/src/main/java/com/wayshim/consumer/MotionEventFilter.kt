package com.wayshim.consumer

import android.view.MotionEvent

/**
 * Shared helper for splitting a [MotionEvent] into a subset of its
 * pointers while rewriting masked actions and preserving optional history.
 */
internal object MotionEventFilter {
    fun interface PointerPredicate {
        fun test(event: MotionEvent, pointerIndex: Int): Boolean
    }

    @JvmStatic
    fun filterPointers(
        source: MotionEvent,
        keepPredicate: PointerPredicate,
        preserveHistory: Boolean,
        buttonStateMask: Int
    ): MotionEvent? {
        val pointerCount = source.pointerCount
        val keep = IntArray(pointerCount)
        var count = 0
        for (i in 0 until pointerCount) {
            if (keepPredicate.test(source, i)) keep[count++] = i
        }
        if (count == 0) return null

        val action = source.actionMasked
        val sourceIndex = source.actionIndex
        val newActionIndex = (0 until count).firstOrNull { keep[it] == sourceIndex } ?: -1

        val filteredAction = when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> when {
                newActionIndex < 0 -> MotionEvent.ACTION_MOVE
                newActionIndex == 0 && count == 1 -> MotionEvent.ACTION_DOWN
                else -> MotionEvent.ACTION_POINTER_DOWN or (newActionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> when {
                newActionIndex < 0 -> MotionEvent.ACTION_MOVE
                count == 1 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_POINTER_UP or (newActionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            }
            MotionEvent.ACTION_MOVE -> MotionEvent.ACTION_MOVE
            MotionEvent.ACTION_CANCEL -> MotionEvent.ACTION_CANCEL
            MotionEvent.ACTION_HOVER_ENTER,
            MotionEvent.ACTION_HOVER_MOVE,
            MotionEvent.ACTION_HOVER_EXIT,
            MotionEvent.ACTION_SCROLL -> action
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                val maskedButton = (source.actionButton and buttonStateMask) == 0
                if (maskedButton) MotionEvent.ACTION_MOVE else action
            }
            else -> return null
        }

        val properties = Array(count) { i ->
            MotionEvent.PointerProperties().also { source.getPointerProperties(keep[i], it) }
        }
        val coordinates = Array(count) { MotionEvent.PointerCoords() }

        val historyCount = if (preserveHistory) source.historySize else 0
        val hasHistory = historyCount > 0
        val firstTime = if (hasHistory) source.getHistoricalEventTime(0) else source.eventTime
        for (i in 0 until count) {
            if (hasHistory) source.getHistoricalPointerCoords(keep[i], 0, coordinates[i])
            else source.getPointerCoords(keep[i], coordinates[i])
        }

        val result = MotionEvent.obtain(
            source.downTime, firstTime,
            if (hasHistory) MotionEvent.ACTION_MOVE else filteredAction, count,
            properties, coordinates, source.metaState,
            source.buttonState and buttonStateMask,
            source.xPrecision, source.yPrecision, source.deviceId,
            source.edgeFlags, source.source, source.flags
        )
        if (hasHistory) {
            for (history in 1 until historyCount) {
                for (i in 0 until count) {
                    source.getHistoricalPointerCoords(keep[i], history, coordinates[i])
                }
                result.addBatch(source.getHistoricalEventTime(history), coordinates, source.metaState)
            }
            for (i in 0 until count) source.getPointerCoords(keep[i], coordinates[i])
            result.addBatch(source.eventTime, coordinates, source.metaState)
            result.action = filteredAction
        }
        return result
    }

    /** Effective button bitmask, correcting PRESS/RELEASE actions against getButtonState. */
    @JvmStatic
    fun effectiveButtonState(event: MotionEvent): Int {
        var buttonState = event.buttonState
        when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS -> buttonState = buttonState or event.actionButton
            MotionEvent.ACTION_BUTTON_RELEASE -> buttonState = buttonState and event.actionButton.inv()
        }
        return buttonState
    }
}
