// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

/** Snapshot token identifying a full lyrics document for discarding stale async classification results. */
data class LyricsDocumentUpdate(
    val trackGeneration: Long,
    val documentVersion: Long,
    val rawLines: List<LyricLine>,
)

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
    private var docVersion = 0L
    // Host position and lyric callbacks can still arrive after pause; keep the displayed frame stable.
    private var pausedPresentation: PausedPresentation? = null
    private var awaitingPausedSeekLine = false

    @Synchronized fun trackChanged(value: Track): Long {
        if (track != value) {
            track = value
            generation++
            docVersion++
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
    @Synchronized fun documentVersion(): Long = docVersion
    @Synchronized fun externalPlaybackRate(value: Double) { clock.useRate(value) }
    @Synchronized fun playbackModeChanged(value: PlaybackMode?) { playbackMode = value }

    @Synchronized fun missingTrackGeneration(allowIdle: Boolean = false): Long? = generation.takeIf {
        track == null && status != PlaybackStatus.ENDED && (allowIdle || status != PlaybackStatus.IDLE)
    }

    /** Recovery preserves any position, state and lyrics already replayed by the host. */
    @Synchronized fun recoverTrack(token: Long, value: Track): Long? {
        if (generation != token || track != null || status == PlaybackStatus.ENDED) return null
        track = value
        docVersion++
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
    fun lyricsChanged(value: List<LyricLine>): LyricsDocumentUpdate? {
        val raw = value.filter {
            it.text.isNotBlank() && it.startMs >= 0 && it.endMs >= it.startMs
        }
        val initial = ChineseTranslation.classifyDocument(raw)
        val document = LyricsDocument.EMPTY.withUpdates(initial)
        return synchronized(this) {
            if (status == PlaybackStatus.ENDED) return@synchronized null
            // Every full snapshot is authoritative, including empty reload/clear notifications.
            docVersion++
            callbackLyrics = LyricsDocument.EMPTY
            hasLyricsSnapshot = true
            documentLyrics = document
            mergedLyrics = document
            val paused = pausedPresentation
            val retained = if (paused != null) paused.line else line
            line = retained?.let(document::canonical)
                ?: document.lastStarted(paused?.positionMs ?: clock.currentPosition())
            pausedPresentation = paused?.copy(line = line, lyrics = document)
            LyricsDocumentUpdate(generation, docVersion, raw)
        }
    }

    /** Applies async authoritative translation results only if track and document versions still match. */
    @Synchronized fun applyResolvedLyrics(
        trackGeneration: Long,
        documentVersion: Long,
        resolvedLines: List<LyricLine>,
    ): Boolean {
        if (trackGeneration != generation || documentVersion != docVersion ||
            !hasLyricsSnapshot || status == PlaybackStatus.ENDED
        ) return false
        val document = LyricsDocument.EMPTY.withUpdates(resolvedLines)
        if (document === documentLyrics) return true
        documentLyrics = document
        mergedLyrics = document
        val paused = pausedPresentation
        val retained = if (paused != null) paused.line else line
        line = retained?.let(document::canonical)
            ?: document.lastStarted(paused?.positionMs ?: clock.currentPosition())
        pausedPresentation = paused?.copy(line = line, lyrics = document)
        return true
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
            docVersion++
            if (value == PlaybackStatus.IDLE) { track = null; metadata = TrackMetadata(); generation++ }
        }
    }
    @Synchronized override fun snapshot(): PlaybackSnapshot {
        val now = clock.currentPosition()
        val currentLine = line ?: mergedLyrics.lastStarted(now)
        val current = PlaybackSnapshot(track, currentLine, now, clock.playing && status == PlaybackStatus.READY, status, metadata,
            mergedLyrics.lines, clock.rate, mergedLyrics.usesWordTiming, playbackMode,
            translationsResolved = hasLyricsSnapshot)
        val paused = pausedPresentation
        return if (!current.playing && paused != null && paused.track == track) current.copy(
            line = paused.line, positionMs = paused.positionMs, lyrics = paused.lyrics.lines,
            usesWordTiming = paused.lyrics.usesWordTiming
        ) else current
    }
    private data class PausedPresentation(val track: Track?, val line: LyricLine?,
                                          val positionMs: Long, val lyrics: LyricsDocument)
}
