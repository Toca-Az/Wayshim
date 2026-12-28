package com.wayshim.consumer

import android.content.SharedPreferences
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class WayshimHostBridgeTest {
    @Test
    fun chunkAssembler_reassemblesMultiChunkPayload() {
        val assembler = WayshimHostBridge.ChunkAssembler()
        val expected = ByteArray(600 * 1024) { i -> (i * 31).toByte() }

        val chunkSize = WayshimHostBridge.CLIP_CHUNK_THRESHOLD
        var assembled: ByteArray? = null
        var offset = 0
        while (offset < expected.size) {
            val len = minOf(chunkSize, expected.size - offset)
            val slice = expected.copyOfRange(offset, offset + len)
            assembled = assembler.accept(42L, expected.size, offset, slice)
            if (offset + len < expected.size) {
                assertNull(assembled)
            }
            offset += chunkSize
        }
        assertArrayEquals(expected, assembled)
    }

    @Test
    fun chunkAssembler_rejectsOversizedOrOutOfBoundsChunks() {
        val assembler = WayshimHostBridge.ChunkAssembler()
        assertEquals(4 * 1024 * 1024, WayshimHostBridge.MAX_CLIPBOARD_BYTES)
        assertNull(assembler.accept(1L, WayshimHostBridge.MAX_CLIPBOARD_BYTES + 1, 0, byteArrayOf(1)))
        assertNull(assembler.accept(2L, 10, -1, byteArrayOf(1)))
        assertNull(assembler.accept(3L, 10, 8, byteArrayOf(1, 2, 3)))
        assertNull(assembler.accept(4L, 10, 0, null))
        assertNull(assembler.accept(5L, 10, Int.MAX_VALUE, byteArrayOf(1, 2, 3, 4)))
        assertNull(assembler.accept(6L, 10, 0, ByteArray(0)))
    }

    @Test
    fun chunkAssembler_rejectsDuplicateOrOverlappingChunks() {
        val assembler = WayshimHostBridge.ChunkAssembler()
        assertNull(assembler.accept(10L, 10, 0, byteArrayOf(1, 2, 3, 4, 5)))
        assertNull(assembler.accept(10L, 10, 0, byteArrayOf(1, 2, 3, 4, 5)))
        assertEquals(0, assembler.pendingCount())

        assertNull(assembler.accept(11L, 10, 0, byteArrayOf(1, 2, 3, 4, 5, 6)))
        assertNull(assembler.accept(11L, 10, 5, byteArrayOf(7, 8, 9, 10)))
        assertEquals(0, assembler.pendingCount())
    }

    @Test
    fun chunkAssembler_capsPendingTransfers() {
        val assembler = WayshimHostBridge.ChunkAssembler()
        for (id in 1L..WayshimHostBridge.ChunkAssembler.MAX_PENDING_TRANSFERS + 2L) {
            assertNull(assembler.accept(id, 10, 0, byteArrayOf(1, 2)))
        }
        assertEquals(WayshimHostBridge.ChunkAssembler.MAX_PENDING_TRANSFERS, assembler.pendingCount())
    }

    @Test
    fun chunkAssembler_clearDropsPendingTransfers() {
        val assembler = WayshimHostBridge.ChunkAssembler()
        assertNull(assembler.accept(7L, 10, 0, byteArrayOf(1, 2, 3, 4)))
        assembler.clear()
        assertNull(assembler.accept(7L, 10, 4, byteArrayOf(5, 6, 7, 8, 9, 10)))
    }

    @Test
    fun hostClient_generationIsolatesSessionIds() {
        val gen1 = WayshimHostClient.getTargets(1L, 1L)
        val gen2 = WayshimHostClient.getTargets(2L, 1L)
        assertNotNull(gen1)
        assertNotNull(gen2)
        WayshimHostClient.removeTargets(1L, 1L)
        assertNull(WayshimHostClient.findTargets(1L, 1L))
        assertSame(gen2, WayshimHostClient.findTargets(2L, 1L))
        WayshimHostClient.clearGenerationTargets(2L)
        assertNull(WayshimHostClient.findTargets(2L, 1L))
    }

    @Test
    fun touchBatchChunking_splitsAboveLimitAndSetsFrameOnlyOnLast() {
        for (total in intArrayOf(0, 1, 64, 65, 130)) {
            val chunks = ArrayList<IntArray>()
            WayshimHostBridge.forEachTouchBatchChunk(total, true) { offset, len, withFrame ->
                chunks.add(intArrayOf(offset, len, if (withFrame) 1 else 0))
            }
            if (total == 0) {
                assertEquals(0, chunks.size)
                continue
            }
            val expectedChunks = (total + WayshimHostBridge.MAX_TOUCH_BATCH - 1) / WayshimHostBridge.MAX_TOUCH_BATCH
            assertEquals("total=$total", expectedChunks, chunks.size)
            var seen = 0
            for (i in chunks.indices) {
                val c = chunks[i]
                assertEquals(seen, c[0])
                assertTrue(c[1] in 1..WayshimHostBridge.MAX_TOUCH_BATCH)
                val isLast = i == chunks.size - 1
                assertEquals(if (isLast) 1 else 0, c[2])
                seen += c[1]
            }
            assertEquals(total, seen)
        }

        val noFrameFlags = ArrayList<Int>()
        WayshimHostBridge.forEachTouchBatchChunk(130, false) { _, _, withFrame ->
            noFrameFlags.add(if (withFrame) 1 else 0)
        }
        assertEquals(listOf(0, 0, 0), noFrameFlags)
    }

    @Test
    fun hostRecoveryPolicy_backoffAndWindowReset() {
        val policy = HostRecoveryPolicy()
        assertFalse(policy.hasExceededMaxDeaths())
        assertEquals(0, policy.consecutiveDeaths())

        assertEquals(1_000L, policy.recordHostDeath(1_000L))
        assertEquals(1, policy.consecutiveDeaths())
        assertFalse(policy.hasExceededMaxDeaths())

        assertEquals(2_000L, policy.recordHostDeath(5_000L))
        assertEquals(2, policy.consecutiveDeaths())
        assertFalse(policy.hasExceededMaxDeaths())

        assertEquals(4_000L, policy.recordHostDeath(10_000L))
        assertEquals(3, policy.consecutiveDeaths())
        assertTrue(policy.hasExceededMaxDeaths())

        assertEquals(1_000L, policy.recordHostDeath(10_000L + HostRecoveryPolicy.CRASH_WINDOW_MS + 1L))
        assertEquals(1, policy.consecutiveDeaths())
        assertFalse(policy.hasExceededMaxDeaths())

        policy.reset()
        assertEquals(0, policy.consecutiveDeaths())
        assertFalse(policy.hasExceededMaxDeaths())
    }

    @Test
    fun transactionCodes_includeDistinctResetInputState() {
        val codes = intArrayOf(
            WayshimHostBridge.TX_PING,
            WayshimHostBridge.TX_CREATE,
            WayshimHostBridge.TX_DESTROY,
            WayshimHostBridge.TX_CONFIGURE,
            WayshimHostBridge.TX_START,
            WayshimHostBridge.TX_STOP,
            WayshimHostBridge.TX_DETACH_SURFACE,
            WayshimHostBridge.TX_HAS_ACTIVITY_TARGET,
            WayshimHostBridge.TX_DISCONNECT_CLIENT,
            WayshimHostBridge.TX_GET_CLIENT_PID,
            WayshimHostBridge.TX_SET_FOCUSED,
            WayshimHostBridge.TX_SET_CUSTOM_RES,
            WayshimHostBridge.TX_SET_DISPLAY_SCALE,
            WayshimHostBridge.TX_SET_SCREEN_SIZE,
            WayshimHostBridge.TX_SEND_TOUCH,
            WayshimHostBridge.TX_SEND_TOUCH_FRAME,
            WayshimHostBridge.TX_SEND_KEY,
            WayshimHostBridge.TX_SEND_MOUSE_MOTION,
            WayshimHostBridge.TX_SEND_MOUSE_BUTTON,
            WayshimHostBridge.TX_SEND_MOUSE_SCROLL,
            WayshimHostBridge.TX_SEND_TABLET_SAMPLE,
            WayshimHostBridge.TX_SET_REFRESH_RATE,
            WayshimHostBridge.TX_SEND_CLIPBOARD,
            WayshimHostBridge.TX_SEND_TEXT_INPUT,
            WayshimHostBridge.TX_SET_MIC_ENABLED,
            WayshimHostBridge.TX_SET_AUDIO_LATENCY,
            WayshimHostBridge.TX_SET_AUDIO_KEEPALIVE,
            WayshimHostBridge.TX_SEND_CLIPBOARD_CHUNK,
            WayshimHostBridge.TX_SEND_TOUCH_BATCH,
            WayshimHostBridge.TX_RESET_INPUT_STATE,
            WayshimHostBridge.TX_SET_INPUT_TARGET,
            WayshimHostBridge.TX_SYNC_HUD_LAYOUT,
            WayshimHostBridge.TX_UPDATE_INPUT_PREFS,
            WayshimHostBridge.TX_PIPELINE_START,
            WayshimHostBridge.TX_PIPELINE_STOP
        )
        val seen = HashSet<Int>()
        for (code in codes) {
            assertTrue("Duplicate TX code: $code", seen.add(code))
        }
        assertEquals(35, seen.size)
    }

    @Test
    fun callbackCodes_areDistinct() {
        val codes = intArrayOf(
            WayshimHostBridge.CB_STATE_RUN,
            WayshimHostBridge.CB_ON_CLIENT_DISCONNECTED,
            WayshimHostBridge.CB_ON_DISPLAY_ERROR,
            WayshimHostBridge.CB_POINTER_CONSTRAINT,
            WayshimHostBridge.CB_CLIP_LISTENING,
            WayshimHostBridge.CB_CLIP_UTF8,
            WayshimHostBridge.CB_CLIP_UTF8_CHUNK,
            WayshimHostBridge.CB_HUD_TOUCH,
            WayshimHostBridge.CB_HUD_TOUCH_CANCEL,
            WayshimHostBridge.CB_LOCAL_SHORTCUT,
            WayshimHostBridge.CB_NATIVE_INPUT_STATE
        )
        val seen = HashSet<Int>()
        for (code in codes) {
            assertTrue("Duplicate CB code: $code", seen.add(code))
        }
        assertEquals(11, seen.size)
    }

    @Test
    fun localShortcuts_collectAndMapEvdevCodes() {
        val backing = hashMapOf<String, Any>(
            LocalShortcuts.KEY_HUD_TOGGLE_SCANCODE to 87,
            LocalShortcuts.KEY_CLIP_UP_SCANCODE to 88,
            LocalShortcuts.KEY_CLIP_DOWN_SCANCODE to 88
        )
        val prefs = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when {
                method.name == "getInt" && args != null && args.size == 2 ->
                    (backing[args[0]] as? Int) ?: args[1]
                method.name == "getBoolean" && args != null && args.size == 2 ->
                    (backing[args[0]] as? Boolean) ?: args[1]
                else -> null
            }
        } as SharedPreferences

        val collected = LocalShortcuts.collectShortcutEvdevCodes(prefs)
        assertArrayEquals(intArrayOf(87, 88), collected)
        assertEquals(LocalShortcuts.ACTION_TOGGLE_HUD, LocalShortcuts.actionForEvdevCode(prefs, 87))
        assertEquals(LocalShortcuts.ACTION_CLIP_UP, LocalShortcuts.actionForEvdevCode(prefs, 88))
        assertEquals(LocalShortcuts.ACTION_NONE, LocalShortcuts.actionForEvdevCode(prefs, 99))
    }
}
