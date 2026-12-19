// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.LyricFontWeight
import io.github.gaboron.spwisland.platform.WindowsEngine
import io.github.gaboron.spwisland.platform.WindowsFont
import java.awt.Font
import java.awt.font.TextAttribute
import java.io.File
import java.util.Locale

/** Match Windows faces in DirectWrite. TextLayout only needs the selected AWT font. */
internal object SystemUiFont {
    private data class GlyphKey(val text: String, val style: Int)
    private val glyphFaces = object : LinkedHashMap<GlyphKey, Font?>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<GlyphKey, Font?>) = size > 512
    }
    private val loaded = object : LinkedHashMap<WindowsFont, Font?>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<WindowsFont, Font?>) = size > 64
    }

    fun derive(style: Int, size: Float): Font = bundledMiSans.deriveFont(style, size)

    fun lyric(family: String, weight: LyricFontWeight, size: Float): Font {
        if (family.isBlank()) return lyricFallback(weight, size)
        return WindowsEngine.matchFont(family.trim(), weight.value, byGlyph = false, italic = false)
            ?.load()?.deriveFont(size) ?: lyricFallback(weight, size)
    }

    private fun WindowsFont.load(): Font? {
        synchronized(loaded) { if (loaded.containsKey(this)) return loaded[this] }
        // Reuse the system face when visible to AWT. A failed name lookup silently returns Dialog.
        val system = Font(name, Font.PLAIN, 1)
        val face = when {
            system.getFontName(Locale.ROOT).equals(name, ignoreCase = true) -> system
            file.isEmpty() -> null
            else -> runCatching { Font.createFonts(File(file)).getOrNull(index) }.getOrNull()
        }
        synchronized(loaded) { loaded[this] = face }
        return face
    }

    private val bundledMiSans by lazy {
        val resource = "/fonts/MiSansVF.ttf"
        val stream = checkNotNull(SystemUiFont::class.java.getResourceAsStream(resource)) {
            "内置字体资源缺失：$resource"
        }
        stream.use { Font.createFont(Font.TRUETYPE_FONT, it) }
    }

    fun lyricFallback(weight: LyricFontWeight, size: Float): Font {
        val anchors = listOf(
            100 to TextAttribute.WEIGHT_EXTRA_LIGHT,
            300 to TextAttribute.WEIGHT_LIGHT,
            350 to TextAttribute.WEIGHT_DEMILIGHT,
            400 to TextAttribute.WEIGHT_REGULAR,
            500 to TextAttribute.WEIGHT_MEDIUM,
            700 to TextAttribute.WEIGHT_BOLD,
            900 to TextAttribute.WEIGHT_HEAVY
        )
        val upper = anchors.indexOfFirst { it.first >= weight.value }.coerceAtLeast(0)
        val high = anchors[upper]
        val low = anchors[(upper - 1).coerceAtLeast(0)]
        val fraction = if (high.first == low.first) 0f else
            (weight.value - low.first).toFloat() / (high.first - low.first)
        val awtWeight = low.second + (high.second - low.second) * fraction
        return bundledMiSans.deriveFont(mapOf(TextAttribute.WEIGHT to awtWeight,
            TextAttribute.SIZE to size))
    }

    fun glyphFallback(reference: Font): Font =
        Font(Font.SANS_SERIF, reference.style, 1).deriveFont(reference.size2D)

    fun installedGlyphFallback(text: String, reference: Font): Font? {
        val key = GlyphKey(text, reference.style)
        synchronized(glyphFaces) {
            if (glyphFaces.containsKey(key)) return glyphFaces[key]?.deriveFont(reference.size2D)
        }
        val face = WindowsEngine.matchFont(text, if (reference.isBold) 700 else 400,
            byGlyph = true, italic = reference.isItalic)?.load()?.takeIf { it.canDisplayUpTo(text) < 0 }
        synchronized(glyphFaces) { glyphFaces[key] = face }
        return face?.deriveFont(reference.size2D)
    }
}
