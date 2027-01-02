// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.diagnostics.IslandLog

/** The EDT is shared with SPW. Restore its complete thread policy even when drawing throws. */
internal class WindowsFramePower {
    private var unavailable = false
    private var nextCheck = 0L
    private var throttled = false

    inline fun <T> duringFrame(profile: PerformanceProfile, work: () -> T): T {
        val previous = beginFrame(profile)
        try {
            return work()
        } finally {
            if (previous != -1L) endFrame(previous)
        }
    }

    @PublishedApi internal fun beginFrame(profile: PerformanceProfile): Long {
        if (!profile.preciseFrameTiming || unavailable) return -1L
        return try {
            val now = System.nanoTime()
            if (now >= nextCheck) {
                throttled = WindowsEngine.processThrottled()
                nextCheck = now + profile.screenCheckIntervalNs
                IslandLog.state("window", "process_execution_throttled", throttled.toString())
            }
            if (throttled) WindowsEngine.enterFramePower() else -1L
        } catch (error: IllegalStateException) {
            unavailable = true
            IslandLog.failure("window", "frame_power.unavailable", error)
            -1L
        }
    }

    @PublishedApi internal fun endFrame(previous: Long) {
        try {
            WindowsEngine.restoreFramePower(previous)
        } catch (error: IllegalStateException) {
            unavailable = true
            IslandLog.failure("window", "frame_power.restore_failed", error)
        }
    }
}
