package com.wayshim.consumer

import android.content.SharedPreferences
import android.view.KeyEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ImmersiveInputControllerTest {
    private fun mockPrefs(backing: Map<String, Any>): SharedPreferences =
        Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when {
                method.name == "getBoolean" && args != null && args.size == 2 ->
                    (backing[args[0]] as? Boolean) ?: args[1]
                method.name == "getString" && args != null && args.size == 2 ->
                    (backing[args[0]] as? String) ?: args[1]
                method.name == "getInt" && args != null && args.size == 2 ->
                    (backing[args[0]] as? Int) ?: args[1]
                else -> null
            }
        } as SharedPreferences

    private fun defaultImmersivePrefs(): SharedPreferences = mockPrefs(
        mapOf(
            AppSettingsStore.KEY_IMMERSIVE_ENABLED to true,
            AppSettingsStore.KEY_IMMERSIVE_AUTO_ENTER to true,
            ImmersiveInputSource.KEY_PREFERENCE to ImmersiveInputSource.KEYBOARD_AND_POINTER.preferenceValue,
            AppSettingsStore.KEY_IMMERSIVE_KEYCODE to KeyEvent.KEYCODE_F12,
            AppSettingsStore.KEY_IMMERSIVE_SCANCODE to 88
        )
    )

    @Test
    fun boundNativeNull_waitsWithoutStarting() {
        val nativeStarts = AtomicInteger()
        val ctrl = ImmersiveInputController(defaultImmersivePrefs(), { nativeStarts.incrementAndGet(); true })

        val completed = ctrl.enterAutomatically()
        assertFalse(completed)
        assertTrue(ctrl.isPendingNativeStart)
        assertFalse(ctrl.isNativePipelineActive)
        assertEquals(0, nativeStarts.get())
    }

    @Test
    fun surfaceBeforeBinder_startsNativeOnceBinderConnects() {
        val nativeStarts = AtomicInteger()
        val syncCalls = AtomicInteger()
        val stateChanges = AtomicInteger()
        val ctrl = ImmersiveInputController(
            defaultImmersivePrefs(),
            { nativeStarts.incrementAndGet(); true },
            object : ImmersiveInputController.Listener {
                override fun onImmersiveStateChanged(active: Boolean) {
                    if (active) stateChanges.incrementAndGet()
                }
                override fun onNativePipelineStartFailed(source: ImmersiveInputSource) {}
            },
            { 1000L }
        )
        ctrl.bindNativePipeline(null) { syncCalls.incrementAndGet() }

        assertFalse(ctrl.enterAutomatically())
        assertTrue(ctrl.isPendingNativeStart)

        ctrl.syncNativeBoundForTest(true)
        assertFalse(ctrl.isPendingNativeStart)
        assertTrue(ctrl.isNativePipelineActive)
        assertEquals(1, nativeStarts.get())
        assertEquals(1, syncCalls.get())
        assertEquals(1, stateChanges.get())
    }

    @Test
    fun binderBeforeSurface_startsNativeOnSurfaceReady() {
        val nativeStarts = AtomicInteger()
        val ctrl = ImmersiveInputController(defaultImmersivePrefs(), { nativeStarts.incrementAndGet(); true })

        ctrl.syncNativeBoundForTest(true)
        assertFalse(ctrl.isNativePipelineActive)
        assertEquals(0, nativeStarts.get())

        assertTrue(ctrl.enterAutomatically())
        assertTrue(ctrl.isNativePipelineActive)
        assertEquals(1, nativeStarts.get())
    }

    @Test
    fun duplicateSessionCallbacks_doNotStartPipelineTwice() {
        val nativeStarts = AtomicInteger()
        val ctrl = ImmersiveInputController(defaultImmersivePrefs(), { nativeStarts.incrementAndGet(); true })

        assertFalse(ctrl.enterAutomatically())
        ctrl.syncNativeBoundForTest(true)
        ctrl.syncNativeBoundForTest(true)
        assertTrue(ctrl.enterAutomatically())

        assertEquals(1, nativeStarts.get())
        assertTrue(ctrl.isNativePipelineActive)
    }

    @Test
    fun nativeStartFailure_cleansUpAndNotifiesWithoutFallback() {
        val nativeStarts = AtomicInteger()
        val failureCalls = AtomicInteger()
        val stateChanges = AtomicInteger()
        val ctrl = ImmersiveInputController(
            defaultImmersivePrefs(),
            { nativeStarts.incrementAndGet(); false },
            object : ImmersiveInputController.Listener {
                override fun onImmersiveStateChanged(active: Boolean) {
                    stateChanges.incrementAndGet()
                }
                override fun onNativePipelineStartFailed(source: ImmersiveInputSource) {
                    failureCalls.incrementAndGet()
                }
            },
            { 1000L }
        )

        ctrl.syncNativeBoundForTest(true)
        assertTrue(ctrl.enterAutomatically())
        assertEquals(1, nativeStarts.get())
        assertEquals(1, failureCalls.get())
        assertEquals(0, stateChanges.get())
        assertFalse(ctrl.isNativePipelineActive)
        assertFalse(ctrl.isPendingNativeStart)
    }

    @Test
    fun localShortcuts_collectsAndPrioritizesImmersiveToggle() {
        val prefs = mockPrefs(
            mapOf(
                AppSettingsStore.KEY_IMMERSIVE_ENABLED to true,
                ImmersiveInputSource.KEY_PREFERENCE to ImmersiveInputSource.DIRECT_EVENT_NODES.preferenceValue,
                AppSettingsStore.KEY_IMMERSIVE_KEYCODE to KeyEvent.KEYCODE_F12,
                AppSettingsStore.KEY_IMMERSIVE_SCANCODE to 88,
                LocalShortcuts.KEY_HUD_TOGGLE_KEYCODE to KeyEvent.KEYCODE_L,
                LocalShortcuts.KEY_HUD_TOGGLE_SCANCODE to 38,
                LocalShortcuts.KEY_CLIP_UP_SCANCODE to 88
            )
        )

        assertArrayEquals(intArrayOf(88, 38), LocalShortcuts.collectShortcutEvdevCodes(prefs))
        assertEquals(LocalShortcuts.ACTION_TOGGLE_IMMERSIVE, LocalShortcuts.actionForEvdevCode(prefs, 88))
        assertEquals(LocalShortcuts.ACTION_TOGGLE_HUD, LocalShortcuts.actionForEvdevCode(prefs, 38))
    }

    @Test
    fun suppressToggleTail_identityBoundAndRecoversFromMissingUp() {
        val nowMs = AtomicLong(1000L)
        val ctrl = ImmersiveInputController(defaultImmersivePrefs(), { true }, null, { nowMs.get() })

        ctrl.suppressToggleTail(88)
        assertFalse(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 30, 0))
        assertTrue(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F12, 88, 1))
        assertTrue(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F12, 88, 0))
        assertFalse(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F12, 88, 0))

        ctrl.suppressToggleTail(88)
        nowMs.set(1200L)
        assertFalse(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F12, 88, 0))
        assertFalse(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F12, 88, 0))

        ctrl.suppressToggleTail(88)
        nowMs.set(3500L)
        assertFalse(ctrl.consumeSuppressedToggle(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F12, 88, 0))
    }
}
