// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

/** Serializes host callbacks and interpolates the host's one-second clock on a monotonic clock. */
fun interface PlaybackSource { fun snapshot(): PlaybackSnapshot }

class PlaybackTimeline(nanoTime: () -> Long = System::nanoTime) : PlaybackSource {
    private val clock = PlaybackClock(nanoTime)
    private var track: Track? = null
    private var line: LyricLine? = null
    private var callbackLyrics = LyricsDocument.EMPTY
    private var documentLyrics = LyricsDocument.EMPTY
    private var mergedLyrics = LyricsDocument.EMPTY
    private var hasLyricsSnapshot = false
    private val status get() = clock.status
    private var playbackMode: PlaybackMode? = null
    private var metadata = TrackMetadata()
    private var generation = 0L
    private var mediaId = ""
    // null hands control back to the host. An empty API document suppresses host rows.
    private var apiLyrics: LyricsDocument? = null
    // Host position and lyric callbacks can still arrive after pause; keep the displayed frame stable.
    private var pausedPresentation: PausedPresentation? = null
    private var awaitingPausedSeekLine = false

    @Synchronized fun trackChanged(value: Track, id: String = ""): Long {
        val changedId = id.isNotBlank() && mediaId.isNotBlank() && id != mediaId
        mediaId = id
        if (track != value || changedId) {
            track = value
            generation++
            apiLyrics = null
            metadata = TrackMetadata()
            line = null
            callbackLyrics = LyricsDocument.EMPTY
            documentLyrics = LyricsDocument.EMPTY
            mergedLyrics = LyricsDocument.EMPTY
            hasLyricsSnapshot = false
            clock.trackChanged()
            pausedPresentation = null
            awaitingPausedSeekLine = false
        }
        return generation
    }
    @Synchronized fun metadataLoaded(token: Long, value: TrackMetadata) {
        if (generation == token && track != null) metadata = value
    }
    /** Late source metadata updates retain the selected track's clock, lyrics and seek acknowledgement. */
    @Synchronized fun updateTrackMetadata(value: Track) {
        if (value.playbackId.isBlank() || value.playbackId != track?.playbackId) return
        track = value
        pausedPresentation = pausedPresentation?.copy(track = value)
    }
    @Synchronized fun trackGeneration(): Long = generation
    @Synchronized internal fun lyricsTarget(external: AuthoritativeTrackIdentity? = null): LyricsTarget? {
        val selected = track ?: return null
        if (status == PlaybackStatus.ENDED) return null
        return LyricsTarget(this, generation, external ?: AuthoritativeTrackIdentity.host(
            mediaId, selected.path, selected.title, selected.artist, metadata.durationMs))
    }

    @Synchronized internal fun applyApiLyrics(token: Long, document: LyricsDocument?) {
        if (token == generation && status != PlaybackStatus.ENDED) apiLyrics = document
    }

    @Synchronized internal fun hostLyricsLines(): List<LyricLine> =
        if (hasLyricsSnapshot) documentLyrics.lines else emptyList()
    @Synchronized fun externalPlaybackRate(value: Double) { clock.useRate(value) }
    @Synchronized fun playbackModeChanged(value: PlaybackMode?) { playbackMode = value }

    @Synchronized fun missingTrackGeneration(allowIdle: Boolean = false): Long? = generation.takeIf {
        track == null && status != PlaybackStatus.ENDED && (allowIdle || status != PlaybackStatus.IDLE)
    }

    /** Recovery preserves any position, state and lyrics already replayed by the host. */
    @Synchronized fun recoverTrack(token: Long, value: Track, id: String = ""): Long? {
        if (generation != token || track != null || status == PlaybackStatus.ENDED) return null
        track = value
        mediaId = id
        return ++generation
    }
    @Synchronized fun lineChanged(value: LyricLine?) {
        // Null/blank callbacks mark instrumental gaps, not a request to erase the last lyric.
        if (value != null && value.text.isNotBlank()) {
            // A full reload replaces the source. Late rows from the previous source cannot join it.
            val active = if (hasLyricsSnapshot) documentLyrics.canonical(value) ?: return else value
            line = active
            // Public callbacks already carry start/end time. Retaining emitted lines is enough to
            // reconstruct overlaps while the host's full snapshot is loading.
            val updated = if (hasLyricsSnapshot) callbackLyrics else callbackLyrics.withUpdates(listOf(active))
            if (updated !== callbackLyrics) {
                callbackLyrics = updated
                mergedLyrics = if (documentLyrics.lines.isEmpty()) updated
                    else documentLyrics.withUpdates(updated.lines)
            }
            if (awaitingPausedSeekLine) {
                pausedPresentation = PausedPresentation(track, active,
                    pausedPresentation?.positionMs ?: clock.position, mergedLyrics)
                awaitingPausedSeekLine = false
            }
        }
    }
    fun lyricsChanged(value: List<LyricLine>) {
        val token = trackGeneration()
        val raw = value.filter {
            it.text.isNotBlank() && it.startMs >= 0 && it.endMs >= it.startMs
        }
        val normalized = markSynthesizedEnds(raw)
        val initial = ChineseTranslation.classifyDocument(normalized)
        val document = LyricsDocument.EMPTY.withUpdates(initial)
        synchronized(this) {
            if (token != generation || status == PlaybackStatus.ENDED) return
            // Every full snapshot is authoritative, including empty reload/clear notifications.
            callbackLyrics = LyricsDocument.EMPTY
            hasLyricsSnapshot = true
            documentLyrics = document
            mergedLyrics = document
            val paused = pausedPresentation
            val retained = if (paused != null) paused.line else line
            line = retained?.let(document::canonical)
                ?: document.lastStarted(paused?.positionMs ?: clock.currentPosition())
            pausedPresentation = paused?.copy(line = line, lyrics = document)
        }
    }

    @Synchronized fun positionChanged(value: Long) { clock.positionChanged(value) }
    @Synchronized fun seek(value: Long) {
        clock.seek(value)
        // Await the host's replacement line; do not retain text from before a seek.
        line = null
        if (!clock.playing) {
            pausedPresentation = PausedPresentation(track, null, clock.position, mergedLyrics)
            awaitingPausedSeekLine = true
        }
    }
    @Synchronized fun playingChanged(value: Boolean) {
        val wasPlaying = clock.playing
        clock.playingChanged(value)
        if (value) {
            pausedPresentation = null
            awaitingPausedSeekLine = false
        } else if (wasPlaying) {
            val position = clock.position
            pausedPresentation = PausedPresentation(track, line ?: mergedLyrics.lastStarted(position), position, mergedLyrics)
            awaitingPausedSeekLine = false
        }
    }
    @Synchronized fun stateChanged(value: PlaybackStatus) {
        clock.stateChanged(value)
        if (value == PlaybackStatus.IDLE || value == PlaybackStatus.ENDED) {
            line = null
            callbackLyrics = LyricsDocument.EMPTY
            documentLyrics = LyricsDocument.EMPTY
            mergedLyrics = LyricsDocument.EMPTY
            hasLyricsSnapshot = false
            pausedPresentation = null
            awaitingPausedSeekLine = false
            apiLyrics = null
            if (value == PlaybackStatus.IDLE) { track = null; mediaId = ""; metadata = TrackMetadata(); generation++ }
        }
    }
    @Synchronized override fun snapshot(): PlaybackSnapshot {
        val now = clock.currentPosition()
        val playing = clock.playing && status == PlaybackStatus.READY
        apiLyrics?.let { document ->
            val position = if (playing) now else pausedPresentation?.positionMs ?: now
            return PlaybackSnapshot(track, document.lastStarted(position), position, playing, status, metadata,
                document.lines, clock.rate, document.usesWordTiming, playbackMode, translationsResolved = true)
        }
        val paused = pausedPresentation
        if (!playing && paused != null && paused.track == track) {
            return PlaybackSnapshot(track, paused.line, paused.positionMs, false, status, metadata,
                paused.lyrics.lines, clock.rate, paused.lyrics.usesWordTiming, playbackMode,
                translationsResolved = hasLyricsSnapshot)
        }
        val currentLine = line ?: mergedLyrics.lastStarted(now)
        return PlaybackSnapshot(track, currentLine, now, playing, status, metadata,
            mergedLyrics.lines, clock.rate, mergedLyrics.usesWordTiming, playbackMode,
            translationsResolved = hasLyricsSnapshot)
    }
    private data class PausedPresentation(val track: Track?, val line: LyricLine?,
                                          val positionMs: Long, val lyrics: LyricsDocument)

    companion object {
        // Host LRC parsers commonly fill endMs with the next line's startMs when the source has no
        // explicit end timestamps. Detect that zero-gap, line-only pattern so the 4s fallback applies.
        private fun markSynthesizedEnds(lines: List<LyricLine>): List<LyricLine> {
            if (lines.any { it.hasWordTimingEvidence }) return lines
            val distinctStarts = lines.map { it.startMs }.distinct().sorted()
            if (distinctStarts.size < 3) return lines
            val nextStart = distinctStarts.zipWithNext().toMap()
            val synthesized = lines.all { line ->
                val expected = nextStart[line.startMs]
                expected == null || line.endMs == expected
            }
            if (!synthesized) return lines
            return lines.map { if (it.hasExplicitEnd) it.copy(hasExplicitEnd = false) else it }
        }
    }
}
