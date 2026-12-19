// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

import kotlin.random.Random

internal fun checkActiveLyrics() {
    val selector = ActiveLyrics()
    fun row(start: Long, end: Long, text: String) = LyricLine(start, end, text, null, emptyList())
    val lead = row(100, 900, "lead")
    val short = row(300, 400, "short")
    val duet = row(300, 600, "duet")
    val later = row(1200, 1400, "later")
    val timeline = PlaybackTimeline { 0L }
    timeline.lyricsChanged(listOf(duet, later, lead, short))
    timeline.playingChanged(true)
    fun displayed() = selector.select(timeline.snapshot(), true)
    check(displayed().isEmpty())
    timeline.positionChanged(110)
    check(displayed() == listOf(lead))
    timeline.lineChanged(duet) // Callback ahead of the next clock update.
    val overlap = displayed()
    check(overlap == listOf(lead, short, duet))
    timeline.positionChanged(399)
    check(displayed() === overlap)
    timeline.positionChanged(400)
    check(displayed() == listOf(lead, duet))
    timeline.seek(1300)
    check(displayed() == listOf(later))
    timeline.seek(900)
    check(displayed() == listOf(lead)) // Last to end, not last to start.
    timeline.seek(350)
    check(displayed() == overlap)
    timeline.playingChanged(false)
    val replacement = lead.copy(text = "replacement")
    timeline.lyricsChanged(listOf(replacement))
    check(displayed() == listOf(replacement))
    timeline.lyricsChanged(emptyList())
    check(displayed().isEmpty())

    // Compare with a direct scan on shuffled rows, including tied ends, zero durations and blanks.
    val random = Random(65)
    val base = PlaybackSnapshot(null, null, 0, true, PlaybackStatus.READY)
    repeat(12) {
        val lines = List(60) { i ->
            val start = random.nextLong(1, 100)
            row(start, start + random.nextLong(0, 8), if (i % 11 == 0) " " else "row$i")
        }
        for (time in (0L..115L) + List(60) { random.nextLong(116) }) {
            val callback = if (random.nextBoolean()) null else lines.random(random)
            val snapshot = base.copy(positionMs = time, line = callback, lyrics = lines)
            val reached = maxOf(time, callback?.startMs ?: 0L)
            val started = lines.filter { it.text.isNotBlank() && it.startMs <= reached }
            val active = started.filter { it.endMs > reached }
            val expected = active.sortedWith(compareBy<LyricLine> { it.startMs }.thenBy { it.endMs })
                .ifEmpty { listOfNotNull(started.maxByOrNull { it.endMs } ?: callback) }
            check(selector.select(snapshot, true) == expected) { "Selection mismatch at $reached ms" }
        }
    }
    val single = base.copy(line = short, lyrics = listOf(lead, duet, short))
    check(selector.select(single, false) == listOf(short))
    check(selector.select(single.copy(lyrics = emptyList()), true) == listOf(short))
    val blanks = listOf(row(0, 100, "  "), row(3, 90, "\t"))
    check(selector.select(single.copy(lyrics = blanks), true) == listOf(short))
    check(selector.select(single.copy(line = null, positionMs = 350, lyrics = blanks), true).isEmpty())
    val simultaneous = List(900) { row(10, 30, "voice$it") }
    check(selector.select(base.copy(lyrics = simultaneous, positionMs = 10), true) == simultaneous)
    check(selector.select(base.copy(lyrics = simultaneous, positionMs = 30), true) == listOf(simultaneous.first()))
    check(selector.select(base.copy(lyrics = simultaneous, positionMs = 9), true).isEmpty())
    println("Overlaps, gap retention, callback timing, seeks and lyric reload checks passed")
}
