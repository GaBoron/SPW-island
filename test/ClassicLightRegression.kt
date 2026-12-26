// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.platform.LocalTrackMetadata
import java.awt.Font
import java.awt.Rectangle
import java.awt.font.TextHitInfo
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import javax.swing.SwingUtilities

private fun checkCoverFamilies() {
    fun dominant(vararg pixels: Long): Int? {
        val image = BufferedImage(pixels.size, 1, BufferedImage.TYPE_INT_ARGB)
        val data = IntArray(pixels.size) { pixels[it].toInt() }
        image.setRGB(0, 0, pixels.size, 1, data, 0, pixels.size)
        val png = ByteArrayOutputStream()
        check(ImageIO.write(image, "png", png))
        val metadata = LocalTrackMetadata.fromArtwork(10, png.toByteArray())
        check(checkNotNull(metadata.cover).argb.contentEquals(data))
        return metadata.coverRgb
    }
    check(dominant(0x7fffffff, 0x00000000) == null)
    check(dominant(0x80ff0000, 0xff808080, 0xff808080) == 0xffff0000.toInt())
    check(dominant(0xffff0010, 0xffff1000, 0xff00ff00) == 0xffff0808.toInt())
    check(dominant(0xff000000, 0xff999999, 0xffffffff) == 0xff999999.toInt())
    check(dominant(0xff000000, 0xffffffff) == 0xff7f7f7f.toInt())
}

internal fun checkClassicLight() {
    checkCoverFamilies()
    checkKaraokeBoundary()
    val style = IslandBackgroundStyle.fromStorage("classic_light")
    check(style == IslandBackgroundStyle.CLASSIC_LIGHT)
    val light = IslandSettings(backgroundStyle = style, sideContent = SideContent.NONE,
        backgroundProgress = BackgroundProgressMode.FILL)
    check(light.desktopBackdrop == null && light.copy(lowPerformance = true).desktopBackdrop == null)
    val tinted = light.copy(backgroundStyle = IslandBackgroundStyle.fromStorage("classic_light_color"), coverColor = true)
    check(tinted.backgroundStyle == IslandBackgroundStyle.CLASSIC_LIGHT_COLOR)
    check(IslandBackgroundStyle.fromStorage("classic_color") == IslandBackgroundStyle.CLASSIC_COLOR)
    for (cover in listOf(null, 0x000000, 0xffffff, 0xff0000, 0x00ff00, 0x0000ff)) {
        val palette = IslandPalette.from(tinted, cover)
        check(IslandPalette.from(tinted, cover) === palette)
        val background = palette.background
        check(minOf(background.red, background.green, background.blue) >= 220)
        for (color in listOf(palette.lyric, palette.spectrum)) {
            check(maxOf(color.red, color.green, color.blue) < 100)
        }
    }
    val transparent = IslandPalette.from(light.copy(opacity = 35), null)
    check(checkNotNull(transparent.colors(transparent.lyric).outline).red > 230)
    SwingUtilities.invokeAndWait {
        IslandPanel(object : PlaybackActions {
            override fun previous() {}
            override fun toggle() {}
            override fun next() {}
        }).use { panel ->
            panel.setSize(320, 96)
            panel.animatedWidth = 320.0
            panel.animatedHeight = 96.0
            val line = LyricLine(0, 1000, "MMMM", "歌词翻译", listOf(Word(0, 400, "MM"), Word(600, 1000, "MM")))
            panel.snapshot = PlaybackSnapshot(Track("Track", "", ""), line, 500, true,
                PlaybackStatus.READY, TrackMetadata(1000), listOf(line))
            checkBassContour(panel, light)
            for (low in listOf(false, true)) {
                panel.settings = light.copy(lowPerformance = low)
                repeat(3) { panel.updateProgressTransition(.25) }
                checkControlPixels(panel) { pixel ->
                    val played = pixel(80, 48)
                    val remaining = pixel(240, 48)
                    check(played ushr 24 == remaining ushr 24 && remaining ushr 24 in 244..245)
                    check((remaining and 255) > 240)
                    if (low) check(played == remaining) else check((played and 255) in 210..235)
                    fun darkest(xs: IntRange, ys: IntRange) = xs.minOf { x -> ys.minOf { y -> pixel(x, y) and 255 } }
                    check(darkest(100..157, 12..47) < 80) { "Missing dark karaoke highlight" }
                    check(darkest(163..220, 12..47) in 85..150) { "Unplayed lyrics lost contrast" }
                    check(darkest(100..220, 53..85) < 155) { "Missing dark translation" }
                }
            }
        }
    }
    println("Classic light palette, cover accents, karaoke, translation and progress passed in Skia")
}

private fun checkBassContour(panel: IslandPanel, light: IslandSettings) {
    val rest = Rectangle(20, 20, 320, 96)
    for (notch in listOf(false, true)) {
        panel.settings = light.copy(notch = notch, bassVibration = true)
        panel.place(rest, 0.0)
        val initial = panel.frame().shape.bounds2D
        val content = panel.gpuFrame().content
        val motion = IslandBassMotion()
        var peakPixels = 0
        repeat(16) {
            val pulse = motion.update(if (it < 4) .7f else 0f, 1.0 / 60)
            panel.place(rest, pulse)
            val shape = panel.frame().shape.bounds2D
            val text = panel.gpuFrame().content
            check(text.copy(x = text.x + (panel.x - rest.x), y = text.y + (panel.y - rest.y)) == content)
            check(kotlin.math.abs(shape.centerX + panel.x - rest.x - initial.centerX) < .001)
            check(kotlin.math.abs(shape.width - initial.width - 2 * pulse) < .001)
            val top = if (notch) 0.0 else pulse
            check(kotlin.math.abs(shape.minY + panel.y - rest.y - initial.minY + top) < .001)
            check(kotlin.math.abs(shape.maxY + panel.y - rest.y - initial.maxY - pulse) < .001)
            checkControlPixels(panel) { pixel ->
                val bottom = (0 until panel.height).last { y -> pixel(panel.width / 2, y) ushr 24 > 100 }
                peakPixels = maxOf(peakPixels, panel.y + bottom - rest.y - rest.height + 1)
            }
        }
        check(peakPixels >= 5 && panel.bounds == rest)
    }
}

private fun checkKaraokeBoundary() {
    val placement = LyricTextPlacement()
    for (text in listOf("abc", "אבג")) {
        val shaped = LyricTypography.shape(text, Font("Dialog", Font.PLAIN, 28))
        val cells = listOf(Word(0, 100, text.take(1)), Word(100, 100, text.substring(1, 2)),
            Word(130, 180, text.takeLast(1)))
        fun at(time: Long) = placement.calculate(shaped, text, cells, time, 0f, 14f, true, false).boundary
        fun caret(index: Int) = shaped.layout.getCaretInfo(TextHitInfo.leading(index))[0]
        check(at(50) == caret(0) + (caret(1) - caret(0)) * .5f)
        check(at(100) == caret(2))
        check(at(180) == shaped.right)
        check(at(0) == caret(0))
    }
}
