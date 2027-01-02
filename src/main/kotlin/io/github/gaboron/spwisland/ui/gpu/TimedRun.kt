// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.Word
import io.github.gaboron.spwisland.ui.ShapedText
import io.github.gaboron.spwisland.ui.LyricGlyphOutline
import org.jetbrains.skia.Path
import java.awt.geom.Rectangle2D
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Keep cheap selection bounds independent of the much smaller native path cache.
 * Bidi selections need not be ordered by x, so use the union of actual word bounds. */
internal class TimedLine(val shaped: ShapedText, val words: List<Word>) {
    class Span(val first: Int, val start: Int, val left: Double, val right: Double)

    val contours: LyricGlyphOutline? by lazy { LyricGlyphOutline.from(shaped.outline) }

    val spans: List<Span> = buildList {
        var offset = 0
        for (first in words.indices step TimedRun.CAPACITY) {
            val start = offset
            val count = minOf(TimedRun.CAPACITY, words.size - first)
            var left = Double.POSITIVE_INFINITY
            var right = Double.NEGATIVE_INFINITY
            for (i in first until first + count) {
                val next = offset + words[i].text.length
                val box = shaped.layout.getLogicalHighlightShape(offset, next).bounds2D
                left = minOf(left, box.x)
                right = maxOf(right, box.x + box.width)
                offset = next
            }
            add(Span(first, start, left, right))
        }
    }
}

/** Logical selection paths preserve bidi shaping while individual glyphs are being prepared. */
internal class TimedRun(val shaped: ShapedText, val words: List<Word>, val first: Int, start: Int,
                        commands: ShapeCommands, sharedContours: LyricGlyphOutline? = null) : AutoCloseable {
    companion object {
        const val CAPACITY = 128
    }

    val count = minOf(CAPACITY, words.size - first)
    val paths: Array<Path>
    val ink = arrayOfNulls<Path>(count)
    val timings = ByteBuffer.allocateDirect(count * 4 * Long.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asLongBuffer()
    val bounds = ByteBuffer.allocateDirect(count * 2 * Double.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asDoubleBuffer()

    init {
        val clips = ArrayList<Path>(count)
        // LyricGlyphOutline.from and Budget bound total work independently of word count.
        val contours = sharedContours ?: LyricGlyphOutline.from(shaped.outline)
        val budget = LyricGlyphOutline.Budget()
        var offset = start
        try {
            for (i in first until first + count) {
                val word = words[i]
                val next = offset + word.text.length
                val shape = shaped.layout.getLogicalHighlightShape(offset, next)
                val box = shape.bounds2D
                bounds.put(box.x).put(box.width)
                timings.put(word.startMs).put(word.endMs).put(1L).put(0L)
                clips.add(commands.path(shape))
                // Select whole contours, including ink crossing the selection boundary.
                // Skia still clips each fill against the original bidi selection.
                val area = Rectangle2D.Double(box.x - 2, box.y - 2, box.width + 4, box.height + 4)
                ink[i - first] = contours?.nearby(area, budget)?.let(commands::path)
                offset = next
            }
            paths = clips.toTypedArray()
        } catch (error: Throwable) {
            clips.forEach(Path::close)
            ink.forEach { it?.close() }
            throw error
        }
    }

    override fun close() {
        paths.forEach(Path::close)
        ink.forEach { it?.close() }
    }
}
