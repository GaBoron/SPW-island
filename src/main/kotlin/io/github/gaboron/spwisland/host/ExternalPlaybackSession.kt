// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.diagnostics.DiagnosticExecutors
import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.platform.LocalTrackMetadata
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** External playback owns the timeline until its provider relinquishes the local device. */
internal class ExternalPlaybackSession(
    private val host: PlaybackTimeline,
    private val performance: () -> PerformanceProfile,
    private val enabled: () -> Boolean,
    private val restoreHost: () -> Unit,
) : PlaybackSource, AutoCloseable {
    private val timeline = PlaybackTimeline()
    val client = ExternalPlaybackClient()
    @Volatile var current: ExternalPlayback? = null
        private set
    private val worker = DiagnosticExecutors.scheduled(IslandLog.threads("SPW Island external playback"))
    private val artwork = DiagnosticExecutors.pool(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
        IslandLog.threads("SPW Island external artwork"), ThreadPoolExecutor.DiscardOldestPolicy())
    @Volatile private var closed = false
    private var lyricsRevision = -1L
    private var requestedVolume: Double? = null
    private var volumeRequestedAt = 0L

    @Synchronized fun changeVolume(value: Double, absolute: Boolean): Double? {
        if (!value.isFinite()) return null
        val track = current ?: return null
        val now = System.nanoTime()
        val pending = requestedVolume?.takeIf { now - volumeRequestedAt < 2_000_000_000L }
        val next = (if (absolute) value else (pending ?: track.volumePercent / 100.0) + value).coerceIn(0.0, 1.0)
        if (!client.volume(track, (next * 100).toInt())) return null
        requestedVolume = next
        volumeRequestedAt = now
        return next
    }

    fun start() { worker.execute(::tick) }

    private fun tick() {
        if (closed) return
        try { update(if (enabled()) client.snapshot() else null) }
        finally {
            if (!closed) try {
                worker.schedule(::tick, if (enabled()) performance().externalPlaybackIntervalMs else 5_000L,
                    TimeUnit.MILLISECONDS)
            } catch (error: RejectedExecutionException) {
                if (!closed) throw error
            }
        }
    }

    override fun snapshot(): PlaybackSnapshot =
        if (current == null) host.snapshot() else timeline.snapshot()

    @Synchronized fun seekPreview(track: ExternalPlayback, positionMs: Long) {
        if (!closed && current?.identity == track.identity) timeline.seek(positionMs)
    }

    private fun update(next: ExternalPlayback?) {
        var restoreRequired = false
        var previousDuration = 0L
        var expectedRevision = -1L
        synchronized(this) {
            if (closed) return
            val previous = current
            current = next
            if (next == null) {
                if (previous != null) {
                    lyricsRevision = -1L
                    timeline.stateChanged(PlaybackStatus.IDLE)
                    restoreRequired = true
                }
            } else {
                previousDuration = previous?.durationMs ?: -1L
                val changedTrack = next.identity != previous?.identity
                if (changedTrack) {
                    requestedVolume = null
                    timeline.stateChanged(PlaybackStatus.IDLE)
                    timeline.trackChanged(Track(next.title, next.artist, "", next.identity))
                    timeline.stateChanged(PlaybackStatus.READY)
                    lyricsRevision = -1L
                } else if (next.title != previous.title || next.artist != previous.artist) {
                    timeline.updateTrackMetadata(Track(next.title, next.artist, "", next.identity))
                }
                if (!changedTrack && next.durationMs != previous.durationMs) {
                    timeline.metadataLoaded(timeline.trackGeneration(), timeline.snapshot().metadata.copy(durationMs = next.durationMs))
                }
                if (changedTrack || next.coverUrl != previous.coverUrl) {
                    val token = timeline.trackGeneration()
                    timeline.metadataLoaded(token, TrackMetadata(next.durationMs))
                    if (next.coverUrl.isNotBlank()) {
                        artwork.execute {
                            val value = LocalTrackMetadata.fromArtwork(0, readExternalArtwork(next.coverUrl))
                            synchronized(this) {
                                val selected = current
                                if (!closed && selected?.identity == next.identity && selected.coverUrl == next.coverUrl)
                                    timeline.metadataLoaded(token, value.copy(durationMs = selected.durationMs))
                            }
                        }
                    }
                }
                if (previous?.identity != next.identity || previous.playing != next.playing) timeline.playingChanged(next.playing)
                timeline.positionChanged(next.currentPosition())
                timeline.externalPlaybackRate(next.playbackSpeed)
                timeline.playbackModeChanged(next.playbackMode)
                expectedRevision = lyricsRevision
            }
        }
        if (restoreRequired) {
            restoreHost()
            return
        }
        if (next == null || closed) return
        val lyrics = client.lyrics(next, verifiedCurrent = true)
        val revision = lyrics?.revision ?: -1L
        if (revision != expectedRevision || next.durationMs != previousDuration) {
            val lines = if (lyrics == null || lyrics.format == "empty") emptyList() else
                CurrentLyricsDocument.external(lyrics, next.durationMs)
            synchronized(this) {
                if (!closed && current?.identity == next.identity) {
                    lyricsRevision = revision
                    timeline.lyricsChanged(lines)
                }
            }
        }
    }

    @Synchronized fun lyricsTarget(): LyricsTarget? {
        val active = current ?: return host.lyricsTarget()
        return timeline.lyricsTarget(AuthoritativeTrackIdentity.external(
            active.provider, active.uri, active.sessionId, active.trackRevision,
            active.sourceName.canonicalName, active.title, active.artist, active.durationMs,
        ))
    }

    override fun close() {
        synchronized(this) {
            closed = true
            current = null
        }
        worker.shutdownNow()
        artwork.shutdownNow()
    }
}
