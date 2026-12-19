// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.platform.WindowsFrameQueue
import java.awt.GraphicsDevice
import javax.swing.SwingUtilities

/** The EDT selects the display and budget. The native queue maintains phase and waits. */
internal class IslandFrameScheduler(failed: (Throwable) -> Unit, private val dispatch: (Long) -> Unit) : AutoCloseable {
    companion object {
        const val PAUSED_INTERVAL_NS = 50_000_000L
    }

    private var device: GraphicsDevice? = null
    private var nextDisplayCheck = 0L
    private var refreshRate = 60
    private var generation = 0L
    private var closed = false
    private val queue = WindowsFrameQueue(::post) { error ->
        SwingUtilities.invokeLater { if (!closed) failed(error) }
    }

    fun interval(display: GraphicsDevice, profile: PerformanceProfile, desktopBackdrop: Boolean): Long {
        val now = System.nanoTime()
        if (device !== display || now >= nextDisplayCheck) {
            device = display
            refreshRate = runCatching { display.displayMode.refreshRate }.getOrDefault(0)
                .takeIf { it > 0 } ?: 60
            nextDisplayCheck = now + 2_000_000_000L
        }
        val limit = if (desktopBackdrop) profile.maxBackdropFrameRate else profile.maxFrameRate
        return 1_000_000_000L / minOf(refreshRate, limit)
    }

    fun schedule(started: Long, interval: Long, precise: Boolean) {
        if (!closed) queue.schedule(++generation, started, interval, precise)
    }

    private fun post(ticket: Long) {
        val submitted = System.nanoTime()
        SwingUtilities.invokeLater {
            if (!closed && ticket == generation) dispatch(submitted)
        }
    }

    override fun close() {
        closed = true
        queue.close()
    }
}
