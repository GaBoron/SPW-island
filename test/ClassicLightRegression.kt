// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import javax.swing.SwingUtilities

internal fun checkClassicLight() {
    val style = IslandBackgroundStyle.fromStorage("classic_light")
    check(style == IslandBackgroundStyle.CLASSIC_LIGHT)
    val light = IslandSettings(backgroundStyle = style, sideContent = SideContent.NONE,
        backgroundProgress = BackgroundProgressMode.FILL)
    check(light.desktopBackdrop == null && light.copy(lowPerformance = true).desktopBackdrop == null)
    val tinted = light.copy(backgroundCoverColor = true, lyricCoverColor = true, spectrumCoverColor = true)
    for (cover in listOf(null, 0x000000, 0xffffff, 0xff0000, 0x00ff00, 0x0000ff)) {
        val palette = IslandPalette.from(tinted, cover)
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
            for (low in listOf(false, true)) {
                panel.settings = light.copy(lowPerformance = low)
                repeat(3) { panel.updateProgressTransition(.25) }
                checkControlRenderers(panel) { pixel ->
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
    println("Classic light palette, cover accents, karaoke, translation and progress passed in both renderers")
}
