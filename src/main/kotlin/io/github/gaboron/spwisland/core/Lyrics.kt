// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

data class Track(val title: String, val artist: String, val path: String, val playbackId: String = "") : java.io.Serializable
data class Word(val startMs: Long, val endMs: Long, val text: String) : java.io.Serializable
data class LyricLine(val startMs: Long, val endMs: Long, val text: String,
                     val translation: String?, val words: List<Word>,
                     val hasExplicitEnd: Boolean = endMs > startMs) : java.io.Serializable {
    // Keep every trustworthy cell, including a single cell spanning the full line. Whether those
    // cells represent line or word timing can only be decided from the complete song.
    val timedWords: List<Word> = if (validTimedWords(words, text)) words else emptyList()
    val hasWordTimingEvidence: Boolean = timedWords.any { it.startMs != startMs || it.endMs != endMs }
}

private fun validTimedWords(cells: List<Word>, text: String): Boolean {
    if (cells.isEmpty()) return false
    var offset = 0
    var previousStart = Long.MIN_VALUE
    for (i in cells.indices) {
        val word = cells[i]
        if (word.endMs < word.startMs || word.startMs < previousStart) return false
        val segment = word.text
        if (!text.regionMatches(offset, segment, 0, segment.length)) return false
        offset += segment.length
        previousStart = word.startMs
    }
    return offset == text.length
}

enum class PlaybackStatus { IDLE, BUFFERING, READY, ENDED }
enum class PlaybackMode(val label: String) {
    SEQUENTIAL("顺序播放"), REPEAT_ALL("列表循环"), REPEAT_ONE("单曲循环"), SHUFFLE("随机播放");

    fun next(): PlaybackMode = entries[(ordinal + 1) % entries.size]
}

data class PlaybackSnapshot(val track: Track?, val line: LyricLine?, val positionMs: Long,
                            val playing: Boolean, val status: PlaybackStatus,
                            val metadata: TrackMetadata = TrackMetadata(),
                            val lyrics: List<LyricLine> = emptyList(),
                            val playbackRate: Double = 1.0,
                            val usesWordTiming: Boolean = lyrics.ifEmpty { listOfNotNull(line) }
                                .any { it.hasWordTimingEvidence },
                            val playbackMode: PlaybackMode? = null,
                            val translationsResolved: Boolean = false) : java.io.Serializable

class CoverArtwork(val width: Int, val height: Int, internal val argb: IntArray) : java.io.Serializable
data class TrackMetadata(val durationMs: Long = 0, val coverRgb: Int? = null,
                         val cover: CoverArtwork? = null) : java.io.Serializable
