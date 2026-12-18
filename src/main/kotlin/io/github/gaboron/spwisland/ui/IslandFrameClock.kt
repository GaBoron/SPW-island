// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.PerformanceProfile
import java.awt.GraphicsDevice

/** Track the overlay display's refresh rate and pace animation against monotonic deadlines. */
internal class IslandFrameClock(private val nanoTime: () -> Long = System::nanoTime) {
    companion object {
        const val PAUSED_INTERVAL_NS = 50_000_000L
    }
    private var device: GraphicsDevice? = null
    private var nextDisplayCheck = 0L
    private var refreshRate = 60
    private var started = nanoTime()
    private var deadline = started
    private var pacedInterval = 0L

    fun frameStarted(now: Long) { started = now }

    fun interval(display: GraphicsDevice, profile: PerformanceProfile, liquidGlass: Boolean = false): Long {
        val now = nanoTime()
        if (device !== display || now >= nextDisplayCheck) {
            device = display
            refreshRate = runCatching { display.displayMode.refreshRate }.getOrDefault(0)
                .takeIf { it > 0 } ?: 60
            nextDisplayCheck = now + 2_000_000_000L
        }
        val limit = if (liquidGlass && profile.renderLiquidGlass) profile.maxLiquidGlassFrameRate else profile.maxFrameRate
        return 1_000_000_000L / minOf(refreshRate, limit)
    }

    fun delay(interval: Long, precise: Boolean): Long {
        // Carry small wake/dispatch delays into the next wait instead of losing them on
        // every frame. Rebase after a stall or a cadence change to avoid catch-up bursts.
        val late = started - deadline
        val keepPhase = precise && pacedInterval == interval && late in 0..(interval / 4)
        deadline = (if (keepPhase) deadline else started) + interval
        pacedInterval = if (precise) interval else 0L
        return (deadline - nanoTime()).coerceAtLeast(1_000_000L)
    }
}
