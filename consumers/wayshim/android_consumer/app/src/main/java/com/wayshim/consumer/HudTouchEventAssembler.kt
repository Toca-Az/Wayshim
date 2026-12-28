package com.wayshim.consumer

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent

/**
 * Reassembles per-pointer HUD touch events from [WayshimRootHost]
 * (`binder_cb_thread`) into valid Android [MotionEvent] snapshots.
 */
internal class HudTouchEventAssembler(
    private val clock: Clock,
    private val emitter: EventEmitter
) {
    fun interface Clock {
        fun uptimeMillis(): Long
    }

    fun interface EventEmitter {
        fun emit(
            downTimeMs: Long,
            eventTimeMs: Long,
            maskedActionWithIndex: Int,
            pointerCount: Int,
            pointerIds: IntArray,
            xs: FloatArray,
            ys: FloatArray
        )
    }

    private val activeIds = IntArray(MAX_POINTERS)
    private val activeXs = FloatArray(MAX_POINTERS)
    private val activeYs = FloatArray(MAX_POINTERS)
    private val expectedSeq = IntArray(MAX_POINTERS)

    var activeCount: Int = 0
        private set
    private var downTimeMs = 0L
    private var lastEventTimeMs = 0L
    var activeStreamGeneration: Long = 1L
        private set

    constructor(viewport: DisplayViewport?) : this(
        Clock { SystemClock.uptimeMillis() },
        object : EventEmitter {
            private val p = Array(MAX_POINTERS) { MotionEvent.PointerProperties() }
            private val c = Array(MAX_POINTERS) { MotionEvent.PointerCoords() }

            override fun emit(
                downTimeMs: Long,
                eventTimeMs: Long,
                maskedActionWithIndex: Int,
                pointerCount: Int,
                pointerIds: IntArray,
                xs: FloatArray,
                ys: FloatArray
            ) {
                val root = viewport?.root ?: return
                if (pointerCount <= 0) return
                for (i in 0 until pointerCount) {
                    p[i].clear()
                    p[i].id = pointerIds[i]
                    p[i].toolType = MotionEvent.TOOL_TYPE_FINGER
                    c[i].clear()
                    c[i].x = xs[i]
                    c[i].y = ys[i]
                    c[i].pressure = 1.0f
                    c[i].size = 1.0f
                }
                val ev = MotionEvent.obtain(
                    downTimeMs, eventTimeMs, maskedActionWithIndex,
                    pointerCount, p, c,
                    0, 0, 1.0f, 1.0f, 0, 0,
                    InputDevice.SOURCE_TOUCHSCREEN, 0
                ) ?: return
                try {
                    root.dispatchTouchEvent(ev)
                } finally {
                    ev.recycle()
                }
            }
        }
    )

    @Synchronized
    fun onHudTouch(
        action: Int,
        pointerId: Int,
        x: Float,
        y: Float,
        pointerSeq: Int,
        streamGeneration: Long
    ) {
        if (streamGeneration < activeStreamGeneration) return
        if (streamGeneration > activeStreamGeneration) {
            if (activeCount > 0) emitCancelLocked()
            activeStreamGeneration = streamGeneration
        }

        when (action) {
            ACTION_DOWN -> handleDownLocked(pointerId, x, y, pointerSeq)
            ACTION_MOVE -> handleMoveLocked(pointerId, x, y, pointerSeq)
            ACTION_UP -> handleUpLocked(pointerId, x, y, pointerSeq)
            ACTION_CANCEL -> emitCancelLocked()
        }
    }

    @Synchronized
    fun onHudCancelAll(cancelGeneration: Long) {
        if (cancelGeneration < activeStreamGeneration) return
        emitCancelLocked()
        activeStreamGeneration = cancelGeneration + 1L
    }

    @Synchronized
    fun cancelAllLocal() {
        emitCancelLocked()
    }

    private fun handleDownLocked(pointerId: Int, x: Float, y: Float, pointerSeq: Int) {
        if (findPointerIndexLocked(pointerId) >= 0 || activeCount >= MAX_POINTERS) {
            emitCancelLocked()
            return
        }
        val idx = activeCount
        activeIds[idx] = pointerId
        activeXs[idx] = x
        activeYs[idx] = y
        expectedSeq[idx] = pointerSeq
        activeCount++

        val eventTimeMs = nextMonotonicTimeMs()
        if (activeCount == 1) {
            downTimeMs = eventTimeMs
            emitSnapshotLocked(MotionEvent.ACTION_DOWN, eventTimeMs)
        } else {
            emitSnapshotLocked(
                MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                eventTimeMs
            )
        }
    }

    private fun handleMoveLocked(pointerId: Int, x: Float, y: Float, pointerSeq: Int) {
        val idx = findPointerIndexLocked(pointerId)
        if (idx < 0 || pointerSeq != expectedSeq[idx] + 1) {
            emitCancelLocked()
            return
        }
        activeXs[idx] = x
        activeYs[idx] = y
        expectedSeq[idx] = pointerSeq
        emitSnapshotLocked(MotionEvent.ACTION_MOVE, nextMonotonicTimeMs())
    }

    private fun handleUpLocked(pointerId: Int, x: Float, y: Float, pointerSeq: Int) {
        val idx = findPointerIndexLocked(pointerId)
        if (idx < 0 || pointerSeq != expectedSeq[idx] + 1) {
            emitCancelLocked()
            return
        }
        activeXs[idx] = x
        activeYs[idx] = y
        expectedSeq[idx] = pointerSeq

        val eventTimeMs = nextMonotonicTimeMs()
        val action = if (activeCount == 1) {
            MotionEvent.ACTION_UP
        } else {
            MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        }
        emitSnapshotLocked(action, eventTimeMs)
        removePointerAtLocked(idx)
        if (activeCount == 0) downTimeMs = 0L
    }

    @Synchronized
    fun liftPointersHighToLow(indicesToLift: IntArray?) {
        if (indicesToLift == null || indicesToLift.isEmpty() || activeCount == 0) return
        val sorted = indicesToLift.copyOf().apply { sort() }
        for (i in sorted.size - 1 downTo 0) {
            val idx = sorted[i]
            if (idx !in 0 until activeCount) continue
            val eventTimeMs = nextMonotonicTimeMs()
            val action = if (activeCount == 1) {
                MotionEvent.ACTION_UP
            } else {
                MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            }
            emitSnapshotLocked(action, eventTimeMs)
            removePointerAtLocked(idx)
        }
        if (activeCount == 0) downTimeMs = 0L
    }

    private fun emitCancelLocked() {
        if (activeCount <= 0) {
            downTimeMs = 0L
            return
        }
        emitSnapshotLocked(MotionEvent.ACTION_CANCEL, nextMonotonicTimeMs())
        activeCount = 0
        downTimeMs = 0L
    }

    private fun emitSnapshotLocked(maskedActionWithIndex: Int, eventTimeMs: Long) {
        if (activeCount > 0) {
            emitter.emit(
                downTimeMs, eventTimeMs, maskedActionWithIndex,
                activeCount,
                activeIds.copyOf(activeCount),
                activeXs.copyOf(activeCount),
                activeYs.copyOf(activeCount)
            )
        }
    }

    private fun findPointerIndexLocked(pointerId: Int): Int {
        for (i in 0 until activeCount) {
            if (activeIds[i] == pointerId) return i
        }
        return -1
    }

    private fun removePointerAtLocked(idx: Int) {
        for (i in idx until activeCount - 1) {
            activeIds[i] = activeIds[i + 1]
            activeXs[i] = activeXs[i + 1]
            activeYs[i] = activeYs[i + 1]
            expectedSeq[i] = expectedSeq[i + 1]
        }
        activeCount--
    }

    private fun nextMonotonicTimeMs(): Long {
        var now = clock.uptimeMillis()
        if (now < lastEventTimeMs) now = lastEventTimeMs
        lastEventTimeMs = now
        return now
    }

    companion object {
        const val MAX_POINTERS = 16
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3
    }
}
