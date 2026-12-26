// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Rectangle
import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.SideContent
import io.github.gaboron.spwisland.ui.IslandHoverMotion.Pose

private fun checkBassMotion() {
    for (fps in listOf(30, 60, 120)) {
        val motion = IslandBassMotion()
        val dt = 1.0 / fps
        check(motion.update(.22f, dt) == 0.0)
        check(motion.update(.23f, dt) > 0.0)
        repeat(fps) { motion.update(.7f, dt) }
        check(motion.update(.7f, dt) > 5.9)
        // Repeated hits 100 ms apart must regain the same amplitude without a cooldown.
        repeat(5) {
            val low = motion.update(.1f, .05)
            check(low < 2.0)
            check(motion.update(.7f, .05) > 5.7)
        }
        repeat(fps / 4) { motion.update(0f, dt) }
        check(motion.update(0f, dt) == 0.0)
        repeat(fps) { motion.update(.35f, dt) }
        check(motion.update(.35f, dt) in 2.0..4.0)
        motion.reset()
        check(motion.update(0f, dt) == 0.0)
    }
    val screen = Rectangle(-1280, 30, 1280, 720)
    for (notch in listOf(false, true)) {
        val margin = IslandBassMotion.margin(screen, notch, 400, 50)
        check(margin == 6 && IslandBassMotion.margin(screen, notch, 1278, 50) == 1)
        val area = IslandBassMotion.workArea(screen, notch, margin)
        check(area.x == screen.x + margin && area.maxX == screen.maxX - margin)
        check(area.y == screen.y + (if (notch) 0 else margin) && area.maxY == screen.maxY - margin)
    }
}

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
    changes.clear()
    val vibration = live.copy(sideContent = SideContent.NONE, bassVibration = true)
    frame(now, settings = vibration)
    frame(now + 1, settings = vibration.copy(lowPerformance = true))
    check(changes == listOf(true, false))
    checkBassMotion()
    println("Window spectrum visibility, playback, settings and shutdown checks passed")
}
