// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import java.awt.Font
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import io.github.gaboron.spwisland.longtone.LongToneAnalysis

/** Prepares a few imminent lines without waiting on the presentation thread or warming an entire song. */
internal class IslandLyricsPreparation(private val layouts: IslandLyricsLayout.Cache,
                                      private val longTones: LongToneAnalysis,
                                      private val report: (Throwable) -> Unit) : AutoCloseable {
    private val worker = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(1),
        { task -> Thread(task, "island-lyrics-preparation").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy()).apply { allowCoreThreadTimeOut(true) }
    private var track: Track? = null
    private var line: LyricLine? = null
    private var lyrics: List<LyricLine>? = null
    private var settings: IslandSettings? = null
    private var coverRgb: Int? = null
    private var position = 0L
    @Volatile private var generation = 0L
    @Volatile private var closed = false
    @Volatile var preparedHeight = 0
        private set
    private var analyzedTrack: Track? = null

    fun update(snapshot: PlaybackSnapshot, nextSettings: IslandSettings) {
        if (closed) return
        val jumped = abs(snapshot.positionMs - position) > 3_000
        position = snapshot.positionMs
        if (!jumped && track == snapshot.track && line == snapshot.line && lyrics === snapshot.lyrics &&
            settings == nextSettings && coverRgb == snapshot.metadata.coverRgb) return
        track = snapshot.track; line = snapshot.line; lyrics = snapshot.lyrics
        settings = nextSettings; coverRgb = snapshot.metadata.coverRgb
        val request = ++generation
        try {
            worker.execute {
                if (!isCurrent(request)) return@execute
                runCatching { prepare(snapshot, nextSettings, request) }.onFailure(report)
            }
        } catch (_: RejectedExecutionException) { /* Closing the panel cancels optional preparation. */ }
    }

    private fun isCurrent(request: Long) = !closed && request == generation

    private fun prepare(snapshot: PlaybackSnapshot, settings: IslandSettings, request: Long) {
        if (analyzedTrack != snapshot.track) {
            longTones.clear()
            analyzedTrack = snapshot.track
        }
        val profile = settings.performance
        var upcomingHeight = 0
        snapshot.forEachPreparationSample(profile, { isCurrent(request) }) { sample ->
            val layout = layouts.forSnapshot(sample, settings)
            if (!isCurrent(request)) return
            upcomingHeight = maxOf(upcomingHeight, layout.preferredHeight)
            for (block in layout.blocks) {
                if (!isCurrent(request)) return
                // The native GPU painter uses outlines for every line, including low-performance text.
                block.shapedMain.outline
                block.shapedSub?.outline
                if (settings.karaoke && profile.detailedKaraoke && block.timedWords.isNotEmpty()) {
                    if (!isCurrent(request)) return
                    if (block.allowLongTone) longTones.forWords(block.timedWords)
                    if (!isCurrent(request)) return
                    WordGeometry.ready(block.shapedMain, block.main, block.timedWords)
                }
            }
        }
        if (!isCurrent(request)) return
        preparedHeight = upcomingHeight
        LyricTypography.shape(trackLabel(snapshot.track), SystemUiFont.derive(Font.PLAIN, 12f))
    }

    override fun close() {
        closed = true; generation++; worker.shutdownNow()
    }

    companion object {
        fun trackLabel(track: Track?): String = listOfNotNull(track?.title, track?.artist)
            .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "在 SPW 中播放音乐" }
    }
}

/** Prepare the current frame before searching ahead. A newer seek can supersede any sample. */
internal inline fun PlaybackSnapshot.forEachPreparationSample(
    profile: PerformanceProfile,
    isCurrent: () -> Boolean,
    prepare: (PlaybackSnapshot) -> Unit
) {
    if (!isCurrent()) return
    prepare(this)
    if (!isCurrent()) return
    var index = lyrics.firstStartingAfter(reachedLyricPositionMs)
    var remaining = profile.lyricLookAhead
    while (remaining > 0 && index < lyrics.size && isCurrent()) {
        val next = lyrics[index++]
        if (next.text.isBlank()) continue
        prepare(copy(line = next, positionMs = next.startMs))
        remaining--
    }
}
