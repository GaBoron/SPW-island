// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

/** Snapshots reuse the same immutable lyric list until the document changes. */
class ActiveLyrics {
    // Layout preparation and painting can query different times concurrently. Publish only
    // complete selections, so a competing lookup can evict a result but never change its rows.
    @Volatile private var cached: Selection? = null

    fun select(snapshot: PlaybackSnapshot, experimental: Boolean): List<LyricLine> {
        val lines = snapshot.lyrics
        if (!experimental || lines.isEmpty()) {
            cached = null
            return listOfNotNull(snapshot.line)
        }
        // A callback may precede the coarse clock. Include all simultaneous starts together.
        val position = maxOf(snapshot.positionMs, snapshot.line?.startMs ?: 0L)
        val previous = cached
        val index = if (previous == null || previous.index.source !== lines) {
            TimeIndex(lines)
        } else {
            if (position >= previous.fromMs && position < previous.nextChange) {
                return previous.lines.ifEmpty { listOfNotNull(snapshot.line) }
            }
            previous.index
        }

        // A backward seek or a crossed boundary needs a fresh lookup, never a replay of past frames.
        val result = index.at(position)
        cached = result
        return result.lines.ifEmpty { listOfNotNull(snapshot.line) }
    }

    private class Selection(val index: TimeIndex, val fromMs: Long) {
        val lines = ArrayList<LyricLine>()
        var nextChange = Long.MAX_VALUE
        var lastEnded = -1
    }

    /** A segment tree over start times. Each subtree records the row ending last. */
    private class TimeIndex(val source: List<LyricLine>) {
        // PlaybackTimeline already supplies sorted, nonblank rows. Only raw snapshots need sorting.
        private val order = if (isOrdered()) null else source.indices.filter { source[it].text.isNotBlank() }
            .sortedWith(compareBy<Int> { source[it].startMs }.thenBy { source[it].endMs })
        private val size = order?.size ?: source.size
        private val latest = IntArray(4 * size)

        init {
            if (size > 0) build(1, 0, size)
        }

        private fun row(i: Int) = order?.get(i) ?: i

        private fun isOrdered(): Boolean {
            var previous: LyricLine? = null
            for (line in source) {
                if (line.text.isBlank()) return false
                if (previous != null && (previous.startMs > line.startMs ||
                    previous.startMs == line.startMs && previous.endMs > line.endMs)) return false
                previous = line
            }
            return true
        }

        // maxBy kept the first source row for equal ends, even when start times differed.
        private fun later(a: Int, b: Int): Int = when {
            a < 0 -> b
            source[a].endMs == source[b].endMs -> minOf(a, b)
            source[a].endMs > source[b].endMs -> a
            else -> b
        }

        private fun build(node: Int, lo: Int, hi: Int): Int {
            val mid = (lo + hi) ushr 1
            val row = if (hi - lo == 1) row(lo)
                else later(build(node * 2, lo, mid), build(node * 2 + 1, mid, hi))
            latest[node] = row
            return row
        }

        fun at(position: Long): Selection {
            val result = Selection(this, position)
            if (size > 0) collect(1, 0, size, position, result)
            if (result.lines.isEmpty() && result.lastEnded >= 0) {
                result.lines.add(source[result.lastEnded])
            }
            return result
        }

        private fun collect(node: Int, lo: Int, hi: Int, position: Long, result: Selection) {
            val first = source[row(lo)]
            val last = latest[node]
            when {
                first.startMs > position -> result.nextChange = minOf(result.nextChange, first.startMs)
                source[last].endMs <= position && source[row(hi - 1)].startMs <= position ->
                    result.lastEnded = later(result.lastEnded, last)
                hi - lo == 1 -> {
                    result.lines.add(first)
                    result.nextChange = minOf(result.nextChange, first.endMs)
                }
                else -> {
                    val mid = (lo + hi) ushr 1
                    collect(node * 2, lo, mid, position, result)
                    collect(node * 2 + 1, mid, hi, position, result)
                }
            }
        }
    }
}
