// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

import io.github.gaboron.spwisland.platform.WindowsEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer

/** Publish only complete, immutable indexes. Preparation and painting can query different times. */
class ActiveLyrics {
    private class TimeIndex(val source: List<LyricLine>) {
        // Two time slots, one source row and four segment-tree slots per lyric.
        val data: LongBuffer = ByteBuffer.allocateDirect(Math.multiplyExact(source.size, 7 * Long.SIZE_BYTES))
            .order(ByteOrder.nativeOrder()).asLongBuffer()
        val count: Int

        init {
            var rows = 0
            source.forEachIndexed { index, line ->
                data.put(line.startMs).put(line.endMs)
                if (line.text.isNotBlank()) data.put(source.size * 2 + rows++, index.toLong())
            }
            count = rows
        }
    }

    private class Selection(val index: TimeIndex, val fromMs: Long, val nextChange: Long, val lines: List<LyricLine>)
    @Volatile private var cached: Selection? = null

    private external fun lookup(buffer: LongBuffer, count: Int, position: Long, prepare: Boolean): LongArray?

    fun select(snapshot: PlaybackSnapshot, experimental: Boolean): List<LyricLine> {
        val lines = snapshot.lyrics
        if (!experimental || lines.isEmpty()) {
            cached = null
            return listOfNotNull(snapshot.line)
        }
        val position = snapshot.reachedLyricPositionMs
        val previous = cached?.takeIf { it.index.source === lines }
        if (previous != null && position >= previous.fromMs && position < previous.nextChange) {
            return previous.lines.ifEmpty { listOfNotNull(snapshot.line) }
        }
        WindowsEngine.ensureLoaded()
        val index = previous?.index ?: TimeIndex(lines)
        val result = if (index.count == 0) longArrayOf(Long.MAX_VALUE)
            else checkNotNull(lookup(index.data, index.count, position, previous == null)) { "Invalid lyric index" }
        val selected = List(result.size - 1) { lines[result[it + 1].toInt()] }
        cached = Selection(index, position, result[0], selected)
        return selected.ifEmpty { listOfNotNull(snapshot.line) }
    }
}
