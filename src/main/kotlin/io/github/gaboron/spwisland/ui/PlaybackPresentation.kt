// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import kotlin.math.exp

/**
 * Shared stateful presentation rules owned independently by each output (desktop panel and OBS canvas).
 * Holds no window, canvas, host reference, lock, or timer.
 */
internal class PlaybackPresentation {
    private val active = ActiveLyrics()
    private val progress = IslandProgressTransition()
    private var previousTrack: Track? = null
    private var lastLines: List<LyricLine> = emptyList()
    private var hasSelection = false

    val initialized: Boolean get() = hasSelection
    var transition = 1.0
        private set
    val bands = FloatArray(4)
    val progressMode: BackgroundProgressMode get() = progress.mode
    val progressOpacity: Double get() = progress.opacity
    val progressAnimating: Boolean get() = progress.animating

    fun select(
        snapshot: PlaybackSnapshot,
        settings: IslandSettings,
        dtSeconds: Double,
        snapTransition: Boolean
    ): List<LyricLine> {
        val visible = active.select(snapshot, settings.experimentalMultiLine)
        val changed = visible != lastLines || previousTrack != snapshot.track
        if (snapTransition) {
            transition = 1.0
            lastLines = visible
        } else {
            if (changed) {
                transition = 0.0
                lastLines = visible
            }
            transition = (transition + dtSeconds / IslandLyricPresentation.DURATION).coerceAtMost(1.0)
        }
        previousTrack = snapshot.track
        hasSelection = true
        return visible
    }

    fun smoothBands(levels: FloatArray, dtSeconds: Double) {
        for (i in bands.indices) {
            val target = levels.getOrElse(i) { 0f }.coerceIn(0f, 1f)
            val speed = if (target > bands[i]) 28 else 9
            bands[i] += (target - bands[i]) * (1 - exp(-dtSeconds * speed)).toFloat()
        }
    }

    fun sizeFactor(dtSeconds: Double, instant: Boolean): Double =
        if (instant) 1.0 else 1 - exp(-dtSeconds * 15)

    fun updateProgress(
        snapshot: PlaybackSnapshot,
        settings: IslandSettings,
        eligible: Boolean,
        dtSeconds: Double,
        instant: Boolean
    ) {
        val valid = settings.performance.renderBackgroundProgress &&
            snapshot.track != null &&
            snapshot.metadata.durationMs > 0 &&
            snapshot.status != PlaybackStatus.IDLE
        progress.update(valid && eligible, settings.backgroundProgress, dtSeconds, instant)
    }
}
