// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.performance
import java.awt.Point
import java.awt.Rectangle
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities

internal fun checkHoverIdle() {
    val region = Rectangle(100, 100, 280, 58)
    val inside = Point(130, 125)
    val outside = Point(90, 125)
    for (notch in listOf(false, true)) {
        val hover = IslandHoverVisibility()
        fun step(mouse: Point?) = hover.update(true, mouse, region, 1.0 / 60, false, notch)
        repeat(8) { step(inside) }
        check(!hover.canIdle(true, inside))
        val reversed = step(outside)
        check(reversed.animating && reversed.reveal in 0.01..0.99)
        repeat(45) { step(outside) }
        check(step(outside).fullyShown)
        repeat(30) { step(inside) }
        check(hover.canIdle(true, inside))
        check(!hover.canIdle(false, inside) && !hover.canIdle(true, null) && !hover.canIdle(true, outside))
        check(!hover.shouldRender(show = false, windowVisible = true, animate = true))

        val warm = step(if (notch) null else outside)
        check(warm.reveal == 0.0 && warm.animating && !hover.canIdle(true, inside))
        val frame = IslandHoverGeometry.frame(280, 58, notch, 95, warm)
        check(frame.opacity == 0.0 && frame.shape.bounds.width >= 270)
        val reveal = List(42) { step(outside).reveal }
        check(reveal.first() > 0.0 && reveal.max() > 1.0 && reveal.last() == 1.0)
    }

    val instant = IslandHoverVisibility()
    check(instant.update(true, inside, region, .05, true, false).fullyHidden)
    check(instant.canIdle(true, inside))
    check(instant.update(true, null, region, .05, true, false).fullyShown)
    SwingUtilities.invokeAndWait { checkTransparentFrames() }
    println("Hover idle, reversal, pointer loss, transparent clear and reveal checks passed")
}

private fun checkTransparentFrames() {
    val actions = object : PlaybackActions {
        override fun previous() {}
        override fun toggle() {}
        override fun next() {}
    }
    val settings = IslandSettings(autoHideOnHover = true)
    IslandPanel(actions) { throw it }.use { panel ->
        panel.settings = settings
        panel.setSize(280, 58)
        val surface = IslandSurface(panel)
        surface.setSize(panel.size)
        val image = BufferedImage(280, 58, BufferedImage.TYPE_INT_ARGB_PRE)
        val graphics = image.createGraphics()
        val hover = IslandHoverVisibility()
        val pointer = Point(140, 29)
        val region = panel.bounds
        val audio = mutableListOf<Boolean>()
        val capture = WindowSpectrumCapture { audio.add(it) }
        var now = 0L
        fun render(point: Point?) {
            surface.hoverPose = hover.update(true, point, region, 1.0 / 60, false, false)
            capture.update(settings, true, surface.hoverPose, now)
            surface.paint(graphics)
            now += 1_000_000_000L / 60
        }
        try {
            render(null)
            check(image.getRGB(140, 29) ushr 24 > 0)
            repeat(30) { render(pointer) }
            check(image.getRGB(0, 0, 280, 58, null, 0, 280).all { it == 0 })
            var redraws = 0
            surface.gpuRedraw = { redraws++ }
            repeat(60) {
                check(hover.canIdle(true, pointer))
                now += settings.performance.hiddenPointerIntervalNs
                capture.update(settings, true, surface.hoverPose, now)
                surface.paint(graphics) // An unsolicited Swing repaint cannot restart GPU capture.
            }
            check(redraws == 0 && audio == listOf(true, false))
            render(null)
            check(redraws == 1 && surface.hoverPose.reveal == 0.0)
            surface.gpuRedraw = null
            repeat(42) { render(null) }
            check(image.getRGB(140, 29) ushr 24 > 0 && audio.last())
            checkMaskCapacity(surface)
        } finally {
            graphics.dispose()
            surface.closeDiagnostics()
        }
    }
}

private fun checkMaskCapacity(surface: IslandSurface) {
    val mask = IslandAlphaMask()
    val normal = AffineTransform()
    val high = AffineTransform.getScaleInstance(2.0, 2.0)
    fun prepare(second: Long, height: Int, scale: AffineTransform = normal): Long {
        surface.renderCapacity.setSize(696, height)
        mask.prepare(surface.island, scale, second * 1_000_000_000L)
        return mask.capacityPixels
    }
    // The native parent keeps its peak even when the lyric returns to one line.
    surface.setSize(696, 600)
    val peak = prepare(0, 600, high)
    check(peak == 1408L * 1216)
    check(prepare(1, 250) == peak)
    check(prepare(59, 600, high) == peak)
    check(prepare(61, 250) == peak)
    check(prepare(120, 350) == peak)
    check(prepare(121, 250) == 704L * 384)
    check(prepare(200, 250) == 704L * 384)
    check(prepare(201, 600, high) == peak)
    mask.release()
    check(mask.capacityPixels == 0L)
}
