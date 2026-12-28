package com.wayshim.consumer.hud

/** Tracks one standard-button gesture; each primary action is a complete tap. */
internal class HudButtonPress {
    private var active = false
    private var sendOnRelease = false

    fun down(releaseMode: Boolean, tap: Runnable) {
        active = true
        sendOnRelease = releaseMode
        if (!releaseMode) tap.run()
    }

    fun repeat(tap: Runnable) {
        if (active && !sendOnRelease) tap.run()
    }

    fun cancel() {
        active = false
    }

    fun up(tap: Runnable) {
        val send = active && sendOnRelease
        active = false
        if (send) tap.run()
    }
}
