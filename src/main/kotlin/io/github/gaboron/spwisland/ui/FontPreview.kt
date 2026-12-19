// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.longtone.LongToneAnalysis
import io.github.gaboron.spwisland.ui.gpu.IslandGpuFrame
import io.github.gaboron.spwisland.ui.gpu.IslandGpuScene
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import java.awt.Rectangle

/** A single offscreen frame of the playback scene. No window, capture or animation scheduler. */
internal class FontPreview(private val current: IslandSettings) : AutoCloseable {
    private val scene = IslandGpuScene()
    private val layouts = IslandLyricsLayout.Cache()
    private val longTones = LongToneAnalysis()

    fun render(family: String, weight: Int, primary: String, translation: String,
               width: Int, height: Int, dpi: Int): ByteArray {
        require(width in 1..4096 && height in 1..2048 && dpi > 0)
        val scale = dpi / 96f
        val options = current.copy(fontFamily = family, fontWeight = LyricFontWeight(weight))
        val line = LyricLine(0, 10_000, primary.ifBlank { " " }, translation.takeIf(String::isNotBlank), emptyList())
        val track = Track("Twinkle, Twinkle, Little Star", "Traditional", "")
        val snapshot = PlaybackSnapshot(track, line, 3000, true, PlaybackStatus.READY, lyrics = listOf(line))
        val layout = layouts.forSnapshot(snapshot, options)
        val bounds = layout.size(minOf(options.maxWidth, (width / scale).toInt().coerceAtLeast(1)))
        val content = IslandContentGeometry.from(Rectangle(bounds), bounds.width.toDouble(), bounds.height.toDouble(),
            IslandAnchor.TOP_CENTER, options.notch, options.cornerRoundness)
        val frame = IslandGpuFrame(bounds.width, bounds.height, content, null, options, snapshot, null,
            layout, null, longTones, floatArrayOf(.35f, .7f, .5f, .8f), 1.0, BackgroundProgressMode.OFF,
            0.0, null, null, emptyList(), null, null, null, false)
        val hover = IslandHoverGeometry.frame(bounds.width, bounds.height, options.notch, options.cornerRoundness,
            IslandHoverMotion.Pose.SHOWN)
        return Surface.makeRasterN32Premul(width, height).use { surface ->
            val canvas = surface.canvas
            canvas.clear(0)
            canvas.translate((width - bounds.width * scale) / 2, (height - bounds.height * scale) / 2)
            canvas.scale(scale, scale)
            scene.paint(canvas, frame, hover)
            Bitmap().use { pixels ->
                check(pixels.allocN32Pixels(width, height) && surface.readPixels(pixels, 0, 0))
                checkNotNull(pixels.readPixels())
            }
        }
    }

    override fun close() = scene.close()
}
