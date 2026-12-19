// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.ui.IslandPalette
import org.jetbrains.skia.*
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.Library
import org.jetbrains.skiko.graphicapi.DirectXOffscreenContext
import javax.swing.SwingUtilities
import kotlin.math.abs

@OptIn(ExperimentalSkikoApi::class)
internal fun checkArtworkFlow(gpu: Boolean = false) {
    val settings = IslandSettings(backgroundStyle = IslandBackgroundStyle.fromStorage("artwork_flow"), opacity = 80)
    check(settings.animateArtworkFlow && settings.desktopBackdrop == null)
    check(!settings.copy(lowPerformance = true).animateArtworkFlow)
    SwingUtilities.invokeAndWait {
        Library.load()
        if (gpu) DirectXOffscreenContext().use { device -> FlowFrames(settings, device.directContext).use { it.verify() } }
        else FlowFrames(settings, null).use { it.verify() }
    }
    println("Standard artwork flow, crop, motion, fades, progress and static fallback passed (GPU=$gpu)")
}

private class FlowFrames(private val settings: IslandSettings, private val context: DirectContext?) : AutoCloseable {
    private var now = 0L
    private val panel = materialPanel().apply { setSize(320, 56) }
    private val frame = panel.gpuFrame()
    private val hover = panel.frame()
    private val surface = if (context == null) Surface.makeRasterN32Premul(320, 56) else
        Surface.makeRenderTarget(context, true, ImageInfo(320, 56, ColorType.BGRA_8888, ColorAlphaType.PREMUL))
    private val resources = IslandGpuResources()
    private val background = IslandGpuBackground(resources) { now }
    private val pixels = Bitmap().apply { check(allocN32Pixels(320, 56)) }

    fun render(ms: Long, cover: CoverArtwork?, fill: Boolean = false, low: Boolean = false): List<Int> {
        now = ms * 1_000_000L
        val options = settings.copy(lowPerformance = low)
        val next = frame.copy(settings = options,
            snapshot = frame.snapshot.copy(metadata = TrackMetadata(1000, cover = cover)),
            progressMode = if (fill) BackgroundProgressMode.FILL else BackgroundProgressMode.OFF,
            progressOpacity = 1.0)
        surface.canvas.clear(0)
        background.draw(surface.canvas, next, hover, IslandPalette.from(options, null), null, context)
        check(background.flowFailure == null) { background.flowFailure.orEmpty() }
        check(!background.waitingForCrop && surface.readPixels(pixels, 0, 0))
        check(pixels.getColor(0, 0) == 0)
        return (32..288 step 16).map { x -> pixels.getColor(x, 28).also { check(it ushr 24 in 203..205) } }
    }

    override fun close() {
        pixels.close()
        background.close()
        resources.close()
        surface.close()
        panel.close()
    }
}

private fun FlowFrames.verify() {
    fun change(first: List<Int>, second: List<Int>) = first.indices.maxOf { i ->
        (0..16 step 8).maxOf { shift ->
            abs((first[i] shr shift and 255) - (second[i] shr shift and 255))
        }
    }
    val art = CoverArtwork(2, 2, intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW))
    val initial = render(0, art)
    val moved = render(3500, art)
    check(change(initial, moved) > 20)
    check(change(moved, render(3516, art)) <= 5)
    val plain = render(3550, art)
    val filled = render(3550, art, fill = true)
    check(change(plain.take(6), filled.take(6)) > 10 && plain.takeLast(6) == filled.takeLast(6))

    // The standard flow takes a square center crop. Full-frame sampling would include red and blue.
    val wide = CoverArtwork(48, 16, IntArray(48 * 16) {
        when (it % 48) { in 0..15 -> Color.RED; in 16..31 -> Color.WHITE; else -> Color.BLUE }
    })
    check(change(plain, render(3550, wide)) <= 2)
    val middle = render(4450, wide)
    check(change(middle, render(4450, art)) <= 5)
    render(5000, wide)
    val gray = render(7000, wide)
    check(gray.all { abs((it and 255) - (it shr 16 and 255)) <= 3 && (it and 255) in 70..100 })
    check(change(gray, render(7000, null)) <= 2)
    render(7600, null)
    check(change(render(9600, null), render(13100, null)) > 8)
    val still = render(14000, art, low = true)
    check(still.distinct().size == 1 && still == render(16000, art, low = true))
    check(change(initial, render(18000, art)) <= 2)
}
