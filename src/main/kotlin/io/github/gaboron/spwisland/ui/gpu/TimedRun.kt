// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.Word
import io.github.gaboron.spwisland.ui.ShapedText
import io.github.gaboron.spwisland.ui.LyricGlyphOutline
import io.github.gaboron.spwisland.ui.WordGeometry
import org.jetbrains.skia.Path
import java.awt.geom.Rectangle2D
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Logical selection paths preserve bidi shaping while individual glyphs are being prepared. */
internal class TimedRun(val shaped: ShapedText, val words: List<Word>, val first: Int, start: Int,
                        commands: ShapeCommands) : AutoCloseable {
    val count = minOf(128, words.size - first)
    val paths: Array<Path>
    val ink = arrayOfNulls<Path>(count)
    val end: Int
    val timings = ByteBuffer.allocateDirect(count * 4 * Long.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asLongBuffer()
    val bounds = ByteBuffer.allocateDirect(count * 2 * Double.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asDoubleBuffer()

    init {
        val clips = ArrayList<Path>(count)
        val contours = if (words.size <= WordGeometry.MAX_CELLS) LyricGlyphOutline.from(shaped.outline) else null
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
                ink[i - first] = contours?.nearby(area)?.let(commands::path)
                offset = next
            }
            end = offset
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
