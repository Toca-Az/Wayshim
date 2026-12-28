package com.wayshim.consumer

/** One automatic attempt window per foreground entry or lifecycle interruption. */
internal class AutomaticImmersiveEntry {
    private var pending = false
    private var deadline = 0L

    fun arm(now: Long) {
        pending = true
        deadline = now + WAIT_MS
    }

    fun cancel() {
        pending = false
    }

    fun canAttempt(resumed: Boolean, surfaceReady: Boolean, focused: Boolean): Boolean =
        pending && resumed && surfaceReady && focused

    /** A submitted session consumes the attempt, so a manual exit stays exited. */
    fun retry(completed: Boolean, now: Long): Boolean {
        if (completed || now >= deadline) pending = false
        return pending
    }

    companion object {
        // Gold backs off for up to 30 seconds between device scans. Allow its
        // next scan, Android device publication, and previous-helper cleanup too.
        private const val WAIT_MS = 45_000L

        @JvmStatic
        fun enabledFor(
            immersiveEnabled: Boolean,
            autoEnabled: Boolean,
            source: ImmersiveInputSource?
        ): Boolean = autoEnabled && source?.isLightweightDirect() == true
    }
}
