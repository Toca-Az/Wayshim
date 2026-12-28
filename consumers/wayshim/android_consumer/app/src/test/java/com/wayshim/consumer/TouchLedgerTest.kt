package com.wayshim.consumer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchLedgerTest {
    private class BatchCall(
        actions: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        ids: IntArray,
        count: Int,
        val withFrame: Boolean
    ) {
        val actions = actions.copyOf(count)
        val xs = xs.copyOf(count)
        val ys = ys.copyOf(count)
        val ids = ids.copyOf(count)
    }

    private class RecordingSender : TouchLedger.Sender {
        val batches = ArrayList<BatchCall>()
        var singleTouchCalls = 0
        var singleFrameCalls = 0

        override fun touch(action: Int, id: Int, x: Float, y: Float) {
            singleTouchCalls++
        }

        override fun frame() {
            singleFrameCalls++
        }

        override fun touchBatch(
            actions: IntArray,
            xs: FloatArray,
            ys: FloatArray,
            ids: IntArray,
            count: Int,
            withFrame: Boolean
        ) {
            batches.add(BatchCall(actions, xs, ys, ids, count, withFrame))
        }
    }

    @Test
    fun multiFingerMove_flushesInSingleBatchWithFrame() {
        val sender = RecordingSender()
        val ledger = TouchLedger(sender)

        ledger.send(0, 1, 10f, 20f)
        ledger.send(0, 2, 30f, 40f)
        ledger.frame()

        ledger.send(2, 1, 15f, 25f)
        ledger.send(2, 2, 35f, 45f)
        ledger.frame()

        assertEquals(0, sender.singleTouchCalls)
        assertEquals(0, sender.singleFrameCalls)
        assertEquals(2, sender.batches.size)

        val moveBatch = sender.batches[1]
        assertTrue(moveBatch.withFrame)
        assertArrayEquals(intArrayOf(2, 2), moveBatch.actions)
        assertArrayEquals(intArrayOf(1, 2), moveBatch.ids)
        assertArrayEquals(floatArrayOf(15f, 35f), moveBatch.xs, 0.001f)
        assertArrayEquals(floatArrayOf(25f, 45f), moveBatch.ys, 0.001f)
    }

    @Test
    fun duplicateDown_flushesSyntheticUpFrameBeforeNewDown() {
        val sender = RecordingSender()
        val ledger = TouchLedger(sender)

        ledger.send(0, 7, 100f, 200f)
        ledger.frame()
        sender.batches.clear()

        ledger.send(0, 7, 300f, 400f)
        ledger.frame()

        assertEquals(2, sender.batches.size)

        val upBatch = sender.batches[0]
        assertTrue(upBatch.withFrame)
        assertArrayEquals(intArrayOf(1), upBatch.actions)
        assertArrayEquals(intArrayOf(7), upBatch.ids)
        assertArrayEquals(floatArrayOf(100f), upBatch.xs, 0.001f)
        assertArrayEquals(floatArrayOf(200f), upBatch.ys, 0.001f)

        val downBatch = sender.batches[1]
        assertTrue(downBatch.withFrame)
        assertArrayEquals(intArrayOf(0), downBatch.actions)
        assertArrayEquals(intArrayOf(7), downBatch.ids)
        assertArrayEquals(floatArrayOf(300f), downBatch.xs, 0.001f)
        assertArrayEquals(floatArrayOf(400f), downBatch.ys, 0.001f)
    }

    @Test
    fun releaseAll_batchesAllHeldContactsInOneFrame() {
        val sender = RecordingSender()
        val ledger = TouchLedger(sender)

        ledger.send(0, 3, 10f, 11f)
        ledger.send(0, 4, 20f, 21f)
        ledger.send(0, 5, 30f, 31f)
        ledger.frame()
        sender.batches.clear()

        ledger.releaseAll()
        assertEquals(1, sender.batches.size)
        val release = sender.batches[0]
        assertTrue(release.withFrame)
        assertArrayEquals(intArrayOf(1, 1, 1), release.actions)
        assertArrayEquals(intArrayOf(3, 4, 5), release.ids)
        assertArrayEquals(floatArrayOf(10f, 20f, 30f), release.xs, 0.001f)
        assertArrayEquals(floatArrayOf(11f, 21f, 31f), release.ys, 0.001f)
    }

    @Test
    fun lateMoveOrUpWithoutDown_emitsNothing() {
        val sender = RecordingSender()
        val ledger = TouchLedger(sender)

        ledger.send(2, 9, 50f, 60f)
        ledger.send(1, 9, 50f, 60f)
        ledger.frame()

        assertEquals(0, sender.batches.size)
        assertEquals(0, sender.singleTouchCalls)
        assertEquals(0, sender.singleFrameCalls)
    }
}
