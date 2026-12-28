package com.wayshim.consumer

/** Contacts actually forwarded to the desktop, including their last coordinates. */
internal class TouchLedger(private val sender: Sender) {
    interface Sender {
        fun touch(action: Int, id: Int, x: Float, y: Float)
        fun frame()

        fun touchBatch(
            actions: IntArray,
            xs: FloatArray,
            ys: FloatArray,
            ids: IntArray,
            count: Int,
            withFrame: Boolean
        ) {
            for (i in 0 until count) {
                touch(actions[i], ids[i], xs[i], ys[i])
            }
            if (withFrame) frame()
        }
    }

    internal class BatchBuffer(initialCapacity: Int) {
        private var actions = IntArray(initialCapacity)
        private var xs = FloatArray(initialCapacity)
        private var ys = FloatArray(initialCapacity)
        private var ids = IntArray(initialCapacity)
        private var count = 0

        fun enqueue(action: Int, id: Int, x: Float, y: Float) {
            if (count == actions.size) {
                val newCap = actions.size * 2
                actions = actions.copyOf(newCap)
                xs = xs.copyOf(newCap)
                ys = ys.copyOf(newCap)
                ids = ids.copyOf(newCap)
            }
            val i = count++
            actions[i] = action
            xs[i] = x
            ys[i] = y
            ids[i] = id
        }

        fun flush(sender: Sender) {
            if (count == 0) return
            val n = count
            count = 0
            sender.touchBatch(actions, xs, ys, ids, n, true)
        }
    }

    private val held = LinkedHashMap<Int, FloatArray>()
    private val batch = BatchBuffer(16)

    fun send(action: Int, id: Int, x: Float, y: Float) {
        val previous = held[id]
        if (action == 0) {
            if (previous != null) {
                batch.enqueue(1, id, previous[0], previous[1])
                frame()
            }
            held[id] = floatArrayOf(x, y)
        } else {
            // A late Android MOVE/UP after a grab or focus change has no DOWN
            // in this stream and must not recreate or release another contact.
            if (previous == null) return
            if (action == 1) {
                held.remove(id)
            } else {
                previous[0] = x
                previous[1] = y
            }
        }
        batch.enqueue(action, id, x, y)
    }

    fun frame() {
        batch.flush(sender)
    }

    fun releaseAll() {
        for ((id, position) in held) {
            batch.enqueue(1, id, position[0], position[1])
        }
        held.clear()
        frame()
    }
}
