// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

import java.net.URI
import java.nio.file.Path
import kotlin.math.abs

/** Track identity for verifying whether an in-process SPW Lyrics snapshot belongs to the active song. */
internal data class AuthoritativeTrackIdentity(
    val trackId: String = "",
    val path: String = "",
    val title: String = "",
    val artist: String = "",
    val durationMs: Long = 0L,
    val playbackProvider: String = "",
    val playbackUri: String = "",
    val playbackSessionId: String = "",
    val playbackTrackRevision: Long = 0L,
    val playbackObjectName: String = "",
) {
    val isExternal: Boolean
        get() = playbackProvider.isNotBlank() || playbackUri.isNotBlank() ||
            playbackSessionId.isNotBlank() || playbackObjectName.isNotBlank() || playbackTrackRevision != 0L

    companion object {
        fun host(trackId: String, path: String, title: String, artist: String, durationMs: Long) =
            AuthoritativeTrackIdentity(
                trackId = trackId.trim(),
                path = path.trim(),
                title = title.trim(),
                artist = artist.trim(),
                durationMs = durationMs.coerceAtLeast(0L),
            )

        fun external(
            provider: String,
            uri: String,
            sessionId: String,
            trackRevision: Long,
            objectName: String,
            title: String,
            artist: String,
            durationMs: Long,
        ) = AuthoritativeTrackIdentity(
            title = title.trim(),
            artist = artist.trim(),
            durationMs = durationMs.coerceAtLeast(0L),
            playbackProvider = provider.trim(),
            playbackUri = uri.trim(),
            playbackSessionId = sessionId.trim(),
            playbackTrackRevision = trackRevision,
            playbackObjectName = objectName.trim(),
        )
    }
}

/** One structured line from SPW Lyrics JMX v1 with separated translation and romanization roles. */
internal data class AuthoritativeLyricLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val translation: String,
    val romanization: String,
    val background: Boolean = false,
    val agent: String = "",
)

/** Read-only snapshot decoded from dev.gaboron.spw:type=Lyrics,version=1. */
internal data class AuthoritativeLyricsSnapshot(
    val sessionId: String,
    val revision: Long,
    val trackRevision: Long,
    val trackKey: String,
    val track: AuthoritativeTrackIdentity,
    val status: String,
    val updating: Boolean,
    val offsetMs: Long,
    val lines: List<AuthoritativeLyricLine>,
)

internal data class LyricsResolutionResult(
    val lines: List<LyricLine>,
    val matchedTrack: Boolean,
    val matchedLines: Int,
    val usedAuthoritativeApi: Boolean,
)

/**
 * Pure domain matcher combining SPW Lyrics' authoritative separated fields with conservative
 * whole-document fallback for unmatched lines.
 */
internal object LyricsTranslationMatcher {
    private val whitespaceRuns = Regex("""[ \u3000\t]+""")
    private val artistSeparators = Regex("""\s*(?:/|,|、|;)\s*""")
    private val windowsPathPrefix = Regex("""^[A-Za-z]:[\\/].*""")
    private val uriSchemePrefix = Regex("""^[A-Za-z][A-Za-z0-9+.-]*:""")
    private const val TIMESTAMP_TOLERANCE_MS = 500L
    private const val DURATION_TOLERANCE_MS = 5_000L

    fun matchesTrack(expected: AuthoritativeTrackIdentity, actual: AuthoritativeTrackIdentity): Boolean {
        if (expected.isExternal != actual.isExternal) return false
        if (expected.isExternal) {
            return expected.playbackProvider.isNotBlank() &&
                expected.playbackProvider == actual.playbackProvider &&
                expected.playbackSessionId == actual.playbackSessionId &&
                expected.playbackTrackRevision == actual.playbackTrackRevision &&
                expected.playbackUri == actual.playbackUri &&
                expected.playbackObjectName == actual.playbackObjectName
        }

        if (expected.trackId.isNotBlank() && actual.trackId.isNotBlank() &&
            expected.trackId != actual.trackId
        ) return false

        val expectedPath = normalizePath(expected.path)
        val actualPath = normalizePath(actual.path)
        val pathMatched = expectedPath.isNotEmpty() && actualPath.isNotEmpty() && expectedPath == actualPath
        if (expectedPath.isNotEmpty() && actualPath.isNotEmpty() && !pathMatched) return false

        val expectedTitle = normalizeText(expected.title)
        val actualTitle = normalizeText(actual.title)
        if (expectedTitle.isNotEmpty() && actualTitle.isNotEmpty() && expectedTitle != actualTitle) return false

        if (expected.durationMs > 0L && actual.durationMs > 0L &&
            abs(expected.durationMs - actual.durationMs) > DURATION_TOLERANCE_MS
        ) return false

        if (pathMatched) return true
        if (expected.trackId.isNotBlank() && expected.trackId == actual.trackId) return true

        val expectedArtists = normalizeArtists(expected.artist)
        val actualArtists = normalizeArtists(actual.artist)
        return expectedTitle.isNotEmpty() && expectedTitle == actualTitle &&
            expectedArtists.isNotEmpty() && expectedArtists == actualArtists
    }

    fun resolve(
        rawLines: List<LyricLine>,
        expectedTrack: AuthoritativeTrackIdentity?,
        snapshot: AuthoritativeLyricsSnapshot?,
    ): LyricsResolutionResult {
        val fallbackLines = ChineseTranslation.classifyDocument(rawLines)
        if (rawLines.isEmpty() || expectedTrack == null || snapshot == null) {
            return LyricsResolutionResult(fallbackLines, matchedTrack = false, matchedLines = 0, usedAuthoritativeApi = false)
        }
        if (!matchesTrack(expectedTrack, snapshot.track)) {
            return LyricsResolutionResult(fallbackLines, matchedTrack = false, matchedLines = 0, usedAuthoritativeApi = false)
        }
        if (snapshot.status != "ready" || snapshot.lines.isEmpty()) {
            return LyricsResolutionResult(fallbackLines, matchedTrack = true, matchedLines = 0, usedAuthoritativeApi = false)
        }

        val shift = chooseOffsetShift(rawLines, snapshot.lines, snapshot.offsetMs)
        val indexedTimed = snapshot.lines.withIndex()
            .filter { it.value.startMs >= 0L }
            .groupBy { normalizeText(it.value.text) }
        val indexedPlain = snapshot.lines
            .filter { it.startMs < 0L }
            .groupBy { normalizeText(it.text) }
        val consumedTimed = BooleanArray(snapshot.lines.size)
        var matchedLines = 0

        val resolved = rawLines.mapIndexed { index, raw ->
            val key = normalizeText(raw.text)
            val matchedApi = findTimedMatch(raw, key, shift, indexedTimed, consumedTimed)
                ?: findUnambiguousPlainMatch(key, indexedPlain)
            if (matchedApi != null) {
                matchedLines++
                // Authoritative API field wins unconditionally; never substitute romanization or
                // local guessing when translation is blank.
                val authoritativeTranslation = matchedApi.translation.trim().ifBlank { null }
                if (authoritativeTranslation == raw.translation) raw else raw.copy(translation = authoritativeTranslation)
            } else {
                fallbackLines[index]
            }
        }

        return LyricsResolutionResult(
            lines = resolved,
            matchedTrack = true,
            matchedLines = matchedLines,
            usedAuthoritativeApi = matchedLines > 0,
        )
    }

    private fun chooseOffsetShift(
        rawLines: List<LyricLine>,
        apiLines: List<AuthoritativeLyricLine>,
        offsetMs: Long,
    ): Long {
        if (offsetMs == 0L) return 0L
        val timedByText = apiLines.filter { it.startMs >= 0L }.groupBy { normalizeText(it.text) }
        var shiftedHits = 0
        var unshiftedHits = 0
        for (raw in rawLines) {
            val candidates = timedByText[normalizeText(raw.text)] ?: continue
            if (candidates.any { abs(raw.startMs - (it.startMs + offsetMs).coerceAtLeast(0L)) <= TIMESTAMP_TOLERANCE_MS }) {
                shiftedHits++
            }
            if (candidates.any { abs(raw.startMs - it.startMs) <= TIMESTAMP_TOLERANCE_MS }) {
                unshiftedHits++
            }
        }
        // Prefer shifted timestamps on ties because the API contract leaves offsetMs unapplied.
        return if (shiftedHits >= unshiftedHits) offsetMs else 0L
    }

    private fun findTimedMatch(
        raw: LyricLine,
        key: String,
        shift: Long,
        indexedTimed: Map<String, List<IndexedValue<AuthoritativeLyricLine>>>,
        consumed: BooleanArray,
    ): AuthoritativeLyricLine? {
        val candidates = indexedTimed[key] ?: return null
        val best = candidates
            .filter { (idx, api) ->
                !consumed[idx] &&
                    abs(raw.startMs - (api.startMs + shift).coerceAtLeast(0L)) <= TIMESTAMP_TOLERANCE_MS
            }
            .minWithOrNull(compareBy<IndexedValue<AuthoritativeLyricLine>>(
                { abs(raw.startMs - (it.value.startMs + shift).coerceAtLeast(0L)) },
                {
                    if (it.value.endMs >= 0L) abs(raw.endMs - (it.value.endMs + shift).coerceAtLeast(0L))
                    else Long.MAX_VALUE
                },
                { it.index },
            ))
            ?: return null
        consumed[best.index] = true
        return best.value
    }

    private fun findUnambiguousPlainMatch(
        key: String,
        indexedPlain: Map<String, List<AuthoritativeLyricLine>>,
    ): AuthoritativeLyricLine? {
        if (key.isEmpty()) return null
        val candidates = indexedPlain[key] ?: return null
        val first = candidates.first()
        val firstTranslation = first.translation.trim()
        val firstRomanization = first.romanization.trim()
        val consistent = candidates.all {
            it.translation.trim() == firstTranslation && it.romanization.trim() == firstRomanization
        }
        return if (consistent) first else null
    }

    private fun normalizeText(text: String): String =
        text.trim().replace(whitespaceRuns, " ")

    private fun normalizeArtists(artist: String): Set<String> =
        artist.trim().split(artistSeparators)
            .map { normalizeText(it).lowercase() }
            .filter(String::isNotEmpty)
            .toSet()

    private fun normalizePath(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val local = when {
            windowsPathPrefix.matches(trimmed) || trimmed.startsWith("\\\\") -> trimmed
            else -> runCatching {
                val uri = URI(trimmed)
                if (uri.scheme?.lowercase() == "file") Path.of(uri).toString() else trimmed
            }.getOrElse {
                if (uriSchemePrefix.containsMatchIn(trimmed)) trimmed else trimmed
            }
        }
        return local.replace('/', '\\').lowercase()
    }
}
