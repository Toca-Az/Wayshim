package com.wayshim.consumer

/**
 * Pure exponential-backoff and crash-window policy for repeated
 * [WayshimRootHost] deaths within a rolling crash window.
 */
internal class HostRecoveryPolicy {
    private var consecutiveDeaths = 0
    private var lastDeathElapsedMs = 0L
    private var exceededMaxDeaths = false

    @Synchronized
    fun recordHostDeath(nowElapsedMs: Long): Long {
        if (lastDeathElapsedMs == 0L || (nowElapsedMs - lastDeathElapsedMs) > CRASH_WINDOW_MS) {
            consecutiveDeaths = 0
            exceededMaxDeaths = false
        }
        consecutiveDeaths++
        lastDeathElapsedMs = nowElapsedMs
        if (consecutiveDeaths >= MAX_CONSECUTIVE_ROOT_DEATHS) {
            exceededMaxDeaths = true
        }
        val shift = minOf(consecutiveDeaths - 1, 4)
        return minOf(MAX_BACKOFF_MS, INITIAL_BACKOFF_MS shl shift)
    }

    @Synchronized
    fun hasExceededMaxDeaths(): Boolean = exceededMaxDeaths

    @Synchronized
    fun consecutiveDeaths(): Int = consecutiveDeaths

    @Synchronized
    fun reset() {
        consecutiveDeaths = 0
        lastDeathElapsedMs = 0L
        exceededMaxDeaths = false
    }

    companion object {
        const val CRASH_WINDOW_MS = 60_000L
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 16_000L
        const val MAX_CONSECUTIVE_ROOT_DEATHS = 3
    }
}
