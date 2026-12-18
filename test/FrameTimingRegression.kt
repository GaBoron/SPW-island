// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.IslandSettings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

internal fun checkFrameTiming() {
    var now = 0L
    val clock = IslandFrameClock { now }
    fun next(startMs: Long, workMs: Long, intervalMs: Long, precise: Boolean = true): Long {
        clock.frameStarted(startMs * 1_000_000)
        now = (startMs + workMs) * 1_000_000
        return now + clock.delay(intervalMs * 1_000_000, precise)
    }
    check(next(0, 2, 8) == 8_000_000L)
    // Repeated 1 ms wake latency must not turn an 8 ms display interval into 9 ms.
    check(next(9, 2, 8) == 16_000_000L)
    check(next(17, 1, 8) == 24_000_000L)
    check(next(43, 2, 8) == 51_000_000L)
    check(next(52, 1, 4) == 56_000_000L)
    check(next(57, 6, 4) > 63_000_000L)
    check(next(66, 1, 50, precise = false) == 116_000_000L)
    check(next(117, 2, 8) == 125_000_000L)

    val delivered = CountDownLatch(1)
    var calls = 0
    val scheduler = IslandFrameScheduler {
        check(SwingUtilities.isEventDispatchThread())
        calls++
        delivered.countDown()
    }
    try {
        SwingUtilities.invokeAndWait {
            val actions = object : PlaybackActions {
                override fun next() {}
                override fun previous() {}
                override fun toggle() {}
            }
            IslandPanel(actions).use { panel ->
                val surface = IslandSurface(panel)
                surface.frameBudgetNs = 50_000_000L
                check(!surface.preciseFrameTiming)
                surface.frameBudgetNs = 8_333_333L
                check(surface.preciseFrameTiming)
                surface.hoverPose = IslandHoverMotion.Pose.HIDDEN
                check(!surface.preciseFrameTiming)
                surface.hoverPose = IslandHoverMotion.Pose.SHOWN
                panel.settings = IslandSettings(lowPerformance = true)
                check(!surface.preciseFrameTiming)
                surface.closeDiagnostics()
            }
            // Replace both a ready callback and an idle wait before the EDT can dispatch them.
            scheduler.schedule(0, highResolution = false)
            scheduler.schedule(TimeUnit.MINUTES.toNanos(1), highResolution = false)
            scheduler.schedule(4_000_000L, highResolution = true)
        }
        check(delivered.await(5, TimeUnit.SECONDS))
        SwingUtilities.invokeAndWait { check(calls == 1) }
    } finally {
        SwingUtilities.invokeAndWait { scheduler.close() }
    }
    println("Frame pacing, idle replacement and low performance checks passed")
}
