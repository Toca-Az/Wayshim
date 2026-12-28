package com.wayshim.consumer.hud

import org.junit.Assert.assertEquals
import org.junit.Test

class HudButtonPressTest {
    @Test
    fun immediateModeSendsOnceWithoutRepeatTicks() {
        val press = HudButtonPress()
        var taps = 0
        val tap = Runnable { taps++ }
        press.down(false, tap)
        assertEquals(1, taps)
        press.up(tap)
        assertEquals(1, taps)
    }

    @Test
    fun repeatOnlyRunsWhileImmediatePressIsActive() {
        val press = HudButtonPress()
        var taps = 0
        val tap = Runnable { taps++ }
        press.down(false, tap)
        press.repeat(tap)
        press.repeat(tap)
        press.up(tap)
        press.repeat(tap)
        assertEquals(3, taps)
    }

    @Test
    fun releaseModeSuppressesRepeatAndSendsOnRelease() {
        val press = HudButtonPress()
        var taps = 0
        val tap = Runnable { taps++ }
        press.down(true, tap)
        press.repeat(tap)
        assertEquals(0, taps)
        press.up(tap)
        press.up(tap)
        assertEquals(1, taps)
    }

    @Test
    fun popupOrCancellationSuppressesDeferredPrimaryAction() {
        val press = HudButtonPress()
        var taps = 0
        val tap = Runnable { taps++ }
        press.down(true, tap)
        press.cancel()
        press.up(tap)
        assertEquals(0, taps)
    }
}
