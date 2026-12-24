// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.core.AuthoritativeLyricsSnapshot
import io.github.gaboron.spwisland.core.AuthoritativeTrackIdentity
import io.github.gaboron.spwisland.core.LyricsDocumentUpdate
import io.github.gaboron.spwisland.core.LyricsResolutionResult
import io.github.gaboron.spwisland.core.LyricsTranslationMatcher
import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.core.PlaybackTimeline
import io.github.gaboron.spwisland.diagnostics.DiagnosticExecutors
import io.github.gaboron.spwisland.diagnostics.IslandLog
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Resolves authoritative translations asynchronously on full lyric document updates.
 * Never runs on frame ticks, position callbacks, or UI rendering.
 */
internal class LyricsTranslationResolver(
    private val timeline: PlaybackTimeline,
    private val client: CurrentLyricsClient = CurrentLyricsClient(),
    private val performance: () -> PerformanceProfile = { PerformanceProfile.STANDARD },
    private val enabled: () -> Boolean = { true },
    private val executor: ScheduledExecutorService = DiagnosticExecutors.scheduled(
        IslandLog.threads("SPW Island lyrics api")
    ).apply { removeOnCancelPolicy = true },
    private val ownsExecutor: Boolean = true,
) : AutoCloseable {
    private data class Request(val trackGeneration: Long, val documentVersion: Long)

    private var active: Request? = null
    private var pending: Future<*>? = null
    private var closed = false

    @Synchronized fun resolve(
        update: LyricsDocumentUpdate,
        expectedTrack: () -> AuthoritativeTrackIdentity?,
    ) {
        if (closed || !enabled() || update.rawLines.isEmpty()) {
            cancel()
            return
        }
        val request = Request(update.trackGeneration, update.documentVersion)
        active = request
        pending?.cancel(true)
        pending = executor.submit {
            attempt(request, update, expectedTrack, attemptIndex = 0, lastAppliedRevision = -1L)
        }
    }

    @Synchronized fun cancel() {
        active = null
        pending?.cancel(true)
        pending = null
    }

    private fun attempt(
        request: Request,
        update: LyricsDocumentUpdate,
        expectedTrack: () -> AuthoritativeTrackIdentity?,
        attemptIndex: Int,
        lastAppliedRevision: Long,
    ) {
        if (!isCurrent(request)) return
        if (!client.isAvailable()) return

        val snapshot = client.read()
        if (!isCurrent(request)) return

        val expected = expectedTrack()
        val result = LyricsTranslationMatcher.resolve(update.rawLines, expected, snapshot)
        if (!isCurrent(request)) return

        var appliedRevision = lastAppliedRevision
        if (snapshot != null && result.matchedTrack && snapshot.status == "ready" &&
            snapshot.revision != lastAppliedRevision
        ) {
            if (!timeline.applyResolvedLyrics(update.trackGeneration, update.documentVersion, result.lines)) {
                return
            }
            appliedRevision = snapshot.revision
            IslandLog.event(
                "lyrics",
                "api.resolved",
                mapOf(
                    "generation" to update.trackGeneration,
                    "docVersion" to update.documentVersion,
                    "matchedLines" to result.matchedLines,
                    "totalLines" to update.rawLines.size,
                    "updating" to snapshot.updating,
                ),
            )
        }

        val profile = performance()
        if (attemptIndex < profile.lyricsApiMaxRetries && shouldRetry(snapshot, result, update.rawLines.isNotEmpty())) {
            synchronized(this) {
                if (!isCurrentLocked(request)) return
                pending = executor.schedule(
                    { attempt(request, update, expectedTrack, attemptIndex + 1, appliedRevision) },
                    profile.lyricsApiRetryDelayMs,
                    TimeUnit.MILLISECONDS,
                )
            }
        }
    }

    private fun shouldRetry(
        snapshot: AuthoritativeLyricsSnapshot?,
        result: LyricsResolutionResult,
        hasLines: Boolean,
    ): Boolean = when {
        snapshot == null -> true
        !result.matchedTrack -> true
        snapshot.status == "loading" -> true
        snapshot.updating -> true
        snapshot.status == "ready" && result.matchedLines == 0 && hasLines -> true
        else -> false
    }

    @Synchronized private fun isCurrent(request: Request): Boolean = isCurrentLocked(request)

    private fun isCurrentLocked(request: Request): Boolean {
        if (closed || !enabled() || active != request) return false
        return timeline.trackGeneration() == request.trackGeneration &&
            timeline.documentVersion() == request.documentVersion
    }

    @Synchronized override fun close() {
        closed = true
        active = null
        pending?.cancel(true)
        pending = null
        if (ownsExecutor) executor.shutdownNow()
    }
}
