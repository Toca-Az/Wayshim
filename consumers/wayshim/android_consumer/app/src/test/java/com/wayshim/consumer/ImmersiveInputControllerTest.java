package com.wayshim.consumer;

import android.content.SharedPreferences;
import android.view.KeyEvent;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ImmersiveInputControllerTest {
    private static SharedPreferences mockPrefs(Map<String, Object> backing) {
        return (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getBoolean".equals(name) && args != null && args.length == 2) {
                        Object val = backing.get(args[0]);
                        return val instanceof Boolean ? val : args[1];
                    }
                    if ("getString".equals(name) && args != null && args.length == 2) {
                        Object val = backing.get(args[0]);
                        return val instanceof String ? val : args[1];
                    }
                    if ("getInt".equals(name) && args != null && args.length == 2) {
                        Object val = backing.get(args[0]);
                        return val instanceof Integer ? val : args[1];
                    }
                    return null;
                });
    }

    private static SharedPreferences defaultImmersivePrefs() {
        Map<String, Object> backing = new HashMap<>();
        backing.put(AppSettingsStore.KEY_IMMERSIVE_ENABLED, true);
        backing.put(AppSettingsStore.KEY_IMMERSIVE_AUTO_ENTER, true);
        backing.put(ImmersiveInputSource.KEY_PREFERENCE,
                ImmersiveInputSource.KEYBOARD_AND_POINTER.preferenceValue);
        backing.put(AppSettingsStore.KEY_IMMERSIVE_KEYCODE, KeyEvent.KEYCODE_F12);
        backing.put(AppSettingsStore.KEY_IMMERSIVE_SCANCODE, 88);
        return mockPrefs(backing);
    }

    @Test
    public void boundNativeNull_waitsWithoutStarting() {
        AtomicInteger nativeStarts = new AtomicInteger();
        ImmersiveInputController ctrl = new ImmersiveInputController(
                defaultImmersivePrefs(),
                () -> { nativeStarts.incrementAndGet(); return true; });

        boolean completed = ctrl.enterAutomatically();
        assertFalse(completed);
        assertTrue(ctrl.isPendingNativeStart());
        assertFalse(ctrl.isNativePipelineActive());
        assertEquals(0, nativeStarts.get());
    }

    @Test
    public void surfaceBeforeBinder_startsNativeOnceBinderConnects() {
        AtomicInteger nativeStarts = new AtomicInteger();
        AtomicInteger syncCalls = new AtomicInteger();
        AtomicInteger stateChanges = new AtomicInteger();
        ImmersiveInputController ctrl = new ImmersiveInputController(
                defaultImmersivePrefs(),
                () -> { nativeStarts.incrementAndGet(); return true; },
                new ImmersiveInputController.Listener() {
                    @Override public void onImmersiveStateChanged(boolean active) {
                        if (active) stateChanges.incrementAndGet();
                    }
                    @Override public void onNativePipelineStartFailed(ImmersiveInputSource source) {}
                },
                () -> 1000L);
        ctrl.bindNativePipeline(null, syncCalls::incrementAndGet);

        assertFalse(ctrl.enterAutomatically());
        assertTrue(ctrl.isPendingNativeStart());

        ctrl.syncNativeBoundForTest(true);
        assertFalse(ctrl.isPendingNativeStart());
        assertTrue(ctrl.isNativePipelineActive());
        assertEquals(1, nativeStarts.get());
        assertEquals(1, syncCalls.get());
        assertEquals(1, stateChanges.get());
    }

    @Test
    public void binderBeforeSurface_startsNativeOnSurfaceReady() {
        AtomicInteger nativeStarts = new AtomicInteger();
        ImmersiveInputController ctrl = new ImmersiveInputController(
                defaultImmersivePrefs(),
                () -> { nativeStarts.incrementAndGet(); return true; });

        ctrl.syncNativeBoundForTest(true);
        assertFalse(ctrl.isNativePipelineActive());
        assertEquals(0, nativeStarts.get());

        assertTrue(ctrl.enterAutomatically());
        assertTrue(ctrl.isNativePipelineActive());
        assertEquals(1, nativeStarts.get());
    }

    @Test
    public void duplicateSessionCallbacks_doNotStartPipelineTwice() {
        AtomicInteger nativeStarts = new AtomicInteger();
        ImmersiveInputController ctrl = new ImmersiveInputController(
                defaultImmersivePrefs(),
                () -> { nativeStarts.incrementAndGet(); return true; });

        assertFalse(ctrl.enterAutomatically());
        ctrl.syncNativeBoundForTest(true);
        ctrl.syncNativeBoundForTest(true);
        assertTrue(ctrl.enterAutomatically());

        assertEquals(1, nativeStarts.get());
        assertTrue(ctrl.isNativePipelineActive());
    }

    @Test
    public void nativeStartFailure_cleansUpAndNotifiesWithoutFallback() {
        AtomicInteger nativeStarts = new AtomicInteger();
        AtomicInteger failureCalls = new AtomicInteger();
        AtomicInteger stateChanges = new AtomicInteger();
        ImmersiveInputController ctrl = new ImmersiveInputController(
                defaultImmersivePrefs(),
                () -> { nativeStarts.incrementAndGet(); return false; },
                new ImmersiveInputController.Listener() {
                    @Override public void onImmersiveStateChanged(boolean active) {
                        stateChanges.incrementAndGet();
                    }
                    @Override public void onNativePipelineStartFailed(ImmersiveInputSource source) {
                        failureCalls.incrementAndGet();
                    }
                },
                () -> 1000L);

        ctrl.syncNativeBoundForTest(true);
        assertTrue(ctrl.enterAutomatically());
        assertEquals(1, nativeStarts.get());
        assertEquals(1, failureCalls.get());
        assertEquals(0, stateChanges.get());
        assertFalse(ctrl.isNativePipelineActive());
        assertFalse(ctrl.isPendingNativeStart());
    }

    @Test
    public void localShortcuts_collectsAndPrioritizesImmersiveToggle() {
        Map<String, Object> backing = new HashMap<>();
        backing.put(AppSettingsStore.KEY_IMMERSIVE_ENABLED, true);
        backing.put(ImmersiveInputSource.KEY_PREFERENCE,
                ImmersiveInputSource.DIRECT_EVENT_NODES.preferenceValue);
        backing.put(AppSettingsStore.KEY_IMMERSIVE_KEYCODE, KeyEvent.KEYCODE_F12);
        backing.put(AppSettingsStore.KEY_IMMERSIVE_SCANCODE, 88);
        backing.put(LocalShortcuts.KEY_HUD_TOGGLE_KEYCODE, KeyEvent.KEYCODE_L);
        backing.put(LocalShortcuts.KEY_HUD_TOGGLE_SCANCODE, 38);
        backing.put(LocalShortcuts.KEY_CLIP_UP_SCANCODE, 88); // collides with immersive toggle
        SharedPreferences prefs = mockPrefs(backing);

        assertArrayEquals(new int[]{88, 38}, LocalShortcuts.collectShortcutEvdevCodes(prefs));
        assertEquals(LocalShortcuts.ACTION_TOGGLE_IMMERSIVE,
                LocalShortcuts.actionForEvdevCode(prefs, 88));
        assertEquals(LocalShortcuts.ACTION_TOGGLE_HUD,
                LocalShortcuts.actionForEvdevCode(prefs, 38));
    }

    @Test
    public void suppressToggleTail_identityBoundAndRecoversFromMissingUp() {
        AtomicLong nowMs = new AtomicLong(1000L);
        ImmersiveInputController ctrl = new ImmersiveInputController(
                defaultImmersivePrefs(), () -> true, null, nowMs::get);

        ctrl.suppressToggleTail(88);

        // Unrelated key is never swallowed and does not clear suppression.
        assertFalse(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 30, 0));
        // Repeat of the same key is swallowed.
        assertTrue(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F12, 88, 1));
        // Matching UP is swallowed and clears suppression.
        assertTrue(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F12, 88, 0));
        assertFalse(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F12, 88, 0));

        // Missing UP recovery: fresh ACTION_DOWN (repeatCount=0) clears suppression and is NOT swallowed.
        ctrl.suppressToggleTail(88);
        nowMs.set(1200L);
        assertFalse(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F12, 88, 0));
        assertFalse(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F12, 88, 0));

        // Timeout expiration clears suppression.
        ctrl.suppressToggleTail(88);
        nowMs.set(3500L);
        assertFalse(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F12, 88, 0));
    }
}
