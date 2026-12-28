package com.wayshim.consumer;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class WayshimHostBridgeTest {
    @Test
    public void chunkAssembler_reassemblesMultiChunkPayload() {
        WayshimHostBridge.ChunkAssembler assembler = new WayshimHostBridge.ChunkAssembler();
        byte[] expected = new byte[600 * 1024];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) (i * 31);
        }

        int chunkSize = WayshimHostBridge.CLIP_CHUNK_THRESHOLD;
        byte[] assembled = null;
        for (int offset = 0; offset < expected.length; offset += chunkSize) {
            int len = Math.min(chunkSize, expected.length - offset);
            byte[] slice = Arrays.copyOfRange(expected, offset, offset + len);
            assembled = assembler.accept(42L, expected.length, offset, slice);
            if (offset + len < expected.length) {
                assertNull(assembled);
            }
        }
        assertArrayEquals(expected, assembled);
    }

    @Test
    public void chunkAssembler_rejectsOversizedOrOutOfBoundsChunks() {
        WayshimHostBridge.ChunkAssembler assembler = new WayshimHostBridge.ChunkAssembler();
        assertEquals(4 * 1024 * 1024, WayshimHostBridge.MAX_CLIPBOARD_BYTES);
        assertNull(assembler.accept(1L, WayshimHostBridge.MAX_CLIPBOARD_BYTES + 1, 0, new byte[]{1}));
        assertNull(assembler.accept(2L, 10, -1, new byte[]{1}));
        assertNull(assembler.accept(3L, 10, 8, new byte[]{1, 2, 3}));
        assertNull(assembler.accept(4L, 10, 0, null));
        assertNull(assembler.accept(5L, 10, Integer.MAX_VALUE, new byte[]{1, 2, 3, 4}));
        assertNull(assembler.accept(6L, 10, 0, new byte[0]));
    }

    @Test
    public void chunkAssembler_rejectsDuplicateOrOverlappingChunks() {
        WayshimHostBridge.ChunkAssembler assembler = new WayshimHostBridge.ChunkAssembler();
        assertNull(assembler.accept(10L, 10, 0, new byte[]{1, 2, 3, 4, 5}));
        assertNull(assembler.accept(10L, 10, 0, new byte[]{1, 2, 3, 4, 5}));
        assertEquals(0, assembler.pendingCount());

        assertNull(assembler.accept(11L, 10, 0, new byte[]{1, 2, 3, 4, 5, 6}));
        assertNull(assembler.accept(11L, 10, 5, new byte[]{7, 8, 9, 10}));
        assertEquals(0, assembler.pendingCount());
    }

    @Test
    public void chunkAssembler_capsPendingTransfers() {
        WayshimHostBridge.ChunkAssembler assembler = new WayshimHostBridge.ChunkAssembler();
        for (long id = 1; id <= WayshimHostBridge.ChunkAssembler.MAX_PENDING_TRANSFERS + 2; id++) {
            assertNull(assembler.accept(id, 10, 0, new byte[]{1, 2}));
        }
        assertEquals(WayshimHostBridge.ChunkAssembler.MAX_PENDING_TRANSFERS, assembler.pendingCount());
    }

    @Test
    public void chunkAssembler_clearDropsPendingTransfers() {
        WayshimHostBridge.ChunkAssembler assembler = new WayshimHostBridge.ChunkAssembler();
        assertNull(assembler.accept(7L, 10, 0, new byte[]{1, 2, 3, 4}));
        assembler.clear();
        assertNull(assembler.accept(7L, 10, 4, new byte[]{5, 6, 7, 8, 9, 10}));
    }

    @Test
    public void hostClient_generationIsolatesSessionIds() {
        WayshimHostClient.CallbackTargets gen1 = WayshimHostClient.getTargets(1L, 1L);
        WayshimHostClient.CallbackTargets gen2 = WayshimHostClient.getTargets(2L, 1L);
        assertNotNull(gen1);
        assertNotNull(gen2);
        WayshimHostClient.removeTargets(1L, 1L);
        assertNull(WayshimHostClient.findTargets(1L, 1L));
        assertSame(gen2, WayshimHostClient.findTargets(2L, 1L));
        WayshimHostClient.clearGenerationTargets(2L);
        assertNull(WayshimHostClient.findTargets(2L, 1L));
    }

    @Test
    public void touchBatchChunking_splitsAboveLimitAndSetsFrameOnlyOnLast() {
        int[] cases = {0, 1, 64, 65, 130};
        for (int total : cases) {
            List<int[]> chunks = new ArrayList<>();
            WayshimHostBridge.forEachTouchBatchChunk(total, true, (offset, len, withFrame) ->
                    chunks.add(new int[]{offset, len, withFrame ? 1 : 0}));
            if (total == 0) {
                assertEquals(0, chunks.size());
                continue;
            }
            int expectedChunks = (total + WayshimHostBridge.MAX_TOUCH_BATCH - 1)
                    / WayshimHostBridge.MAX_TOUCH_BATCH;
            assertEquals("total=" + total, expectedChunks, chunks.size());
            int seen = 0;
            for (int i = 0; i < chunks.size(); i++) {
                int[] c = chunks.get(i);
                assertEquals(seen, c[0]);
                assertTrue(c[1] > 0 && c[1] <= WayshimHostBridge.MAX_TOUCH_BATCH);
                boolean isLast = (i == chunks.size() - 1);
                assertEquals(isLast ? 1 : 0, c[2]);
                seen += c[1];
            }
            assertEquals(total, seen);
        }

        List<Integer> noFrameFlags = new ArrayList<>();
        WayshimHostBridge.forEachTouchBatchChunk(130, false, (offset, len, withFrame) ->
                noFrameFlags.add(withFrame ? 1 : 0));
        assertEquals(Arrays.asList(0, 0, 0), noFrameFlags);
    }

    @Test
    public void hostRecoveryPolicy_backoffAndWindowReset() {
        HostRecoveryPolicy policy = new HostRecoveryPolicy();
        assertFalse(policy.hasExceededMaxDeaths());
        assertEquals(0, policy.consecutiveDeaths());

        assertEquals(1_000L, policy.recordHostDeath(1_000L));
        assertEquals(1, policy.consecutiveDeaths());
        assertFalse(policy.hasExceededMaxDeaths());

        assertEquals(2_000L, policy.recordHostDeath(5_000L));
        assertEquals(2, policy.consecutiveDeaths());
        assertFalse(policy.hasExceededMaxDeaths());

        assertEquals(4_000L, policy.recordHostDeath(10_000L));
        assertEquals(3, policy.consecutiveDeaths());
        assertTrue(policy.hasExceededMaxDeaths());

        // Quiet period beyond crash window resets count and exceeded flag.
        assertEquals(1_000L, policy.recordHostDeath(10_000L + HostRecoveryPolicy.CRASH_WINDOW_MS + 1L));
        assertEquals(1, policy.consecutiveDeaths());
        assertFalse(policy.hasExceededMaxDeaths());

        policy.reset();
        assertEquals(0, policy.consecutiveDeaths());
        assertFalse(policy.hasExceededMaxDeaths());
    }

    @Test
    public void transactionCodes_includeDistinctResetInputState() {
        int[] codes = {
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
        };
        java.util.HashSet<Integer> seen = new java.util.HashSet<>();
        for (int code : codes) {
            assertTrue("Duplicate TX code: " + code, seen.add(code));
        }
        assertEquals(35, seen.size());
    }

    @Test
    public void callbackCodes_areDistinct() {
        int[] codes = {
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
        };
        java.util.HashSet<Integer> seen = new java.util.HashSet<>();
        for (int code : codes) {
            assertTrue("Duplicate CB code: " + code, seen.add(code));
        }
        assertEquals(11, seen.size());
    }

    @Test
    public void localShortcuts_collectAndMapEvdevCodes() {
        java.util.Map<String, Object> backing = new java.util.HashMap<>();
        backing.put(LocalShortcuts.KEY_HUD_TOGGLE_SCANCODE, 87);
        backing.put(LocalShortcuts.KEY_CLIP_UP_SCANCODE, 88);
        backing.put(LocalShortcuts.KEY_CLIP_DOWN_SCANCODE, 88); // duplicate ignored

        android.content.SharedPreferences prefs = (android.content.SharedPreferences)
                java.lang.reflect.Proxy.newProxyInstance(
                        android.content.SharedPreferences.class.getClassLoader(),
                        new Class<?>[]{android.content.SharedPreferences.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getInt".equals(name) && args != null && args.length == 2) {
                                Object val = backing.get(args[0]);
                                return val instanceof Integer ? val : args[1];
                            }
                            if ("getBoolean".equals(name) && args != null && args.length == 2) {
                                Object val = backing.get(args[0]);
                                return val instanceof Boolean ? val : args[1];
                            }
                            return null;
                        });

        int[] collected = LocalShortcuts.collectShortcutEvdevCodes(prefs);
        assertArrayEquals(new int[]{87, 88}, collected);
        assertEquals(LocalShortcuts.ACTION_TOGGLE_HUD, LocalShortcuts.actionForEvdevCode(prefs, 87));
        assertEquals(LocalShortcuts.ACTION_CLIP_UP, LocalShortcuts.actionForEvdevCode(prefs, 88));
        assertEquals(LocalShortcuts.ACTION_NONE, LocalShortcuts.actionForEvdevCode(prefs, 99));
    }
}
