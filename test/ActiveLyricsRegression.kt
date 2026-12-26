// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

import io.github.gaboron.spwisland.host.CurrentLyricsDocument
import io.github.gaboron.spwisland.host.ExternalSplReader
import io.github.gaboron.spwisland.host.toLine
import io.github.gaboron.spwisland.ui.IslandLyricsLayout
import kotlin.random.Random

internal fun checkActiveLyrics() {
    val selector = ActiveLyrics()
    fun row(start: Long, end: Long, text: String, explicitEnd: Boolean = end > start) =
        LyricLine(start, end, text, null, emptyList(), explicitEnd)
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

    // Explicit end: hold for 1s after end, then advance early to next line (or song title on last line).
    val first = row(10_000, 13_000, "first")
    val nextA = row(20_000, 23_000, "nextA")
    val nextB = row(20_000, 24_000, "nextB")
    val last = row(24_500, 27_000, "last")
    val gapLines = listOf(first, nextA, nextB, last)
    val track = Track("Song Title", "Artist", "")
    val base = PlaybackSnapshot(track, null, 0, true, PlaybackStatus.READY)
    // Before first lyric: show title.
    check(selector.select(base.copy(positionMs = 5_000, lyrics = gapLines), true).isEmpty())
    check(selector.select(base.copy(positionMs = 5_000, lyrics = gapLines), false).isEmpty())
    // Within 1s after first ends: hold first.
    check(selector.select(base.copy(positionMs = 13_999, line = first, lyrics = gapLines), true) == listOf(first))
    check(selector.select(base.copy(positionMs = 13_999, line = first, lyrics = gapLines), false) == listOf(first))
    // At 1s after first ends with no new line: advance early to next line(s).
    check(selector.select(base.copy(positionMs = 14_000, line = first, lyrics = gapLines), true) == listOf(nextA, nextB))
    check(selector.select(base.copy(positionMs = 14_000, line = first, lyrics = gapLines), false) == listOf(nextA))
    // Gap shorter than 1s (24_000 -> 24_500): hold until next line starts naturally.
    check(selector.select(base.copy(positionMs = 24_499, line = nextB, lyrics = gapLines), true) == listOf(nextB))
    check(selector.select(base.copy(positionMs = 24_499, line = nextB, lyrics = gapLines), false) == listOf(nextB))
    // Last line: hold for 1s after end, then empty list -> IslandLyricsLayout falls back to track title.
    check(selector.select(base.copy(positionMs = 27_999, line = last, lyrics = gapLines), true) == listOf(last))
    check(selector.select(base.copy(positionMs = 27_999, line = last, lyrics = gapLines), false) == listOf(last))
    val afterLast = base.copy(positionMs = 28_000, line = last, lyrics = gapLines)
    check(selector.select(afterLast, true).isEmpty())
    check(selector.select(afterLast, false).isEmpty())
    val titleLayout = IslandLyricsLayout.Cache().forSnapshot(afterLast, IslandSettings(), emptyList())
    check(titleLayout.blocks.single().line == null && titleLayout.blocks.single().main == "Song Title")

    // No explicit end: advance at 4s after start (or next line if earlier), and show title 4s after last line.
    val lrc = ExternalSplReader.read(
        "[00:10.00]short\n[00:12.00]gap\n[00:25.00]ending",
        durationMs = 60_000
    ).map { it.toLine() }
    check(lrc.all { !it.hasExplicitEnd })
    check(selector.select(base.copy(positionMs = 11_999, line = lrc[0], lyrics = lrc), true) == listOf(lrc[0]))
    check(selector.select(base.copy(positionMs = 12_000, line = lrc[1], lyrics = lrc), true) == listOf(lrc[1]))
    check(selector.select(base.copy(positionMs = 15_999, line = lrc[1], lyrics = lrc), true) == listOf(lrc[1]))
    check(selector.select(base.copy(positionMs = 15_999, line = lrc[1], lyrics = lrc), false) == listOf(lrc[1]))
    check(selector.select(base.copy(positionMs = 16_000, line = lrc[1], lyrics = lrc), true) == listOf(lrc[2]))
    check(selector.select(base.copy(positionMs = 16_000, line = lrc[1], lyrics = lrc), false) == listOf(lrc[2]))
    check(selector.select(base.copy(positionMs = 28_999, line = lrc[2], lyrics = lrc), true) == listOf(lrc[2]))
    check(selector.select(base.copy(positionMs = 29_000, line = lrc[2], lyrics = lrc), true).isEmpty())
    check(selector.select(base.copy(positionMs = 29_000, line = lrc[2], lyrics = lrc), false).isEmpty())

    // Host LRC with synthesized end == nextStart is also detected as lacking explicit end times.
    val hostLrcTimeline = PlaybackTimeline { 0L }
    hostLrcTimeline.trackChanged(track)
    hostLrcTimeline.playingChanged(true)
    hostLrcTimeline.lyricsChanged(listOf(
        row(10_000, 12_000, "a"),
        row(12_000, 25_000, "b"),
        row(25_000, 60_000, "c"),
    ))
    check(hostLrcTimeline.snapshot().lyrics.all { !it.hasExplicitEnd })

    // CurrentLyricsDocument preserves explicit ends and detects implicit LRC ends from SPL.
    val jmxDoc = CurrentLyricsDocument.read(
        AuthoritativeLyricsSnapshot(
            sessionId = "s", revision = 1, trackRevision = 1, trackKey = "k",
            track = AuthoritativeTrackIdentity.host("1", "", "Song Title", "Artist", 60_000),
            status = "ready", updating = false, offsetMs = 0,
            lines = listOf(
                AuthoritativeLyricLine(10_000, 20_000, "line1", "", ""),
                AuthoritativeLyricLine(20_000, 60_000, "line2", "", ""),
            ),
            spl = "[00:10.00]line1\n[00:20.00]line2",
            format = "lrc",
        ),
        durationMs = 60_000,
    )
    check(jmxDoc != null && jmxDoc.lines.all { !it.hasExplicitEnd })

    // Compare with a direct scan on shuffled rows, including tied ends, zero durations, gaps and blanks.
    val random = Random(65)
    val plainBase = PlaybackSnapshot(null, null, 0, true, PlaybackStatus.READY)
    repeat(12) {
        val lines = List(40) { i ->
            val start = random.nextLong(1, 20_000)
            val explicit = random.nextBoolean()
            val end = if (explicit) start + random.nextLong(1, 2_500) else start
            row(start, end, if (i % 11 == 0) " " else "row$i", explicitEnd = explicit)
        }
        val nonBlank = lines.filter { it.text.isNotBlank() }
        val nextDistinctStart = nonBlank.map { it.startMs }.distinct().sorted().zipWithNext().toMap()
        fun activeEnd(line: LyricLine) = if (line.hasExplicitEnd) line.endMs
            else minOf(line.startMs + ActiveLyrics.IMPLICIT_END_DURATION_MS, nextDistinctStart[line.startMs] ?: Long.MAX_VALUE)
        for (time in List(80) { random.nextLong(26_000) }) {
            val callback = if (random.nextBoolean()) null else lines.random(random)
            val snapshot = plainBase.copy(positionMs = time, line = callback, lyrics = lines)
            val reached = maxOf(time, callback?.startMs ?: 0L)
            val started = nonBlank.filter { it.startMs <= reached }
            val active = started.filter { activeEnd(it) > reached }
            val expected = if (active.isNotEmpty()) {
                active.sortedWith(compareBy<LyricLine> { it.startMs }.thenBy { activeEnd(it) })
            } else {
                val ended = started.withIndex().maxWithOrNull(
                    compareBy<IndexedValue<LyricLine>> { activeEnd(it.value) }.thenBy { -it.index }
                )?.value
                when {
                    ended == null -> emptyList()
                    reached < ActiveLyrics.advanceAtMs(ended) -> listOf(ended)
                    else -> {
                        val upcomingStart = nonBlank.filter { it.startMs > reached }.minOfOrNull { it.startMs }
                        if (upcomingStart == null) emptyList()
                        else nonBlank.filter { it.startMs == upcomingStart }
                            .sortedWith(compareBy<LyricLine> { it.startMs }.thenBy { activeEnd(it) })
                    }
                }
            }
            check(selector.select(snapshot, true) == expected) { "Selection mismatch at $reached ms" }
        }
    }
    val single = plainBase.copy(line = short, lyrics = listOf(lead, duet, short))
    check(selector.select(single, false) == listOf(short))
    check(selector.select(single.copy(lyrics = emptyList()), true) == listOf(short))
    val blanks = listOf(row(0, 100, "  "), row(3, 90, "\t"))
    check(selector.select(single.copy(lyrics = blanks), true) == listOf(short))
    check(selector.select(single.copy(line = null, positionMs = 350, lyrics = blanks), true).isEmpty())
    val simultaneous = List(900) { row(10, 30, "voice$it") }
    check(selector.select(plainBase.copy(lyrics = simultaneous, positionMs = 10), true) == simultaneous)
    check(selector.select(plainBase.copy(lyrics = simultaneous, positionMs = 30), true) == listOf(simultaneous.first()))
    check(selector.select(plainBase.copy(lyrics = simultaneous, positionMs = 1030), true).isEmpty())
    check(selector.select(plainBase.copy(lyrics = simultaneous, positionMs = 9), true).isEmpty())
    println("Overlaps, early advance, title fallback, implicit end, seeks and lyric reload checks passed")
}
