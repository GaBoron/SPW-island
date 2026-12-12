// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.SideContent
import io.github.gaboron.spwisland.ui.IslandHoverMotion.Pose

internal fun checkWindowSpectrumCapture() {
    val changes = mutableListOf<Boolean>()
    val capture = WindowSpectrumCapture { changes.add(it) }
    val live = IslandSettings(sideContent = SideContent.COVER_SPECTRUM)
    fun frame(ms: Long, pose: Pose = Pose.SHOWN, playing: Boolean = true, settings: IslandSettings = live) {
        capture.update(settings, playing, pose, ms * 1_000_000)
    }

    frame(0, Pose.HIDDEN)
    frame(200, playing = false)
    check(changes.isEmpty())
    frame(400)
    frame(600, Pose.HIDDEN)
    frame(1000)
    frame(1200, playing = false)
    frame(1600, playing = false)
    check(changes == listOf(true)) // Returning cancels the first pending stop.
    frame(1800, playing = false)
    frame(2000, Pose.HIDDEN)
    check(changes == listOf(true, false))

    // Collapse and reveal without ever hiding the native peer.
    val motion = IslandHoverMotion()
    frame(2200)
    repeat(10) { i ->
        frame(2300L + 100L * i, motion.update(false, .1, instant = false, notch = false))
    }
    check(changes == listOf(true, false, true, false))
    frame(3300, motion.update(true, .05, instant = false, notch = false))
    check(changes.last())

    val disabled = listOf(
        live.copy(enabled = false),
        live.copy(lowPerformance = true),
        live.copy(sideContent = SideContent.COVER),
        live.copy(sideContent = SideContent.NONE)
    )
    var now = 3400L
    for (off in disabled) {
        changes.clear()
        frame(now, Pose.HIDDEN)
        frame(now + 1, settings = off)
        frame(now + 2, settings = off)
        frame(now + 3, settings = live.copy(sideContent = SideContent.SPECTRUM))
        check(changes == listOf(false, true))
        now += 100
    }
    capture.stop()
    capture.stop()
    check(changes == listOf(false, true, false))
    println("Window spectrum visibility, playback, settings and shutdown checks passed")
}
