// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.core.*

/** Assemble rows from a single revision, before applying its combined playback delay. */
internal object CurrentLyricsDocument {
    fun read(snapshot: AuthoritativeLyricsSnapshot, durationMs: Long): LyricsDocument? {
        val duration = snapshot.track.durationMs.takeIf { it > 0 } ?: durationMs
        val rows = snapshot.lines.filter { it.text.isNotBlank() }
        val timed = rows.filter { it.startMs >= 0 }.sortedWith(
            compareBy<AuthoritativeLyricLine> { it.startMs }.thenBy { it.background })
        val lines = when {
            snapshot.format == "plain" && rows.isEmpty() && snapshot.spl.isNotBlank() ->
                listOf(LyricLine(0, duration.coerceAtLeast(1), snapshot.spl.trim(), null, emptyList()))
            rows.isNotEmpty() && timed.isEmpty() -> listOf(
                LyricLine(0, duration.coerceAtLeast(1), rows.joinToString("\n") { it.text },
                    rows.map { it.translation }.joinToString("\n").ifBlank { null }, emptyList())
            )
            else -> {
                val ttml = TtmlTimingReader.read(snapshot.ttml)
                val spl = ExternalSplReader.read(snapshot.spl, duration).map { it.toLine() }
                when {
                    timed.isNotEmpty() -> assemble(timed, duration, ttml, spl)
                    ttml.isNotEmpty() -> ttml.map { it.copy(words = align(it.text, it.words)) }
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
        ttml: List<LyricLine>,
        spl: List<LyricLine>,
    ): List<LyricLine> {
        val spans = ttml.associateBy { it.startMs to key(it.text) }
        val cells = spl.associateBy { it.startMs to key(it.text) }
        var nextFreeStart = 0L
        val nextStarts = rows.map { it.startMs }.distinct().zipWithNext().toMap()
        return rows.map { row ->
            val start = row.startMs
            val text = key(row.text)
            val span = spans[start to text]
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
            LyricLine(start, end, row.text, row.translation.trim().ifBlank { null }, words,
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
