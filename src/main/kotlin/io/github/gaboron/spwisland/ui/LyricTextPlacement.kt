// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.Word
import io.github.gaboron.spwisland.platform.WindowsEngine
import java.awt.font.TextHitInfo
import java.awt.geom.Rectangle2D
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer

/** Per-renderer timing cache. AWT owns bidi caret positions and logical highlight bounds. */
internal class LyricTextPlacement {
    class Placement(var origin: Float = 0f, var boundary: Float = 0f, var lightweight: Boolean = false,
                    var geometry: List<WordGeometry.Cell>? = null)

    private class Line(val words: List<Word>, val shaped: ShapedText) {
        val timings: LongBuffer = ByteBuffer.allocateDirect(Math.multiplyExact(words.size, 3 * Long.SIZE_BYTES))
            .order(ByteOrder.nativeOrder()).asLongBuffer()
        private var left = -1
        private var right = -1
        private var from = 0f
        private var to = 0f
        private var highlightIndex = -1
        private lateinit var highlight: Rectangle2D
        private var geometrySettled = false
        private var cachedGeometry: List<WordGeometry.Cell>? = null

        init {
            WindowsEngine.ensureLoaded()
            var offset = 0L
            for (word in words) {
                offset += word.text.length
                timings.put(word.startMs).put(word.endMs).put(offset)
            }
        }

        fun geometry(text: String): List<WordGeometry.Cell>? {
            if (geometrySettled) return cachedGeometry
            if (text.length > 2_048 || words.size > WordGeometry.MAX_CELLS) {
                geometrySettled = true
                return null
            }
            val ready = WordGeometry.ready(shaped, text, words)
            if (ready != null) {
                cachedGeometry = ready
                geometrySettled = true
            }
            return ready
        }

        private fun caret(offset: Int): Float {
            val count = shaped.layout.characterCount
            val hit = if (offset >= count) TextHitInfo.trailing(count - 1) else TextHitInfo.leading(offset)
            return shaped.layout.getCaretInfo(hit)[0]
        }

        fun boundary(start: Int, end: Int, fraction: Float): Float {
            if (left != start || right != end) {
                from = caret(start)
                to = caret(end)
                left = start
                right = end
            }
            return from + (to - from) * fraction
        }

        fun highlightBounds(index: Int, start: Int, end: Int): Rectangle2D {
            if (highlightIndex != index) {
                highlight = shaped.layout.getLogicalHighlightShape(start, end).bounds2D
                highlightIndex = index
            }
            return highlight
        }
    }

    private val lines = ArrayList<Line>(8)
    private val segment = DoubleArray(3)
    private val result = Placement()
    private external fun activeWord(timings: LongBuffer, time: Long, lightweight: Boolean, out: DoubleArray): Int

    private fun line(words: List<Word>, shaped: ShapedText): Line {
        val index = lines.indexOfFirst { it.words === words && it.shaped === shaped }
        if (index == 0) return lines[0]
        val found = if (index > 0) lines.removeAt(index) else Line(words, shaped)
        if (lines.size == 8) lines.removeAt(7)
        lines.add(0, found)
        return found
    }

    fun calculate(shaped: ShapedText, text: String, words: List<Word>, position: Long,
                  x: Float, available: Float, karaoke: Boolean, detailed: Boolean): Placement {
        val hasWords = words.isNotEmpty()
        val lightweight = karaoke && hasWords && !detailed
        val overflow = (shaped.width - available).coerceAtLeast(0f)
        val cachedLine = if (hasWords && (karaoke || overflow > 0f)) line(words, shaped) else null
        val geometry = if (karaoke && hasWords && detailed) cachedLine?.geometry(text) else null
        var boundary = shaped.left
        var activeX = if (shaped.layout.isLeftToRight) 0f else shaped.width
        if (cachedLine != null && (lightweight || overflow > 0f)) {
            val index = activeWord(cachedLine.timings, position, lightweight, segment)
            if (lightweight) {
                boundary = if (index < 0 || segment[0] >= text.length) shaped.right
                    else cachedLine.boundary(segment[0].toInt(), segment[1].toInt().coerceAtMost(text.length), segment[2].toFloat())
                activeX = if (shaped.layout.isLeftToRight) boundary - shaped.left else shaped.right - boundary
            } else if (index >= 0) {
                val bounds = geometry?.get(index)?.bounds ?: cachedLine.highlightBounds(
                    index, segment[0].toInt(), segment[1].toInt())
                activeX = (bounds.x + bounds.width * segment[2]).toFloat()
            }
        }
        val scroll = if (hasWords) (activeX - available * .65).coerceIn(0.0, overflow.toDouble()).toFloat()
            else if (overflow > 0) (position.coerceAtLeast(0) / 45.0).coerceAtMost(overflow.toDouble()).toFloat() else 0f
        result.origin = (if (overflow == 0f) x + (available - shaped.width) / 2 else x - scroll) - shaped.left
        result.boundary = boundary
        result.lightweight = lightweight
        result.geometry = geometry
        return result
    }
}
