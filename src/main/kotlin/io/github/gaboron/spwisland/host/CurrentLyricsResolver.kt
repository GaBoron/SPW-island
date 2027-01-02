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
    private val localTtml: (String) -> List<String> = LocalTtmlReader::candidates,
) : AutoCloseable {
    private val worker = DiagnosticExecutors.scheduled(IslandLog.threads("SPW Island lyrics api"))
    private var previous: LyricsTarget? = null
    private var applied: AuthoritativeLyricsSnapshot? = null
    private var document: LyricsDocument? = null
    private var localCandidates: List<String>? = null
    private var checkedHostLines: List<LyricLine>? = null
    private var localDocument: LyricsDocument? = null

    fun start() = worker.execute(::tick)

    private fun tick() {
        var active = false
        try {
            active = IslandLog.attempt("lyrics", "api.refresh_failed", ::refresh).getOrDefault(false)
        } finally {
            synchronized(this) {
                if (!worker.isShutdown) {
                    val delay = if (active) performance().lyricsApiIntervalMs else IDLE_INTERVAL_MS
                    worker.schedule(::tick, delay, TimeUnit.MILLISECONDS)
                }
            }
        }
    }

    internal fun refresh(): Boolean {
        val selected = target()
        if (previous != selected) {
            val sameTrack = previous?.timeline === selected?.timeline &&
                previous?.generation == selected?.generation &&
                previous?.identity?.path == selected?.identity?.path
            previous?.let { it.timeline.applyApiLyrics(it.generation, null) }
            previous = selected
            applied = null
            document = null
            if (!sameTrack) {
                localCandidates = null
                checkedHostLines = null
                localDocument = null
            }
        }
        if (selected == null) return false
        val snapshot = client.read()?.takeIf { LyricsTrackMatcher.matchesTrack(selected.identity, it.track) }
        if (snapshot !== applied) {
            val next = when (snapshot?.status) {
                "ready" -> CurrentLyricsDocument.read(snapshot, selected.identity.durationMs)
                "loading", "empty" -> LyricsDocument.EMPTY
                else -> null
            }
            // A rematch or restart may have overtaken a slow XML parse.
            if (snapshot?.status == "ready" && client.read() !== snapshot) return true
            if (worker.isShutdown || target() != selected) return true
            applied = snapshot
            document = next
        }
        val effective = document ?: resolveLocalTtml(selected)
        // ENDED can clear the timeline and return to READY between two polls.
        selected.timeline.applyApiLyrics(selected.generation, effective)
        return true
    }

    private fun resolveLocalTtml(selected: LyricsTarget): LyricsDocument? {
        if (selected.identity.isExternal || selected.identity.path.isBlank()) return null
        val hostLines = selected.timeline.hostLyricsLines()
        if (hostLines.isEmpty()) return null
        if (hostLines === checkedHostLines) return localDocument
        val candidates = localCandidates ?: localTtml(selected.identity.path).also { localCandidates = it }
        val resolved = candidates.firstNotNullOfOrNull { xml ->
            CurrentLyricsDocument.fromLocalTtml(hostLines, xml)
        }
        if (worker.isShutdown || target() != selected) return null
        checkedHostLines = hostLines
        localDocument = resolved
        return resolved
    }

    @Synchronized override fun close() {
        worker.shutdownNow()
    }

    private companion object {
        const val IDLE_INTERVAL_MS = 2_000L
    }
}
