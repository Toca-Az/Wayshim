package com.wayshim.consumer

import android.view.MotionEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HudTouchEventAssemblerTest {
    private class EmittedEvent(
        val downTimeMs: Long,
        val eventTimeMs: Long,
        val action: Int,
        val pointerCount: Int,
        val pointerIds: IntArray,
        val xs: FloatArray,
        val ys: FloatArray
    )

    private class FakeClock : HudTouchEventAssembler.Clock {
        var now = 1000L
        override fun uptimeMillis(): Long = now
    }

    private class RecordingEmitter : HudTouchEventAssembler.EventEmitter {
        val events = ArrayList<EmittedEvent>()
        override fun emit(
            downTimeMs: Long,
            eventTimeMs: Long,
            maskedActionWithIndex: Int,
            pointerCount: Int,
            pointerIds: IntArray,
            xs: FloatArray,
            ys: FloatArray
        ) {
            events.add(EmittedEvent(downTimeMs, eventTimeMs, maskedActionWithIndex, pointerCount, pointerIds, xs, ys))
        }
    }

    @Test
    fun multiTouchSnapshot_retainsLiftedPointerAndResetsCleanly() {
        val clock = FakeClock()
        val emitter = RecordingEmitter()
        val asm = HudTouchEventAssembler(clock, emitter)

        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 10f, 20f, 1, 1L)
        clock.now = 1010L
        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 101, 30f, 40f, 1, 1L)
        clock.now = 1020L
        asm.onHudTouch(HudTouchEventAssembler.ACTION_MOVE, 100, 15f, 25f, 2, 1L)
        clock.now = 1030L
        asm.onHudTouch(HudTouchEventAssembler.ACTION_UP, 100, 16f, 26f, 3, 1L)
        clock.now = 1040L
        asm.onHudTouch(HudTouchEventAssembler.ACTION_UP, 101, 35f, 45f, 2, 1L)

        assertEquals(5, emitter.events.size)
        assertEquals(MotionEvent.ACTION_DOWN, emitter.events[0].action)
        assertEquals(1, emitter.events[0].pointerCount)

        assertEquals(
            MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            emitter.events[1].action
        )
        assertEquals(2, emitter.events[1].pointerCount)
        assertArrayEquals(intArrayOf(100, 101), emitter.events[1].pointerIds)

        assertEquals(MotionEvent.ACTION_MOVE, emitter.events[2].action)
        assertEquals(2, emitter.events[2].pointerCount)

        val ptrUp = emitter.events[3]
        assertEquals(
            MotionEvent.ACTION_POINTER_UP or (0 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            ptrUp.action
        )
        assertEquals(2, ptrUp.pointerCount)
        assertArrayEquals(intArrayOf(100, 101), ptrUp.pointerIds)

        val finalUp = emitter.events[4]
        assertEquals(MotionEvent.ACTION_UP, finalUp.action)
        assertEquals(1, finalUp.pointerCount)
        assertArrayEquals(intArrayOf(101), finalUp.pointerIds)
        assertEquals(0, asm.activeCount)
    }

    @Test
    fun highIndexFirstLift_keepsLowerIndicesValid() {
        val clock = FakeClock()
        val emitter = RecordingEmitter()
        val asm = HudTouchEventAssembler(clock, emitter)

        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 10f, 10f, 1, 1L)
        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 101, 20f, 20f, 1, 1L)
        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 102, 30f, 30f, 1, 1L)
        emitter.events.clear()

        asm.liftPointersHighToLow(intArrayOf(0, 2))
        assertEquals(2, emitter.events.size)
        assertEquals(
            MotionEvent.ACTION_POINTER_UP or (2 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            emitter.events[0].action
        )
        assertEquals(
            MotionEvent.ACTION_POINTER_UP or (0 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            emitter.events[1].action
        )
        assertEquals(1, asm.activeCount)
    }

    @Test
    fun cancelAll_staleGeneration_andSeqGapRecovery() {
        val clock = FakeClock()
        val emitter = RecordingEmitter()
        val asm = HudTouchEventAssembler(clock, emitter)

        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 10f, 20f, 1, 1L)
        asm.onHudCancelAll(1L)
        assertEquals(2L, asm.activeStreamGeneration)
        assertEquals(0, asm.activeCount)
        assertEquals(MotionEvent.ACTION_CANCEL, emitter.events[1].action)

        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 12f, 22f, 1, 1L)
        assertEquals(2, emitter.events.size)

        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 10f, 20f, 1, 2L)
        asm.onHudTouch(HudTouchEventAssembler.ACTION_MOVE, 100, 15f, 25f, 5, 2L)
        assertEquals(4, emitter.events.size)
        assertEquals(MotionEvent.ACTION_CANCEL, emitter.events[3].action)
        assertEquals(0, asm.activeCount)
    }

    @Test
    fun eventTimeMonotonicity_neverMovesBackward() {
        val clock = FakeClock()
        val emitter = RecordingEmitter()
        val asm = HudTouchEventAssembler(clock, emitter)

        clock.now = 2000L
        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 10f, 20f, 1, 1L)
        clock.now = 1500L
        asm.onHudTouch(HudTouchEventAssembler.ACTION_MOVE, 100, 15f, 25f, 2, 1L)

        assertTrue(emitter.events[1].eventTimeMs >= emitter.events[0].eventTimeMs)
        assertEquals(2000L, emitter.events[1].eventTimeMs)
    }
}
