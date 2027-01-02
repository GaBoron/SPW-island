// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Font
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import java.awt.font.TextLayout
import java.awt.geom.AffineTransform
import java.text.AttributedString
import java.text.BreakIterator
import java.util.Locale

/** Shared shaping from the bundled font for identical measurement and drawing. */
object LyricTypography {
    val context = FontRenderContext(AffineTransform(), true, true)
    private data class Key(val text: String, val font: Font, val fallbackFont: Font)
    private val layouts = object : LinkedHashMap<Key, ShapedText>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, ShapedText>) = size > 96
    }

    fun shape(text: String, font: Font,
              fallbackFont: Font = SystemUiFont.derive(font.style, font.size2D),
              cache: Boolean = true): ShapedText {
        val key = if (cache) Key(text, font, fallbackFont) else null
        if (key != null) synchronized(layouts) { layouts[key]?.let { return it } }
        require(text.isNotEmpty())
        val glyphFallbackFont = SystemUiFont.glyphFallback(fallbackFont)
        val attributed = AttributedString(text)
        val breaks = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
        var start = breaks.first()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            val cluster = text.substring(start, end)
            val selectedFont = when {
                font.canDisplayUpTo(cluster) < 0 -> font
                fallbackFont.canDisplayUpTo(cluster) < 0 -> fallbackFont
                glyphFallbackFont.canDisplayUpTo(cluster) < 0 -> glyphFallbackFont
                else -> SystemUiFont.installedGlyphFallback(cluster, glyphFallbackFont) ?: fallbackFont
            }
            attributed.addAttribute(TextAttribute.FONT, selectedFont, start, end)
            start = end
            end = breaks.next()
        }
        val shaped = ShapedText(TextLayout(attributed.iterator, context))
        return if (key != null) synchronized(layouts) { layouts.getOrPut(key) { shaped } } else shaped
    }
}

class ShapedText(val layout: TextLayout) {
    val outline by lazy { layout.getOutline(null) }
    // Include ink overhangs as well as advances; ceil is applied only at the window boundary.
    val left: Float
    val right: Float
    val width: Float
    val top: Float
    val height: Float

    init {
        val bounds = layout.bounds
        left = minOf(0f, bounds.minX.toFloat())
        right = maxOf(layout.advance, bounds.maxX.toFloat())
        width = right - left
        top = bounds.minY.toFloat()
        height = bounds.maxY.toFloat() - top
    }
}
