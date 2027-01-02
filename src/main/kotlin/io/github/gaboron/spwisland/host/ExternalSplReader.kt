package io.github.gaboron.spwisland.host

/** Reads the bounded enhanced-LRC timeline emitted by SPW Lyrics, without inventing word timing. */
internal object ExternalSplReader {
    private val rowTime = Regex("^\\[(\\d+):(\\d{2})(?:[.](\\d{1,3}))?]")
    private val endTime = Regex("\\[(\\d+):(\\d{2})(?:[.](\\d{1,3}))?]$")
    private val wordTime = Regex("<(\\d+):(\\d{2})(?:[.](\\d{1,3}))?>")

    fun read(content: String, durationMs: Long): List<ExternalLyricLine> {
        if (content.isBlank() || content.length > 4_000_000) return emptyList()
        val rows = content.lineSequence().take(20_000).mapNotNull { text ->
            val start = rowTime.find(text) ?: return@mapNotNull null
            val body = text.substring(start.range.last + 1)
            val end = endTime.find(body)
            Row(time(start), if (end == null) body else body.substring(0, end.range.first), end?.let(::time))
        }.toList()
        if (rows.isEmpty()) return listOf(ExternalLyricLine(0, durationMs.coerceAtLeast(1),
            content.trim(), "", emptyList(), hasExplicitEnd = true))
        val grouped = rows.groupBy { it.start }.entries.sortedBy { it.key }
        return grouped.mapIndexed { index, (start, group) ->
            val main = group.first()
            val nextStart = grouped.getOrNull(index + 1)?.key
            val explicitEnd = main.end?.takeIf { it > start }
            val end = (explicitEnd ?: nextStart ?: durationMs.takeIf { it > start } ?: start + 5_000).coerceAtLeast(start)
            val parsed = parseWords(main.body, start, end)
            ExternalLyricLine(start, end, parsed.text,
                group.drop(1).joinToString("\n") { wordTime.replace(it.body, "") }, parsed.words,
                hasExplicitEnd = explicitEnd != null)
        }
    }

    private class ParsedBody(val text: String, val words: List<ExternalLyricWord>)

    private fun parseWords(body: String, start: Long, end: Long): ParsedBody {
        val first = wordTime.find(body) ?: return ParsedBody(body, emptyList())
        val result = mutableListOf<ExternalLyricWord>()
        val stripped = StringBuilder(body.length)
        var cursor = 0
        var wordStart = start
        var match: MatchResult? = first
        while (match != null) {
            val next = time(match).coerceIn(start, end)
            val text = body.substring(cursor, match.range.first)
            if (text.isNotEmpty()) {
                stripped.append(text)
                result += ExternalLyricWord(wordStart, next.coerceAtLeast(wordStart), text)
            }
            cursor = match.range.last + 1
            wordStart = next
            match = match.next()
        }
        val tail = body.substring(cursor)
        if (tail.isNotEmpty()) {
            stripped.append(tail)
            result += ExternalLyricWord(wordStart, end.coerceAtLeast(wordStart), tail)
        }
        return ParsedBody(stripped.toString(), result)
    }

    private fun time(match: MatchResult): Long =
        (match.groupValues[1].toLongOrNull() ?: 0).coerceAtMost(1_000_000) * 60_000 +
            (match.groupValues[2].toLongOrNull() ?: 0) * 1_000 +
            match.groupValues[3].padEnd(3, '0').toLongOrNull().let { it ?: 0 }

    private data class Row(val start: Long, val body: String, val end: Long?)
}

internal data class ExternalLyricLine(val startMs: Long, val endMs: Long, val text: String,
    val translation: String, val words: List<ExternalLyricWord>, val hasExplicitEnd: Boolean = endMs > startMs)
internal data class ExternalLyricWord(val startMs: Long, val endMs: Long, val text: String)
