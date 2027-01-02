// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.core.*

/** Assemble rows from a single revision, before applying its combined playback delay. */
internal object CurrentLyricsDocument {
    private const val HOST_MATCH_TOLERANCE_MS = 100L

    fun external(lyrics: ExternalLyrics, duration: Long): List<LyricLine> {
        val spl = ExternalSplReader.read(lyrics.spl, duration).map { it.toLine() }
        val tracks = if (lyrics.format == "ttml") TtmlTimingReader.read(lyrics.content) else emptyList()
        if (spl.isEmpty() && tracks.isNotEmpty()) {
            return tracks.map { it.line.copy(words = align(it.line.text, it.line.words)).shifted(lyrics.offsetMs) }
        }
        val translations = tracks.filter { it.hasTranslations }.associateBy { it.line.startMs to key(it.line.text) }
        val splKeys = spl.mapTo(HashSet(spl.size)) { it.startMs to key(it.text) }
        val merged = spl.map { line ->
            val match = translations[line.startMs to key(line.text)]
            val selected = if (match == null) line else line.copy(translation = match.line.translation)
            selected.shifted(lyrics.offsetMs)
        }
        val missingBackgrounds = tracks.asSequence()
            .filter { it.background }
            .filter { row ->
                val textKey = key(row.line.text)
                (row.line.startMs to textKey) !in splKeys && ((row.line.startMs + 1L) to textKey) !in splKeys
            }
            .map { it.line.copy(words = align(it.line.text, it.line.words)).shifted(lyrics.offsetMs) }
            .toList()
        return if (missingBackgrounds.isEmpty()) merged
        else (merged + missingBackgrounds).sortedWith(compareBy<LyricLine> { it.startMs }.thenBy { it.endMs })
    }

    /** Upgrade host-delivered lyrics with local TTML when the host stripped TTML background vocals. */
    fun fromLocalTtml(hostLines: List<LyricLine>, xml: String): LyricsDocument? {
        if (hostLines.isEmpty() || xml.isBlank()) return null
        val rows = TtmlTimingReader.read(xml)
        if (rows.none { it.background }) return null
        if (!matchesHostLyrics(hostLines, rows)) return null
        val lines = rows.map { it.line.copy(words = align(it.line.text, it.line.words)) }
        return LyricsDocument.EMPTY.withUpdates(lines)
    }

    private fun matchesHostLyrics(hostLines: List<LyricLine>, ttml: List<TtmlTimingReader.Row>): Boolean {
        val primary = ttml.filter { !it.background }
        if (primary.isEmpty()) return false
        val byText = primary.groupBy { key(it.line.text).lowercase() }
        var matched = 0
        for (host in hostLines) {
            val candidates = byText[key(host.text).lowercase()] ?: continue
            if (candidates.any { kotlin.math.abs(it.line.startMs - host.startMs) <= HOST_MATCH_TOLERANCE_MS }) {
                matched++
            }
        }
        return matched > 0 && matched * 5 >= hostLines.size * 3
    }

    fun read(snapshot: AuthoritativeLyricsSnapshot, durationMs: Long): LyricsDocument? {
        val duration = snapshot.track.durationMs.takeIf { it > 0 } ?: durationMs
        val rows = snapshot.lines.filter { it.text.isNotBlank() }
        val isTtml = snapshot.ttml.isNotBlank() || snapshot.format == "ttml"
        val timed = rows.filter { it.startMs >= 0 }.sortedWith(
            compareBy<AuthoritativeLyricLine> { it.startMs }.thenBy { it.background })
        val lines = when {
            snapshot.format == "plain" && rows.isEmpty() && snapshot.spl.isNotBlank() ->
                listOf(LyricLine(0, duration.coerceAtLeast(1), snapshot.spl.trim(), null, emptyList()))
            rows.isNotEmpty() && timed.isEmpty() -> listOf(
                LyricLine(0, duration.coerceAtLeast(1), rows.joinToString("\n") { it.text },
                    rows.joinToString("\n") {
                        if (isTtml) ChineseTranslation.select(it.translation).orEmpty() else it.translation
                    }.ifBlank { null }, emptyList())
            )
            else -> {
                val ttml = TtmlTimingReader.read(snapshot.ttml)
                val spl = ExternalSplReader.read(snapshot.spl, duration).map { it.toLine() }
                when {
                    timed.isNotEmpty() -> assemble(timed, duration, ttml, spl, isTtml)
                    ttml.isNotEmpty() -> ttml.map { it.line.copy(words = align(it.line.text, it.line.words)) }
                    else -> ChineseTranslation.classifyDocument(spl)
                }
            }
        }
        if (lines.isEmpty()) return null
        return LyricsDocument.EMPTY.withUpdates(lines.map { it.shifted(snapshot.offsetMs) })
    }

    private fun assemble(
        rows: List<AuthoritativeLyricLine>,
        duration: Long,
        ttml: List<TtmlTimingReader.Row>,
        spl: List<LyricLine>,
        isTtml: Boolean,
    ): List<LyricLine> {
        val spans = ttml.associateBy { it.line.startMs to key(it.line.text) }
        val cells = spl.associateBy { it.startMs to key(it.text) }
        var nextFreeStart = 0L
        val nextStarts = rows.map { it.startMs }.distinct().zipWithNext().toMap()
        return rows.map { row ->
            val start = row.startMs
            val text = key(row.text)
            val parsed = spans[start to text]
            val span = parsed?.line
            // SPL reserves distinct starts for simultaneous singers. Keep the original row time.
            val displayStart = maxOf(start, nextFreeStart)
            nextFreeStart = displayStart + 1
            val encoded = cells[displayStart to text] ?: cells[start to text]
            val nextStart = nextStarts[start]
            val explicitRowEnd = row.endMs.takeIf { it > start }?.takeUnless { candidate ->
                span == null && encoded != null && !encoded.hasExplicitEnd &&
                    (candidate == nextStart || (duration > start && candidate == duration))
            }
            val explicitEnd = span?.endMs?.takeIf { it > start }
                ?: explicitRowEnd
                ?: encoded?.takeIf { it.hasExplicitEnd }?.endMs?.takeIf { it > start }
            val end = explicitEnd ?: row.endMs.takeIf { it >= start } ?: nextStart
                ?: duration.takeIf { it > start } ?: (start + 5000)
            val words = align(row.text, span?.words.orEmpty()).ifEmpty {
                align(row.text, encoded?.words.orEmpty())
            }
            val translation = when {
                parsed?.hasTranslations == true -> parsed.line.translation
                isTtml -> ChineseTranslation.select(row.translation)
                else -> row.translation.trim().ifBlank { null }
            }
            LyricLine(start, end, row.text, translation, words,
                hasExplicitEnd = explicitEnd != null)
        }
    }

    private fun key(text: String) = text.filterNot(Char::isWhitespace)

    /** Preserve spaces between TTML spans without manufacturing extra timing cells. */
    private fun align(text: String, words: List<Word>): List<Word> {
        if (words.isEmpty()) return emptyList()
        if (words.joinToString("") { it.text } == text) return words
        var cursor = 0
        val starts = words.map { word ->
            val token = word.text.trim()
            if (token.isEmpty()) return emptyList()
            val index = text.indexOf(token, cursor)
            if (index < 0 || text.substring(cursor, index).isNotBlank()) return emptyList()
            cursor = index + token.length
            index
        }
        if (text.substring(cursor).isNotBlank()) return emptyList()
        return words.mapIndexed { index, word ->
            val from = if (index == 0) 0 else starts[index]
            word.copy(text = text.substring(from, starts.getOrNull(index + 1) ?: text.length))
        }
    }
}

internal fun ExternalLyricLine.toLine() = LyricLine(startMs, endMs, text,
    translation.takeIf(String::isNotBlank), words.map { Word(it.startMs, it.endMs, it.text) }, hasExplicitEnd)

internal fun LyricLine.shifted(offset: Long): LyricLine {
    if (offset == 0L) return this
    fun shift(value: Long) = (value + offset).coerceAtLeast(0)
    return copy(startMs = shift(startMs), endMs = shift(endMs), words = words.map {
        Word(shift(it.startMs), shift(it.endMs), it.text)
    })
}
