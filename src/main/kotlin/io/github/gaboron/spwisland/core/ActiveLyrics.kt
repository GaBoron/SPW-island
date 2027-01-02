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
            val nextStart = if (source.any { it.text.isNotBlank() && !it.hasExplicitEnd }) {
                source.asSequence().filter { it.text.isNotBlank() }.map { it.startMs }
                    .distinct().sorted().zipWithNext().toMap()
            } else emptyMap()
            var rows = 0
            source.forEachIndexed { index, line ->
                val activeEnd = if (line.hasExplicitEnd) {
                    line.endMs
                } else {
                    val implicitEnd = saturatingAdd(line.startMs, IMPLICIT_END_DURATION_MS)
                    minOf(implicitEnd, nextStart[line.startMs] ?: Long.MAX_VALUE)
                }
                data.put(line.startMs).put(activeEnd)
                if (line.text.isNotBlank()) data.put(source.size * 2 + rows++, index.toLong())
            }
            count = rows
        }

        fun activeEnd(row: Int): Long = data.get(row * 2 + 1)

        /** Collect all nonblank lines at [startMs] in the native index's sorted order. */
        fun linesAt(startMs: Long): List<LyricLine> {
            val offset = source.size * 2
            var low = 0
            var high = count
            while (low < high) {
                val mid = (low + high) ushr 1
                val row = data.get(offset + mid).toInt()
                if (source[row].startMs < startMs) low = mid + 1 else high = mid
            }
            val matches = ArrayList<LyricLine>(2)
            var cursor = low
            while (cursor < count) {
                val line = source[data.get(offset + cursor).toInt()]
                if (line.startMs != startMs) break
                matches.add(line)
                cursor++
            }
            return matches
        }
    }

    private class Selection(val index: TimeIndex, val fromMs: Long, val nextChange: Long, val lines: List<LyricLine>)
    @Volatile private var cached: Selection? = null
    @Volatile private var singleLine: LyricLine? = null
    @Volatile private var singleList: List<LyricLine> = emptyList()

    private external fun lookup(buffer: LongBuffer, count: Int, position: Long, prepare: Boolean): LongArray?

    private fun singleOf(line: LyricLine?): List<LyricLine> {
        if (line == null) return emptyList()
        val cachedLine = singleLine
        if (cachedLine === line) return singleList
        return listOf(line).also { singleList = it; singleLine = line }
    }

    fun select(snapshot: PlaybackSnapshot, experimental: Boolean): List<LyricLine> {
        val lines = snapshot.lyrics
        if (lines.isEmpty()) {
            if (cached != null) cached = null
            return singleOf(snapshot.line)
        }
        if (!experimental) {
            if (cached != null) cached = null
            return selectSingle(snapshot, lines)
        }
        val position = snapshot.reachedLyricPositionMs
        val previous = cached?.takeIf { it.index.source === lines }
        if (previous != null && position >= previous.fromMs && position < previous.nextChange) {
            return if (previous.index.count == 0) singleOf(snapshot.line) else previous.lines
        }
        WindowsEngine.ensureLoaded()
        val index = previous?.index ?: TimeIndex(lines)
        if (index.count == 0) {
            cached = Selection(index, position, Long.MAX_VALUE, emptyList())
            return singleOf(snapshot.line)
        }
        val result = checkNotNull(lookup(index.data, index.count, position, previous == null)) { "Invalid lyric index" }
        var nextChange = result[0]
        val selected = when {
            result.size == 1 -> emptyList()
            result.size == 2 && index.activeEnd(result[1].toInt()) <= position -> {
                val ended = lines[result[1].toInt()]
                val switchAt = advanceAtMs(ended)
                if (position < switchAt) {
                    nextChange = minOf(nextChange, switchAt)
                    listOf(ended)
                } else if (nextChange == Long.MAX_VALUE) {
                    emptyList()
                } else {
                    index.linesAt(nextChange)
                }
            }
            else -> List(result.size - 1) { lines[result[it + 1].toInt()] }
        }
        cached = Selection(index, position, nextChange, selected)
        return selected
    }

    private fun selectSingle(snapshot: PlaybackSnapshot, lines: List<LyricLine>): List<LyricLine> {
        val current = snapshot.line ?: return emptyList()
        val position = snapshot.reachedLyricPositionMs
        if (position < advanceAtMs(current)) return singleOf(current)
        nextNonBlankAfter(lines, position)?.let { return singleOf(it) }
        return if (lines.none { it.text.isNotBlank() }) singleOf(current) else emptyList()
    }

    private fun nextNonBlankAfter(lines: List<LyricLine>, position: Long): LyricLine? {
        var index = lines.firstStartingAfter(position)
        while (index < lines.size) {
            val candidate = lines[index++]
            if (candidate.text.isNotBlank()) return candidate
        }
        return null
    }

    companion object {
        const val EARLY_ADVANCE_DELAY_MS = 1_000L
        const val IMPLICIT_END_DURATION_MS = 4_000L

        internal fun advanceAtMs(line: LyricLine): Long =
            if (line.hasExplicitEnd) saturatingAdd(line.endMs, EARLY_ADVANCE_DELAY_MS)
            else saturatingAdd(line.startMs, IMPLICIT_END_DURATION_MS)

        private fun saturatingAdd(value: Long, delta: Long): Long =
            if (value > Long.MAX_VALUE - delta) Long.MAX_VALUE else value + delta
    }
}
