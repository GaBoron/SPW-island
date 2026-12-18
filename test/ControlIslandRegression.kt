// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.ui.gpu.IslandGpuScene
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.image.BufferedImage
import javax.swing.JButton
import javax.swing.SwingUtilities
import kotlin.math.abs

private val screen = Rectangle(-1600, 0, 1600, 900)

internal fun checkControlIsland() {
    // A line transition can cross the control width and change parity on every tick.
    for (width in 285..325) {
        val main = Rectangle(-800 - width / 2, 420, width, 60)
        val controls = checkNotNull(ControlIsland.place(screen, main, VerticalAnchor.CENTER, 640, 1.0))
        check(main.x - controls.main.x + controls.bounds.centerX == -800.0 && !controls.above)
    }
    for (notch in listOf(false, true)) {
        checkDropMotion(notch)
        for (roundness in listOf(0, 55, 95, 100)) {
            for (height in listOf(50, 74)) checkCorners(notch, roundness, height)
        }
    }
    SwingUtilities.invokeAndWait {
        checkControls(VerticalAnchor.TOP, notch = true, maxWidth = 640)
        checkControls(VerticalAnchor.CENTER, notch = false, maxWidth = 640)
        checkControls(VerticalAnchor.BOTTOM, notch = false, maxWidth = 280)
    }
    println("Control island drop, corners, transparent gap, hover and playback input checks passed")
}

private fun checkDropMotion(notch: Boolean) {
    val motion = IslandExpandedMotion()
    val main = Rectangle(-1200, 0, 480, 58)
    fun frame(progress: Double): IslandHoverGeometry.Frame {
        val controls = ControlIsland.place(screen, main, VerticalAnchor.TOP, 640, progress)
        return IslandHoverGeometry.frame(480, 58, notch, 95, IslandHoverMotion.Pose.SHOWN, controls = controls)
    }
    val attached = frame(.36)
    check(attached.shape.contains(240.0, 60.0) && attached.shape.contains(240.0, 76.0))
    check(!attached.shape.contains(252.0, 60.0) && attached.shape.contains(252.0, 76.0))
    val released = frame(.5)
    check(!released.shape.contains(240.0, 60.0) && released.shape.contains(240.0, 76.0))
    var previous = 58.0
    for (i in 0..210) {
        val open = i < 35 || i in 49..132
        val current = frame(motion.update(open, 1.0 / 120, false, notch))
        val bottom = current.shape.bounds2D.maxY
        check(abs(bottom - previous) < 8) { "Discontinuous drop at frame $i" }
        check(current.shape.contains(240.0, 29.0))
        previous = bottom
    }
    check(!motion.animating && previous <= 58)
    check(motion.update(true, .01, instant = true, notch) == 1.0 && !motion.animating)
}

// Sample the two bottom-left curves in their own local coordinates, including the notch shoulder inset.
private fun checkCorners(notch: Boolean, roundness: Int, height: Int) {
    val main = Rectangle(-1200, 0, 480, height)
    val island = checkNotNull(ControlIsland.place(screen, main, VerticalAnchor.TOP, 640, 1.0))
    val frame = IslandHoverGeometry.frame(main.width, height, notch, roundness,
        IslandHoverMotion.Pose.SHOWN, controls = island)
    val mainLeft = if (notch) 10.5 else .5
    val mainBottom = frame.lyrics.bounds2D.maxY
    val controlBottom = frame.shape.bounds2D.maxY
    for (x in 0..35) for (y in 0..22) {
        val lyric = frame.lyrics.contains(mainLeft + x + .25, mainBottom - y - .25)
        val control = frame.shape.contains(island.bounds.x + x + .75, controlBottom - y - .25)
        check(lyric == control) { "Different corners at ($x, $y), notch=$notch, roundness=$roundness" }
    }
}

private fun checkControls(anchor: VerticalAnchor, notch: Boolean, maxWidth: Int) {
    val clicks = mutableListOf<String>()
    val actions = object : PlaybackActions {
        override fun previous() { clicks.add("previous") }
        override fun toggle() { clicks.add("toggle") }
        override fun next() { clicks.add("next") }
        override fun cyclePlaybackMode() { clicks.add("mode") }
        override fun seek(positionMs: Long) { clicks.add("seek $positionMs") }
        override fun adjustVolume(delta: Double, completed: (Double?) -> Unit) {
            clicks.add("volume $delta")
            completed(.5)
        }
    }
    IslandPanel(actions).use { panel ->
        panel.settings = IslandSettings(notch = notch, scrollVolume = true, maxWidth = maxWidth)
        panel.snapshot = PlaybackSnapshot(Track("Track", "Artist", ""), null, 0, true, PlaybackStatus.READY,
            TrackMetadata(120_000), playbackMode = PlaybackMode.REPEAT_ALL)
        val size = panel.desiredSize(screen.width)
        val bottom = anchor == VerticalAnchor.BOTTOM
        val top = when (anchor) {
            VerticalAnchor.TOP -> screen.y
            VerticalAnchor.CENTER -> (screen.height - size.height) / 2
            VerticalAnchor.BOTTOM -> screen.height - size.height
        }
        val main = Rectangle(if (bottom) screen.x else -size.width, top, size.width, size.height)
        val island = checkNotNull(ControlIsland.place(screen, main, anchor, maxWidth, 1.0))
        check(island.above == bottom && island.bounds.width <= maxWidth)
        val target = Rectangle(island.bounds).apply { translate(main.x - island.main.x, main.y - island.main.y) }
        check(screen.contains(target))
        panel.animatedWidth = size.width.toDouble()
        panel.animatedHeight = size.height.toDouble()
        panel.expanded = true
        panel.controlIsland = island
        panel.setSize(island.panelWidth, island.panelHeight)
        panel.updateProgressTransition(.1)
        panel.doLayout()
        check(panel.desiredSize(screen.width) == size)
        val gap = Point(island.main.centerX.toInt(), if (bottom) island.main.y - 5 else size.height + 5)
        check(!panel.contains(gap) && island.retainsHover(gap.x, gap.y, 18))
        check(!island.retainsHover(gap.x, panel.height + 40, 18))
        val surface = IslandSurface(panel)
        check(!surface.inputRegion().contains(gap))
        surface.closeDiagnostics()
        checkRenderedGap(panel, gap)

        for (button in panel.components.filterIsInstance<JButton>()) {
            val center = Point(button.bounds.centerX.toInt(), button.bounds.centerY.toInt())
            check(island.bounds.contains(center) && SwingUtilities.getDeepestComponentAt(panel, center.x, center.y) === button)
            button.doClick(0)
        }
        val bar = panel.progress
        check(island.bounds.contains(bar.bounds))
        for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
            bar.dispatchEvent(MouseEvent(bar, id, 0, 0, bar.width / 2, 14, 1, false, MouseEvent.BUTTON1))
        }
        fun wheel(at: Point) = panel.dispatchEvent(MouseWheelEvent(panel, MouseEvent.MOUSE_WHEEL, 0, 0,
            at.x, at.y, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, 1))
        wheel(gap)
        check(clicks == listOf("previous", "toggle", "next", "mode", "seek 60000"))
        wheel(Point(island.bounds.centerX.toInt(), island.bounds.centerY.toInt()))
        check(clicks.last() == "volume -0.02")
    }
}

private fun checkRenderedGap(panel: IslandPanel, gap: Point) {
    fun verify(alpha: (Int, Int) -> Int) {
        check((0 until panel.width).all { alpha(it, gap.y) == 0 })
        check(alpha(gap.x, panel.mainBounds.centerY.toInt()) > 0)
        check(alpha(gap.x, panel.progress.bounds.centerY.toInt()) > 0)
    }
    val image = BufferedImage(panel.width, panel.height, BufferedImage.TYPE_INT_ARGB_PRE)
    val g = image.createGraphics()
    try { panel.paint(g) } finally { g.dispose() }
    verify { x, y -> image.getRGB(x, y) ushr 24 }
    IslandGpuScene().use { scene ->
        Surface.makeRasterN32Premul(panel.width, panel.height).use { surface ->
            surface.canvas.clear(0)
            scene.paint(surface.canvas, panel.gpuFrame(), panel.frame())
            Bitmap().use { pixels ->
                check(pixels.allocN32Pixels(panel.width, panel.height))
                check(surface.readPixels(pixels, 0, 0))
                verify { x, y -> pixels.getColor(x, y) ushr 24 }
            }
        }
    }
}
