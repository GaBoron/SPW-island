// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import java.awt.geom.Area
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D

private fun checkContourSelection() {
    // Reverse the second run and overlap contours across run boundaries.
    val path = Path2D.Double(Path2D.WIND_EVEN_ODD)
    for (i in 0 until 65) {
        val x = if (i < 32) i * 10.0 else (64 - i) * 10.0 - 3
        path.append(Rectangle2D.Double(x, 0.0, 12.0, 16.0), false)
    }
    val outline = checkNotNull(LyricGlyphOutline.from(path))
    for (x in -10..340 step 5) {
        val clip = Rectangle2D.Double(x.toDouble(), -1.0, 10.0, 18.0)
        val difference = Area(path)
        difference.intersect(Area(clip))
        difference.exclusiveOr(Area(checkNotNull(outline.clipped(clip))))
        check(difference.isEmpty) { "Clipped lyric ink differs at x=$x" }
    }
}

private fun checkLayoutReuse() {
    var reads = 0
    val words = object : AbstractList<Word>() {
        override val size = 128
        override fun get(index: Int): Word {
            reads++
            return Word(index * 100L, index * 100L + 100L, "a")
        }
    }
    val line = LyricLine(0, 12800, "a".repeat(words.size), "Secondary", words)
    val snapshot = PlaybackSnapshot(null, line, 0, true, PlaybackStatus.READY, usesWordTiming = true)
    val settings = IslandSettings(translation = true)
    val cache = IslandLyricsLayout.Cache()
    val layout = cache.forSnapshot(snapshot, settings)
    val wide = layout.size(600)
    reads = 0
    repeat(60) {
        val current = cache.forSnapshot(snapshot.copy(positionMs = it * 16L), settings)
        check(current === layout && current.size(300).width <= 300 && current.size(600) == wide)
    }
    check(reads == 0) { "Cached layout scanned $reads words" }

    // Same start and text, but different timing or authoritative secondary text.
    val retimed = line.copy(words = listOf(Word(0, 12800, line.text)))
    check(cache.forSnapshot(snapshot.copy(line = retimed), settings).blocks.single().timedWords == retimed.words)
    check(layout.blocks.single().sub == null)
    check(cache.forSnapshot(snapshot.copy(translationsResolved = true), settings).blocks.single().sub == line.translation)
}

internal fun checkLyricPreparation() {
    checkContourSelection()
    checkLayoutReuse()
    fun row(start: Long, end: Long, text: String) = LyricLine(start, end, text, null, emptyList())
    val first = row(100, 500, "first")
    val callback = row(200, 700, "lead")
    val duet = row(200, 800, "duet")
    val short = row(300, 400, "short")
    val long = row(300, 900, "long")
    val last = row(600, 1000, "last")
    val timeline = PlaybackTimeline { 0L }
    timeline.lyricsChanged(listOf(last, long, duet, callback, short, first))
    timeline.playingChanged(true)
    timeline.positionChanged(120)
    timeline.lineChanged(callback)

    fun samples(profile: PerformanceProfile = PerformanceProfile.STANDARD): List<LyricLine?> {
        val current = timeline.snapshot()
        val result = mutableListOf<LyricLine?>()
        current.forEachPreparationSample(profile, { true }) { sample ->
            if (result.isEmpty()) check(sample === current)
            else check(sample.positionMs == sample.line?.startMs)
            result.add(sample.line)
        }
        return result
    }
    // Skip all simultaneous starts already reached by the callback, even ahead of the clock.
    check(samples() == listOf(callback, short, long, last))
    check(samples(PerformanceProfile.LOW) == listOf(callback, short))
    timeline.seek(900)
    check(samples() == listOf(last))
    timeline.seek(0)
    check(samples() == listOf(null, first, callback, duet))
    timeline.seek(300)
    check(samples() == listOf(long, last))

    // A large virtual document exposes both linear scans and lookups after cancellation.
    var reads = 0
    val dense = object : AbstractList<LyricLine>() {
        override val size = 65_536
        override fun get(index: Int): LyricLine {
            reads++
            return row(index.toLong(), index + 5L, "line $index")
        }
    }
    val seek = timeline.snapshot().copy(positionMs = 60_000, line = null, lyrics = dense)
    val prepared = mutableListOf<Long>()
    seek.forEachPreparationSample(PerformanceProfile.STANDARD, { prepared.isEmpty() }) {
        prepared.add(it.positionMs)
    }
    check(prepared == listOf(60_000L) && reads == 0)
    prepared.clear()
    seek.forEachPreparationSample(PerformanceProfile.STANDARD, { prepared.size < 2 }) {
        prepared.add(it.positionMs)
    }
    check(prepared == listOf(60_000L, 60_001L) && reads < 32)
    checkLongToneDurations()
    println("Lyric look-ahead, profile limits, seek, cancellation and long-tone checks passed")
}

private fun checkLongToneDurations() {
    val plain = LyricLine(0, 4000, "歌", null, emptyList())
    check(LyricWordTiming.resolve(plain, false, true).longTones() == null)
    fun sustained(text: String, duration: Long) =
        checkNotNull(LyricWordTiming(listOf(Word(500, 500 + duration, text))).longTones()).single()
    for (text in listOf("歌", "あ", "カ", "나", "rain", "can't", " 1234567 ", "a很longword")) {
        check(!sustained(text, 999))
        check(sustained(text, 1000))
    }
    for (text in listOf(" ", " a ", "12345678")) check(!sustained(text, 3000))
}
