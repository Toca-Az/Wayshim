package com.wayshim.consumer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticImmersiveEntryTest {
    @Test
    fun onlyLightweightKeyboardAndPointerHonorsAutoEntry() {
        assertTrue(AutomaticImmersiveEntry.enabledFor(true, true, ImmersiveInputSource.KEYBOARD_AND_POINTER))
        assertTrue(AutomaticImmersiveEntry.enabledFor(false, true, ImmersiveInputSource.KEYBOARD_AND_POINTER))
        assertFalse(AutomaticImmersiveEntry.enabledFor(true, true, ImmersiveInputSource.DIRECT_EVENT_NODES))
        assertFalse(AutomaticImmersiveEntry.enabledFor(false, true, ImmersiveInputSource.DIRECT_EVENT_NODES))
        assertFalse(AutomaticImmersiveEntry.enabledFor(true, true, null))
        for (source in ImmersiveInputSource.entries) {
            assertFalse(AutomaticImmersiveEntry.enabledFor(true, false, source))
        }
    }

    @Test
    fun resumeBeforeSurfaceAndFocusDoesNotLoseTheAttempt() {
        val entry = AutomaticImmersiveEntry()
        entry.arm(100)
        assertFalse(entry.canAttempt(resumed = true, surfaceReady = false, focused = false))
        assertFalse(entry.canAttempt(resumed = true, surfaceReady = true, focused = false))
        assertFalse(entry.canAttempt(resumed = false, surfaceReady = true, focused = true))
        assertTrue(entry.canAttempt(resumed = true, surfaceReady = true, focused = true))
    }

    @Test
    fun delayedGoldAndPreviousHelperTeardownCanRetryWithinBudget() {
        val entry = AutomaticImmersiveEntry()
        entry.arm(100)
        assertTrue(entry.retry(false, 600))
        assertTrue(entry.canAttempt(true, true, true))
        assertTrue(entry.retry(false, 10_100))
        assertTrue(entry.retry(false, 30_100))
        assertTrue(entry.canAttempt(true, true, true))
        assertFalse(entry.retry(false, 45_100))
        assertFalse(entry.canAttempt(true, true, true))
    }

    @Test
    fun submittedSessionDoesNotReenterAfterManualExitOrFocusCallbacks() {
        val entry = AutomaticImmersiveEntry()
        entry.arm(100)
        assertFalse(entry.retry(true, 200))
        assertFalse(entry.canAttempt(true, true, false))
        assertFalse(entry.canAttempt(true, true, true))
        entry.arm(20_000)
        assertTrue(entry.canAttempt(true, true, true))
        assertTrue(entry.retry(false, 20_500))
    }

    @Test
    fun pauseCancelsPendingEntry() {
        val entry = AutomaticImmersiveEntry()
        entry.arm(100)
        entry.cancel()
        assertFalse(entry.canAttempt(true, true, true))
        assertFalse(entry.retry(false, 600))
    }
}
