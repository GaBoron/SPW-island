// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.ui.gpu.IslandGpuScene
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import java.awt.BasicStroke
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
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
    for (notch in listOf(false, true)) checkDropMotion(notch)
    checkStableCorners()
    checkQueuePlacement()
    SwingUtilities.invokeAndWait {
        checkControls(VerticalAnchor.TOP, notch = true, maxWidth = 640)
        checkControls(VerticalAnchor.CENTER, notch = false, maxWidth = 640)
        checkControls(VerticalAnchor.BOTTOM, notch = false, maxWidth = 280)
        checkQueueInteraction()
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

// Compare the rendered outline relative to its own bottom-left edge, independent of lyric placement.
private fun checkStableCorners() {
    fun corner(width: Int, height: Int, notch: Boolean, roundness: Int, expansion: Double): BooleanArray {
        val main = Rectangle(-1200, 0, width, height)
        val island = checkNotNull(ControlIsland.place(screen, main, VerticalAnchor.TOP, 640, expansion))
        val shape = IslandHoverGeometry.frame(width, height, notch, roundness,
            IslandHoverMotion.Pose.SHOWN, controls = island).shape
        val left = island.centerX - island.width / 2
        val bottom = shape.bounds2D.maxY
        return BooleanArray(40 * 40) { i -> shape.contains(left + i % 40 + .25, bottom - i / 40 - .25) }
    }
    for (roundness in listOf(0, 55, 95, 100)) {
        val reference = corner(480, 50, false, roundness, 1.0)
        check(reference.first() == (roundness == 0) && reference.last())
        for (notch in listOf(false, true)) {
            check(reference.contentEquals(corner(285, 74, notch, roundness, 1.0)))
            check(reference.contentEquals(corner(640, 130, notch, roundness, 1.07)))
            check(reference.contentEquals(corner(380, 62, notch, roundness, .8)))
        }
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
        checkInputRegion(surface, island)
        surface.closeDiagnostics()
        checkRenderedGap(panel, gap)

        val buttons = panel.components.filterIsInstance<JButton>().filter { it.isVisible }
        check(panel.gpuFrame().controls.map { it.icon } == listOf(PlaybackIcon.PREVIOUS, PlaybackIcon.PAUSE, PlaybackIcon.NEXT,
            PlaybackIcon.REPEAT_ALL))
        for (button in buttons) {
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

/** Hit testing must include the one-pixel outline even when the drop's winding reverses. */
private fun checkInputRegion(surface: IslandSurface, island: ControlIsland) {
    val panel = surface.island
    val original = panel.settings
    panel.setLocation(23, 11)
    for (radius in listOf(0, 95, 100)) {
        panel.settings = original.copy(cornerRoundness = radius)
        for (progress in listOf(.36, .5, .8, 1.0)) {
            panel.controlIsland = island.copy(expansion = progress)
            val shape = panel.frame().shape
            val edge = BasicStroke(2f).createStrokedShape(shape)
            val input = surface.inputRegion()
            val center = island.main.centerX
            val side = if (island.above) -1 else 1
            val base = if (island.above) island.main.y else island.main.maxY.toInt()
            for (dx in listOf(0, 10, 18, 40, 110)) {
                for (dy in -2..ControlIsland.EXTENT) {
                    val x = center + dx + .25
                    val y = base + side * (dy + .25)
                    val expected = shape.contains(x, y) || edge.contains(x, y)
                    check(input.contains(panel.x + x, panel.y + y) == expected) {
                        "Hit region mismatch at ($x, $y), roundness=$radius expansion=$progress"
                    }
                }
            }
        }
    }
    panel.setLocation(0, 0)
    panel.controlIsland = island
    panel.settings = original
}

private fun checkRenderedGap(panel: IslandPanel, gap: Point) {
    checkControlPixels(panel) { pixel ->
        check((0 until panel.width).all { pixel(it, gap.y) ushr 24 == 0 })
        check(pixel(gap.x, panel.mainBounds.centerY.toInt()) ushr 24 > 0)
        check(pixel(gap.x, panel.progress.bounds.centerY.toInt()) ushr 24 > 0)
        val pause = panel.gpuFrame().controls.single { it.icon == PlaybackIcon.PAUSE }.bounds
        val x = pause.centerX.toInt()
        val y = pause.centerY.toInt()
        check(pixel(x - 3, y) == pixel(x + 3, y) && pixel(x, y) != pixel(x - 3, y)) {
            "The pause icon must render two separate bars"
        }
    }
}

internal fun checkControlPixels(panel: IslandPanel, verify: ((Int, Int) -> Int) -> Unit) {
    IslandGpuScene().use { scene ->
        Surface.makeRasterN32Premul(panel.width, panel.height).use { surface ->
            surface.canvas.clear(0)
            scene.paint(surface.canvas, panel.gpuFrame(), panel.frame())
            Bitmap().use { pixels ->
                check(pixels.allocN32Pixels(panel.width, panel.height))
                check(surface.readPixels(pixels, 0, 0))
                verify(pixels::getColor)
            }
        }
    }
}
