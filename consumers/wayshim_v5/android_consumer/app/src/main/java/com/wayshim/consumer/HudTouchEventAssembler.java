package com.wayshim.consumer;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import java.util.Arrays;

/**
 * Reassembles per-pointer HUD touch events from {@code WayshimRootHost}
 * ({@code binder_cb_thread}) into valid Android {@link MotionEvent} snapshots
 * strictly following Phase 2-A R5.1 Section 6.
 */
final class HudTouchEventAssembler {
    static final int MAX_POINTERS = 16;

    static final int ACTION_DOWN = 0;
    static final int ACTION_UP = 1;
    static final int ACTION_MOVE = 2;
    static final int ACTION_CANCEL = 3;

    interface Clock {
        long uptimeMillis();
    }

    interface EventEmitter {
        void emit(long downTimeMs, long eventTimeMs, int maskedActionWithIndex,
                  int pointerCount, int[] pointerIds, float[] xs, float[] ys);
    }

    private final Clock clock;
    private final EventEmitter emitter;

    private final int[] activeIds = new int[MAX_POINTERS];
    private final float[] activeXs = new float[MAX_POINTERS];
    private final float[] activeYs = new float[MAX_POINTERS];
    private final int[] expectedSeq = new int[MAX_POINTERS];
    private int activeCount = 0;

    private long downTimeMs = 0L;
    private long lastEventTimeMs = 0L;
    private long activeStreamGeneration = 1L;

    private final MotionEvent.PointerProperties[] props =
            new MotionEvent.PointerProperties[MAX_POINTERS];
    private final MotionEvent.PointerCoords[] coords =
            new MotionEvent.PointerCoords[MAX_POINTERS];

    HudTouchEventAssembler(DisplayViewport viewport) {
        this(SystemClock::uptimeMillis, new EventEmitter() {
            private final MotionEvent.PointerProperties[] p = createProps();
            private final MotionEvent.PointerCoords[] c = createCoords();

            @Override
            public void emit(long downTimeMs, long eventTimeMs, int maskedActionWithIndex,
                             int pointerCount, int[] pointerIds, float[] xs, float[] ys) {
                View root = viewport != null ? viewport.getRoot() : null;
                if (root == null || pointerCount <= 0) {
                    return;
                }
                for (int i = 0; i < pointerCount; i++) {
                    p[i].clear();
                    p[i].id = pointerIds[i];
                    p[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
                    c[i].clear();
                    c[i].x = xs[i];
                    c[i].y = ys[i];
                    c[i].pressure = 1.0f;
                    c[i].size = 1.0f;
                }
                MotionEvent ev = MotionEvent.obtain(
                        downTimeMs, eventTimeMs, maskedActionWithIndex,
                        pointerCount, p, c,
                        0, 0, 1.0f, 1.0f, 0, 0,
                        InputDevice.SOURCE_TOUCHSCREEN, 0);
                if (ev != null) {
                    try {
                        root.dispatchTouchEvent(ev);
                    } finally {
                        ev.recycle();
                    }
                }
            }
        });
    }

    HudTouchEventAssembler(Clock clock, EventEmitter emitter) {
        this.clock = clock;
        this.emitter = emitter;
        for (int i = 0; i < MAX_POINTERS; i++) {
            props[i] = new MotionEvent.PointerProperties();
            coords[i] = new MotionEvent.PointerCoords();
        }
    }

    private static MotionEvent.PointerProperties[] createProps() {
        MotionEvent.PointerProperties[] arr = new MotionEvent.PointerProperties[MAX_POINTERS];
        for (int i = 0; i < MAX_POINTERS; i++) {
            arr[i] = new MotionEvent.PointerProperties();
        }
        return arr;
    }

    private static MotionEvent.PointerCoords[] createCoords() {
        MotionEvent.PointerCoords[] arr = new MotionEvent.PointerCoords[MAX_POINTERS];
        for (int i = 0; i < MAX_POINTERS; i++) {
            arr[i] = new MotionEvent.PointerCoords();
        }
        return arr;
    }

    int getActiveCount() {
        return activeCount;
    }

    long getActiveStreamGeneration() {
        return activeStreamGeneration;
    }

    synchronized void onHudTouch(int action, int pointerId, float x, float y,
                                 int pointerSeq, long streamGeneration) {
        if (streamGeneration < activeStreamGeneration) {
            return;
        }
        if (streamGeneration > activeStreamGeneration) {
            if (activeCount > 0) {
                emitCancelLocked();
            }
            activeStreamGeneration = streamGeneration;
        }

        switch (action) {
            case ACTION_DOWN:
                handleDownLocked(pointerId, x, y, pointerSeq);
                break;
            case ACTION_MOVE:
                handleMoveLocked(pointerId, x, y, pointerSeq);
                break;
            case ACTION_UP:
                handleUpLocked(pointerId, x, y, pointerSeq);
                break;
            case ACTION_CANCEL:
                emitCancelLocked();
                break;
            default:
                break;
        }
    }

    synchronized void onHudCancelAll(long cancelGeneration) {
        if (cancelGeneration < activeStreamGeneration) {
            return;
        }
        emitCancelLocked();
        activeStreamGeneration = cancelGeneration + 1L;
    }

    synchronized void cancelAllLocal() {
        emitCancelLocked();
    }

    private void handleDownLocked(int pointerId, float x, float y, int pointerSeq) {
        int existing = findPointerIndexLocked(pointerId);
        if (existing >= 0 || activeCount >= MAX_POINTERS) {
            // Sequence/state anomaly: cancel active gesture and drop malformed DOWN.
            emitCancelLocked();
            return;
        }

        int idx = activeCount;
        activeIds[idx] = pointerId;
        activeXs[idx] = x;
        activeYs[idx] = y;
        expectedSeq[idx] = pointerSeq;
        activeCount++;

        long eventTimeMs = nextMonotonicTimeMs();
        if (activeCount == 1) {
            downTimeMs = eventTimeMs;
            emitSnapshotLocked(MotionEvent.ACTION_DOWN, eventTimeMs);
        } else {
            int action = MotionEvent.ACTION_POINTER_DOWN
                    | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
            emitSnapshotLocked(action, eventTimeMs);
        }
    }

    private void handleMoveLocked(int pointerId, float x, float y, int pointerSeq) {
        int idx = findPointerIndexLocked(pointerId);
        if (idx < 0 || pointerSeq != expectedSeq[idx] + 1) {
            // Orphan MOVE or sequence gap within same streamGeneration.
            emitCancelLocked();
            return;
        }
        activeXs[idx] = x;
        activeYs[idx] = y;
        expectedSeq[idx] = pointerSeq;
        long eventTimeMs = nextMonotonicTimeMs();
        emitSnapshotLocked(MotionEvent.ACTION_MOVE, eventTimeMs);
    }

    private void handleUpLocked(int pointerId, float x, float y, int pointerSeq) {
        int idx = findPointerIndexLocked(pointerId);
        if (idx < 0 || pointerSeq != expectedSeq[idx] + 1) {
            // Orphan UP or sequence gap within same streamGeneration.
            emitCancelLocked();
            return;
        }
        activeXs[idx] = x;
        activeYs[idx] = y;
        expectedSeq[idx] = pointerSeq;

        long eventTimeMs = nextMonotonicTimeMs();
        int action = (activeCount == 1)
                ? MotionEvent.ACTION_UP
                : (MotionEvent.ACTION_POINTER_UP | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT));
        // Keep lifted pointer in the dispatched MotionEvent snapshot; remove after dispatch.
        emitSnapshotLocked(action, eventTimeMs);
        removePointerAtLocked(idx);
        if (activeCount == 0) {
            downTimeMs = 0L;
        }
    }

    /**
     * Lifts multiple pointers in a single batch from highest pointerIndex to lowest
     * so lower dense indices remain valid across consecutive POINTER_UP dispatches.
     */
    synchronized void liftPointersHighToLow(int[] indicesToLift) {
        if (indicesToLift == null || indicesToLift.length == 0 || activeCount == 0) {
            return;
        }
        int[] sorted = Arrays.copyOf(indicesToLift, indicesToLift.length);
        Arrays.sort(sorted);
        for (int i = sorted.length - 1; i >= 0; i--) {
            int idx = sorted[i];
            if (idx < 0 || idx >= activeCount) {
                continue;
            }
            long eventTimeMs = nextMonotonicTimeMs();
            int action = (activeCount == 1)
                    ? MotionEvent.ACTION_UP
                    : (MotionEvent.ACTION_POINTER_UP | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT));
            emitSnapshotLocked(action, eventTimeMs);
            removePointerAtLocked(idx);
        }
        if (activeCount == 0) {
            downTimeMs = 0L;
        }
    }

    private void emitCancelLocked() {
        if (activeCount <= 0) {
            downTimeMs = 0L;
            return;
        }
        long eventTimeMs = nextMonotonicTimeMs();
        emitSnapshotLocked(MotionEvent.ACTION_CANCEL, eventTimeMs);
        activeCount = 0;
        downTimeMs = 0L;
    }

    private void emitSnapshotLocked(int maskedActionWithIndex, long eventTimeMs) {
        if (emitter != null && activeCount > 0) {
            emitter.emit(downTimeMs, eventTimeMs, maskedActionWithIndex,
                    activeCount,
                    Arrays.copyOf(activeIds, activeCount),
                    Arrays.copyOf(activeXs, activeCount),
                    Arrays.copyOf(activeYs, activeCount));
        }
    }

    private int findPointerIndexLocked(int pointerId) {
        for (int i = 0; i < activeCount; i++) {
            if (activeIds[i] == pointerId) {
                return i;
            }
        }
        return -1;
    }

    private void removePointerAtLocked(int idx) {
        for (int i = idx; i < activeCount - 1; i++) {
            activeIds[i] = activeIds[i + 1];
            activeXs[i] = activeXs[i + 1];
            activeYs[i] = activeYs[i + 1];
            expectedSeq[i] = expectedSeq[i + 1];
        }
        activeCount--;
    }

    private long nextMonotonicTimeMs() {
        long now = clock.uptimeMillis();
        if (now < lastEventTimeMs) {
            now = lastEventTimeMs;
        }
        lastEventTimeMs = now;
        return now;
    }
}
