// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.ui.*
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color
import org.jetbrains.skia.Surface
import javax.swing.SwingUtilities

private val blurSettings = IslandSettings(backgroundStyle = IslandBackgroundStyle.GAUSSIAN_BLUR, opacity = 50)

internal fun checkGaussianBlur() {
    check(IslandBackgroundStyle.fromStorage("gaussian_blur") == blurSettings.desktopBackdrop)
    check(blurSettings.copy(lowPerformance = true).desktopBackdrop == null)
    check(IslandSettings().desktopBackdrop == null)
    check(IslandBackgroundStyle.fromStorage("liquid_glass") == IslandBackgroundStyle.LIQUID_GLASS)
    check(IslandBackgroundStyle.fromStorage("unknown") == IslandBackgroundStyle.CLASSIC)
    SwingUtilities.invokeAndWait {
        materialPanel().use { panel ->
            IslandGpuResources().use { resources ->
                IslandGpuBackground(resources).use { background ->
                    checkForeground(background, panel)
                }
            }
        }
    }
    println("Gaussian backdrop settings, tint, border, playback fill and classic fallback checks passed")
}

internal fun materialPanel() = IslandPanel(object : PlaybackActions {
    override fun previous() {}
    override fun toggle() {}
    override fun next() {}
}).apply {
    setSize(320, 96)
    settings = blurSettings
    snapshot = PlaybackSnapshot(Track("Track", "", ""), null, 500, true,
        PlaybackStatus.READY, TrackMetadata(1000))
}

// DWM owns the pixels below this layer. Both sides of the fill must let them through equally.
private fun checkForeground(background: IslandGpuBackground, panel: IslandPanel) {
    val palette = IslandPalette.from(panel.settings, null)
    val frame = panel.gpuFrame(nativeBlur = true).copy(progressMode = BackgroundProgressMode.FILL, progressOpacity = 1.0)
    Surface.makeRasterN32Premul(frame.width, frame.height).use { target ->
        Bitmap().use { bitmap ->
            check(bitmap.allocN32Pixels(frame.width, frame.height))
            fun render(next: IslandGpuFrame, colors: IslandPalette = palette) {
                target.canvas.clear(Color.TRANSPARENT)
                check(!background.draw(target.canvas, next, panel.frame(), colors, null, null))
                check(!background.waitingForCrop)
                check(target.readPixels(bitmap, 0, 0))
            }
            render(frame)
            val filled = bitmap.getColor(80, 48)
            val plain = bitmap.getColor(240, 48)
            check(filled ushr 24 == plain ushr 24 && plain ushr 24 in 63..64)
            check((filled and 255) > (plain and 255))
            check(bitmap.getColor(0, 0) == Color.TRANSPARENT)
            for (x in listOf(120, 200)) {
                check((bitmap.getColor(x, 1) and 255) > 60) { "Missing bright rim at x=$x" }
                check((bitmap.getColor(x, 2) ushr 24) > (plain ushr 24))
            }
            val line = frame.copy(progressMode = BackgroundProgressMode.TOP_LINE)
            render(line)
            val full = bitmap.getColor(120, 1) and 255
            val unplayed = bitmap.getColor(200, 1) and 255
            check(full > unplayed)
            val original = checkNotNull(bitmap.readPixels())
            render(line.copy(progressOpacity = .4))
            check((bitmap.getColor(120, 1) and 255) < full)
            render(line, palette.copy(lyric = java.awt.Color.RED))
            val played = bitmap.getColor(120, 1)
            check((played ushr 16 and 255) > (played and 255))
            render(line.copy(snapshot = frame.snapshot.copy(positionMs = 850)))
            check((bitmap.getColor(200, 1) and 255) > unplayed)
            render(line)
            check(original.contentEquals(checkNotNull(bitmap.readPixels())))
            render(panel.gpuFrame())
            check(bitmap.getColor(240, 48) ushr 24 == 127)
            check((bitmap.getColor(200, 1) and 255) < 30)
        }
    }
}
