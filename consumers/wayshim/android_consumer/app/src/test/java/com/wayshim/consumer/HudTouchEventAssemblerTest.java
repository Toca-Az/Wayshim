package com.wayshim.consumer;

import android.view.MotionEvent;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class HudTouchEventAssemblerTest {
    private static final class EmittedEvent {
        final long downTimeMs;
        final long eventTimeMs;
        final int action;
        final int pointerCount;
        final int[] pointerIds;
        final float[] xs;
        final float[] ys;

        EmittedEvent(long downTimeMs, long eventTimeMs, int action,
                     int pointerCount, int[] pointerIds, float[] xs, float[] ys) {
            this.downTimeMs = downTimeMs;
            this.eventTimeMs = eventTimeMs;
            this.action = action;
            this.pointerCount = pointerCount;
            this.pointerIds = pointerIds;
            this.xs = xs;
            this.ys = ys;
        }
    }

    private static final class FakeClock implements HudTouchEventAssembler.Clock {
        long now = 1000L;

        @Override
        public long uptimeMillis() {
            return now;
        }
    }

    private static final class RecordingEmitter implements HudTouchEventAssembler.EventEmitter {
        final List<EmittedEvent> events = new ArrayList<>();

        @Override
        public void emit(long downTimeMs, long eventTimeMs, int maskedActionWithIndex,
                         int pointerCount, int[] pointerIds, float[] xs, float[] ys) {
            events.add(new EmittedEvent(downTimeMs, eventTimeMs, maskedActionWithIndex,
                    pointerCount, pointerIds, xs, ys));
        }
    }

    @Test
    public void multiTouchSnapshot_retainsLiftedPointerAndResetsCleanly() {
        FakeClock clock = new FakeClock();
        RecordingEmitter emitter = new RecordingEmitter();
        HudTouchEventAssembler asm = new HudTouchEventAssembler(clock, emitter);

        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 10f, 20f, 1, 1L);
        clock.now = 1010L;
        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 101, 30f, 40f, 1, 1L);
        clock.now = 1020L;
        asm.onHudTouch(HudTouchEventAssembler.ACTION_MOVE, 100, 15f, 25f, 2, 1L);
        clock.now = 1030L;
        asm.onHudTouch(HudTouchEventAssembler.ACTION_UP, 100, 16f, 26f, 3, 1L);
        clock.now = 1040L;
        asm.onHudTouch(HudTouchEventAssembler.ACTION_UP, 101, 35f, 45f, 2, 1L);

        assertEquals(5, emitter.events.size());
        assertEquals(MotionEvent.ACTION_DOWN, emitter.events.get(0).action);
        assertEquals(1, emitter.events.get(0).pointerCount);

        assertEquals(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                emitter.events.get(1).action);
        assertEquals(2, emitter.events.get(1).pointerCount);
        assertArrayEquals(new int[]{100, 101}, emitter.events.get(1).pointerIds);

        assertEquals(MotionEvent.ACTION_MOVE, emitter.events.get(2).action);
        assertEquals(2, emitter.events.get(2).pointerCount);

        // POINTER_UP retains lifted pointer in the dispatched snapshot
        EmittedEvent ptrUp = emitter.events.get(3);
        assertEquals(MotionEvent.ACTION_POINTER_UP | (0 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                ptrUp.action);
        assertEquals(2, ptrUp.pointerCount);
        assertArrayEquals(new int[]{100, 101}, ptrUp.pointerIds);

        EmittedEvent finalUp = emitter.events.get(4);
        assertEquals(MotionEvent.ACTION_UP, finalUp.action);
        assertEquals(1, finalUp.pointerCount);
        assertArrayEquals(new int[]{101}, finalUp.pointerIds);
        assertEquals(0, asm.getActiveCount());
    }

    @Test
    public void highIndexFirstLift_keepsLowerIndicesValid() {
        FakeClock clock = new FakeClock();
        RecordingEmitter emitter = new RecordingEmitter();
        HudTouchEventAssembler asm = new HudTouchEventAssembler(clock, emitter);

        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 10f, 10f, 1, 1L);
        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 101, 20f, 20f, 1, 1L);
        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 102, 30f, 30f, 1, 1L);
        emitter.events.clear();

        asm.liftPointersHighToLow(new int[]{0, 2});
        assertEquals(2, emitter.events.size());
        assertEquals(MotionEvent.ACTION_POINTER_UP | (2 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                emitter.events.get(0).action);
        assertEquals(MotionEvent.ACTION_POINTER_UP | (0 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                emitter.events.get(1).action);
        assertEquals(1, asm.getActiveCount());
    }

    @Test
    public void cancelAll_staleGeneration_andSeqGapRecovery() {
        FakeClock clock = new FakeClock();
        RecordingEmitter emitter = new RecordingEmitter();
        HudTouchEventAssembler asm = new HudTouchEventAssembler(clock, emitter);

        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 10f, 20f, 1, 1L);
        asm.onHudCancelAll(1L);
        assertEquals(2L, asm.getActiveStreamGeneration());
        assertEquals(0, asm.getActiveCount());
        assertEquals(MotionEvent.ACTION_CANCEL, emitter.events.get(1).action);

        // Stale streamGeneration < 2 is ignored
        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 12f, 22f, 1, 1L);
        assertEquals(2, emitter.events.size());

        // Sequence gap on same generation triggers ACTION_CANCEL and resets activeCount
        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 10f, 20f, 1, 2L);
        asm.onHudTouch(HudTouchEventAssembler.ACTION_MOVE, 100, 15f, 25f, 5, 2L);
        assertEquals(4, emitter.events.size());
        assertEquals(MotionEvent.ACTION_CANCEL, emitter.events.get(3).action);
        assertEquals(0, asm.getActiveCount());
    }

    @Test
    public void eventTimeMonotonicity_neverMovesBackward() {
        FakeClock clock = new FakeClock();
        RecordingEmitter emitter = new RecordingEmitter();
        HudTouchEventAssembler asm = new HudTouchEventAssembler(clock, emitter);

        clock.now = 2000L;
        asm.onHudTouch(HudTouchEventAssembler.ACTION_DOWN, 100, 10f, 20f, 1, 1L);
        clock.now = 1500L; // clock skew backward
        asm.onHudTouch(HudTouchEventAssembler.ACTION_MOVE, 100, 15f, 25f, 2, 1L);

        assertTrue(emitter.events.get(1).eventTimeMs >= emitter.events.get(0).eventTimeMs);
        assertEquals(2000L, emitter.events.get(1).eventTimeMs);
    }
}
