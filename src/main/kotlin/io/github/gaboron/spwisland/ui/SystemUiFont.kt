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
    private data class DerivedKey(val style: Int, val size: Float)
    private data class LyricKey(val family: String, val weight: Int, val size: Float)
    private data class FallbackKey(val weight: Int, val size: Float)
    private val ANCHORS = arrayOf(
        100 to TextAttribute.WEIGHT_EXTRA_LIGHT,
        300 to TextAttribute.WEIGHT_LIGHT,
        350 to TextAttribute.WEIGHT_DEMILIGHT,
        400 to TextAttribute.WEIGHT_REGULAR,
        500 to TextAttribute.WEIGHT_MEDIUM,
        700 to TextAttribute.WEIGHT_BOLD,
        900 to TextAttribute.WEIGHT_HEAVY
    )
    private val derived = object : LinkedHashMap<DerivedKey, Font>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DerivedKey, Font>) = size > 64
    }
    private val glyphFallbacks = object : LinkedHashMap<DerivedKey, Font>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DerivedKey, Font>) = size > 64
    }
    private val lyricCache = object : LinkedHashMap<LyricKey, Font>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LyricKey, Font>) = size > 32
    }
    private val lyricFallbackCache = object : LinkedHashMap<FallbackKey, Font>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<FallbackKey, Font>) = size > 32
    }
    private val glyphFaces = object : LinkedHashMap<GlyphKey, Font?>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<GlyphKey, Font?>) = size > 512
    }
    private val loaded = object : LinkedHashMap<WindowsFont, Font?>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<WindowsFont, Font?>) = size > 64
    }

    fun derive(style: Int, size: Float): Font {
        val key = DerivedKey(style, size)
        synchronized(derived) { derived[key]?.let { return it } }
        val font = bundledMiSans.deriveFont(style, size)
        return synchronized(derived) { derived.getOrPut(key) { font } }
    }

    fun lyric(family: String, weight: LyricFontWeight, size: Float): Font {
        val trimmed = family.trim()
        if (trimmed.isEmpty()) return lyricFallback(weight, size)
        val key = LyricKey(trimmed, weight.value, size)
        synchronized(lyricCache) { lyricCache[key]?.let { return it } }
        val font = WindowsEngine.matchFont(trimmed, weight.value, byGlyph = false, italic = false)
            ?.load()?.deriveFont(size) ?: lyricFallback(weight, size)
        return synchronized(lyricCache) { lyricCache.getOrPut(key) { font } }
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
        val key = FallbackKey(weight.value, size)
        synchronized(lyricFallbackCache) { lyricFallbackCache[key]?.let { return it } }
        val upper = ANCHORS.indexOfFirst { it.first >= weight.value }.coerceAtLeast(0)
        val high = ANCHORS[upper]
        val low = ANCHORS[(upper - 1).coerceAtLeast(0)]
        val fraction = if (high.first == low.first) 0f else
            (weight.value - low.first).toFloat() / (high.first - low.first)
        val awtWeight = low.second + (high.second - low.second) * fraction
        val font = bundledMiSans.deriveFont(mapOf(TextAttribute.WEIGHT to awtWeight,
            TextAttribute.SIZE to size))
        return synchronized(lyricFallbackCache) { lyricFallbackCache.getOrPut(key) { font } }
    }

    fun glyphFallback(reference: Font): Font {
        val key = DerivedKey(reference.style, reference.size2D)
        synchronized(glyphFallbacks) { glyphFallbacks[key]?.let { return it } }
        val font = Font(Font.SANS_SERIF, reference.style, 1).deriveFont(reference.size2D)
        return synchronized(glyphFallbacks) { glyphFallbacks.getOrPut(key) { font } }
    }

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
