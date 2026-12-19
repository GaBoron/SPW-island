// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.LyricFontWeight
import io.github.gaboron.spwisland.platform.WindowsEngine
import java.util.Locale

internal fun checkFontPreview() {
    val settings = IslandSettings()
    val bold = checkNotNull(WindowsEngine.matchFont("Segoe UI", 700, byGlyph = false, italic = false))
    check(WindowsEngine.matchFont(bold.name, 700, byGlyph = false, italic = false) == bold)
    val font = SystemUiFont.lyric("Segoe UI", LyricFontWeight.BOLD, 22f)
    check(font.getFontName(Locale.ROOT).equals(bold.name, ignoreCase = true))
    check(WindowsEngine.matchFont("MissingFont-942e808c", 400, byGlyph = false, italic = false) == null)
    val cluster = "a\u0301"
    val fallback = checkNotNull(SystemUiFont.installedGlyphFallback(cluster, font))
    check(fallback.canDisplayUpTo(cluster) == -1)
    check(WindowsEngine.matchFont("\uDBFF\uDFFF", 400, byGlyph = true, italic = false) == null)
    fun FontPreview.frame(weight: Int = 400, translation: String = "一闪一闪亮晶晶", dpi: Int = 96): ByteArray {
        val w = 560 * dpi / 96
        val h = 160 * dpi / 96
        val pixels = render("", weight, "Twinkle, twinkle, little star", translation, w, h, dpi)
        check(pixels.size == w * h * 4)
        check((3 until pixels.size step 4).any { pixels[it].toInt() != 0 })
        return pixels
    }
    val initial = FontPreview(settings).use { preview ->
        val frame = preview.frame()
        check(!frame.contentEquals(preview.frame(translation = "")))
        check(!frame.contentEquals(preview.frame(weight = 700)))
        preview.frame(dpi = 144)
        frame
    }
    FontPreview(settings).use { check(initial.contentEquals(it.frame())) }
    println("DirectWrite font selection, cluster fallback and offline preview checks passed")
}
