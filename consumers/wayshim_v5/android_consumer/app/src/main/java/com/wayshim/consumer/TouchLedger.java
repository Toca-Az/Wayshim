package com.wayshim.consumer;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Contacts actually forwarded to the desktop, including their last coordinates. */
final class TouchLedger {
    interface Sender {
        void touch(int action, int id, float x, float y);
        void frame();

        default void touchBatch(int[] actions, float[] xs, float[] ys, int[] ids,
                                int count, boolean withFrame) {
            for (int i = 0; i < count; i++) {
                touch(actions[i], ids[i], xs[i], ys[i]);
            }
            if (withFrame) {
                frame();
            }
        }
    }

    static final class BatchBuffer {
        private int[] actions;
        private float[] xs;
        private float[] ys;
        private int[] ids;
        private int count = 0;

        BatchBuffer(int initialCapacity) {
            this.actions = new int[initialCapacity];
            this.xs = new float[initialCapacity];
            this.ys = new float[initialCapacity];
            this.ids = new int[initialCapacity];
        }

        void enqueue(int action, int id, float x, float y) {
            if (count == actions.length) {
                int newCap = actions.length * 2;
                actions = Arrays.copyOf(actions, newCap);
                xs = Arrays.copyOf(xs, newCap);
                ys = Arrays.copyOf(ys, newCap);
                ids = Arrays.copyOf(ids, newCap);
            }
            int i = count++;
            actions[i] = action;
            xs[i] = x;
            ys[i] = y;
            ids[i] = id;
        }

        void flush(Sender sender) {
            if (count == 0) {
                return;
            }
            int n = count;
            count = 0;
            if (sender != null) {
                sender.touchBatch(actions, xs, ys, ids, n, true);
            }
        }
    }

    private final Sender sender;
    private final Map<Integer, float[]> held = new LinkedHashMap<>();
    private final BatchBuffer batch = new BatchBuffer(16);

    TouchLedger(Sender sender) {
        this.sender = sender;
    }

    private void enqueue(int action, int id, float x, float y) {
        batch.enqueue(action, id, x, y);
    }

    void send(int action, int id, float x, float y) {
        float[] previous = held.get(id);
        if (action == 0) {
            if (previous != null) {
                enqueue(1, id, previous[0], previous[1]);
                frame();
            }
            held.put(id, new float[] {x, y});
        } else {
            // A late Android MOVE/UP after a grab or focus change has no DOWN
            // in this stream and must not recreate or release another contact.
            if (previous == null)
                return;
            if (action == 1)
                held.remove(id);
            else {
                previous[0] = x;
                previous[1] = y;
            }
        }
        enqueue(action, id, x, y);
    }

    void frame() {
        batch.flush(sender);
    }

    void releaseAll() {
        for (Map.Entry<Integer, float[]> entry : held.entrySet()) {
            float[] position = entry.getValue();
            enqueue(1, entry.getKey(), position[0], position[1]);
        }
        held.clear();
        frame();
    }
}
