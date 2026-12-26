// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.diagnostics.DiagnosticExecutors
import io.github.gaboron.spwisland.diagnostics.IslandLog
import java.util.concurrent.TimeUnit

/** One background reader follows whichever timeline owns the desktop and OBS. */
internal class CurrentLyricsResolver(
    private val target: () -> LyricsTarget?,
    private val client: CurrentLyricsClient = CurrentLyricsClient(),
    private val performance: () -> PerformanceProfile = { PerformanceProfile.STANDARD },
) : AutoCloseable {
    private val worker = DiagnosticExecutors.scheduled(IslandLog.threads("SPW Island lyrics api"))
    private var previous: LyricsTarget? = null
    private var applied: AuthoritativeLyricsSnapshot? = null
    private var document: LyricsDocument? = null

    fun start() = worker.execute(::tick)

    private fun tick() {
        try {
            IslandLog.attempt("lyrics", "api.refresh_failed", ::refresh)
        } finally {
            synchronized(this) {
                if (!worker.isShutdown) worker.schedule(::tick, performance().lyricsApiIntervalMs, TimeUnit.MILLISECONDS)
            }
        }
    }

    internal fun refresh() {
        val selected = target()
        if (previous != selected) {
            previous?.let { it.timeline.applyApiLyrics(it.generation, null) }
            previous = selected
            applied = null
            document = null
        }
        if (selected == null) return
        val snapshot = client.read()?.takeIf { LyricsTrackMatcher.matchesTrack(selected.identity, it.track) }
        if (snapshot !== applied) {
            val next = when (snapshot?.status) {
                "ready" -> CurrentLyricsDocument.read(snapshot, selected.identity.durationMs)
                "loading", "empty" -> LyricsDocument.EMPTY
                else -> null
            }
            // A rematch or restart may have overtaken a slow XML parse.
            if (snapshot?.status == "ready" && client.read() !== snapshot) return
            if (worker.isShutdown || target() != selected) return
            applied = snapshot
            document = next
        }
        // ENDED can clear the timeline and return to READY between two polls.
        selected.timeline.applyApiLyrics(selected.generation, document)
    }

    @Synchronized override fun close() {
        worker.shutdownNow()
    }
}
