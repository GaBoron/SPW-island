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
    data class Placement(val origin: Float, val boundary: Float, val lightweight: Boolean,
                         val geometry: List<WordGeometry.Cell>?)

    private class Line(val words: List<Word>, val shaped: ShapedText) {
        val timings: LongBuffer = ByteBuffer.allocateDirect(Math.multiplyExact(words.size, 3 * Long.SIZE_BYTES))
            .order(ByteOrder.nativeOrder()).asLongBuffer()
        private var left = -1
        private var right = -1
        private var from = 0f
        private var to = 0f
        private var highlightIndex = -1
        private lateinit var highlight: Rectangle2D

        init {
            WindowsEngine.ensureLoaded()
            var offset = 0L
            for (word in words) {
                offset += word.text.length
                timings.put(word.startMs).put(word.endMs).put(offset)
            }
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
    private external fun activeWord(timings: LongBuffer, time: Long, lightweight: Boolean, out: DoubleArray): Int

    private fun line(words: List<Word>, shaped: ShapedText): Line {
        val index = lines.indexOfFirst { it.words === words && it.shaped === shaped }
        if (index == 0) return lines[0]
        val result = if (index > 0) lines.removeAt(index) else Line(words, shaped)
        if (lines.size == 8) lines.removeAt(7)
        lines.add(0, result)
        return result
    }

    fun calculate(shaped: ShapedText, text: String, words: List<Word>, position: Long,
                  x: Float, available: Float, karaoke: Boolean, detailed: Boolean): Placement {
        val lightweight = karaoke && words.isNotEmpty() && !detailed
        val geometry = if (karaoke && words.isNotEmpty() && detailed) WordGeometry.ready(shaped, text, words) else null
        val overflow = (shaped.width - available).coerceAtLeast(0f)
        var boundary = shaped.left
        var activeX = if (shaped.layout.isLeftToRight) 0f else shaped.width
        if (words.isNotEmpty() && (lightweight || overflow > 0f)) {
            val line = line(words, shaped)
            val index = activeWord(line.timings, position, lightweight, segment)
            if (lightweight) {
                boundary = if (index < 0 || segment[0] >= text.length) shaped.right
                    else line.boundary(segment[0].toInt(), segment[1].toInt().coerceAtMost(text.length), segment[2].toFloat())
                activeX = if (shaped.layout.isLeftToRight) boundary - shaped.left else shaped.right - boundary
            } else if (index >= 0) {
                val bounds = geometry?.get(index)?.bounds ?: line.highlightBounds(
                    index, segment[0].toInt(), segment[1].toInt())
                activeX = (bounds.x + bounds.width * segment[2]).toFloat()
            }
        }
        val scroll = if (words.isNotEmpty()) (activeX - available * .65).coerceIn(0.0, overflow.toDouble()).toFloat()
            else if (overflow > 0) (position.coerceAtLeast(0) / 45.0).coerceAtMost(overflow.toDouble()).toFloat() else 0f
        return Placement((if (overflow == 0f) x + (available - shaped.width) / 2 else x - scroll) - shaped.left,
            boundary, lightweight, geometry)
    }
}
