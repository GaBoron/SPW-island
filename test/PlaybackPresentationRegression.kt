// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import kotlin.math.exp

internal fun checkPlaybackPresentation() {
    val lineA = LyricLine(0, 1500, "First line", null, emptyList())
    val lineB = LyricLine(1500, 3000, "Second line", null, emptyList())
    val lineC = LyricLine(1200, 2600, "Overlap", null, emptyList())
    val track1 = Track("Song 1", "Artist", "")
    val track2 = Track("Song 2", "Artist", "")
    val meta = TrackMetadata(durationMs = 4000)
    val standard = IslandSettings(
        experimentalMultiLine = true,
        backgroundProgress = BackgroundProgressMode.FILL
    )
    val low = standard.copy(lowPerformance = true)

    // 1. Bands smoothing: exact attack(28)/release(9) formula, clamping, missing values, and 5th impact ignored.
    val pBands = PlaybackPresentation()
    pBands.smoothBands(floatArrayOf(1.5f, -0.2f, 0.5f, 0.8f, 0.99f), 0.016)
    val attack = (1 - exp(-0.016 * 28)).toFloat()
    check(pBands.bands[0] == 1.0f * attack)
    check(pBands.bands[1] == 0.0f)
    check(pBands.bands[2] == 0.5f * attack)
    check(pBands.bands[3] == 0.8f * attack)
    val prev3 = pBands.bands[3]
    pBands.smoothBands(floatArrayOf(0.5f), 0.016) // missing indices default to 0 and release at speed 9
    val release = (1 - exp(-0.016 * 9)).toFloat()
    check(pBands.bands[3] == prev3 + (0f - prev3) * release)

    // 2. Size factor matches exact formula.
    check(pBands.sizeFactor(0.016, true) == 1.0)
    check(pBands.sizeFactor(0.016, false) == 1 - exp(-0.016 * 15))

    // 3. Lyric selection & transition: desktop first frame vs waking vs OBS first frame vs low-performance.
    val desktop = PlaybackPresentation()
    val snap1 = PlaybackSnapshot(track1, lineA, 200, true, PlaybackStatus.READY, meta, listOf(lineA, lineB, lineC))
    val firstDesktop = desktop.select(snap1, standard, 0.016, snapTransition = false)
    check(firstDesktop == listOf(lineA))
    check(desktop.transition == (0.016 / IslandLyricPresentation.DURATION).coerceAtMost(1.0))

    val obs = PlaybackPresentation()
    check(!obs.initialized)
    val firstObs = obs.select(snap1, standard, 0.016, snapTransition = !obs.initialized)
    check(obs.initialized && firstObs == listOf(lineA) && obs.transition == 1.0)

    // Track change resets transition when not snapped; waking snaps directly to 1.0.
    val snap2 = snap1.copy(track = track2)
    desktop.select(snap2, standard, 0.05, snapTransition = false)
    check(desktop.transition == (0.05 / IslandLyricPresentation.DURATION).coerceAtMost(1.0))
    desktop.select(snap2.copy(positionMs = 1600, line = lineB), standard, 0.016, snapTransition = true)
    check(desktop.transition == 1.0)

    // 4. Progress eligibility and mode switch fade-out.
    val pProg = PlaybackPresentation()
    pProg.updateProgress(snap1, standard, eligible = true, dtSeconds = 0.05, instant = false)
    check(pProg.progressMode == BackgroundProgressMode.FILL && pProg.progressOpacity > 0.0)
    // Switching to OFF keeps outgoing FILL mode while fading out.
    pProg.updateProgress(snap1, standard.copy(backgroundProgress = BackgroundProgressMode.OFF),
        eligible = true, dtSeconds = 0.016, instant = false)
    check(pProg.progressMode == BackgroundProgressMode.FILL && pProg.progressOpacity > 0.0)
    // Disabling eligibility (e.g. desktop expanded) fades out cleanly.
    repeat(30) {
        pProg.updateProgress(snap1, standard, eligible = false, dtSeconds = 0.016, instant = false)
    }
    check(pProg.progressOpacity == 0.0)
    // Low performance disables background progress.
    pProg.updateProgress(snap1, low, eligible = true, dtSeconds = 0.05, instant = true)
    check(pProg.progressOpacity == 0.0)

    // 5. Interleaved dual-output isolation (120/30, 60/60, 15/15 Hz) matches solo execution exactly.
    data class StepState(val lines: List<LyricLine>, val transition: Double, val bands: List<Float>,
                         val mode: BackgroundProgressMode, val opacity: Double)

    fun runSolo(rateHz: Int, frames: Int, isObs: Boolean, reverseSeekAt: Int? = null, lowAt: Int? = null): List<StepState> {
        val pres = PlaybackPresentation()
        val dt = 1.0 / rateHz
        return (0 until frames).map { i ->
            val pos = when {
                reverseSeekAt != null && i >= reverseSeekAt -> 200L + (i - reverseSeekAt) * 40L
                else -> i * (1000L / rateHz)
            }
            val cfg = if (lowAt != null && i >= lowAt) low else standard
            val snap = PlaybackSnapshot(track1, lineA, pos, true, PlaybackStatus.READY, meta, listOf(lineA, lineB, lineC))
            val instant = (isObs && !pres.initialized) || !cfg.performance.animateLayout
            val visible = pres.select(snap, cfg, dt, snapTransition = instant)
            pres.smoothBands(floatArrayOf(0.2f, 0.5f, 0.7f, 0.3f, 0.9f), dt)
            pres.updateProgress(snap, cfg, eligible = isObs || i % 10 != 0, dtSeconds = dt, instant = instant)
            StepState(visible, pres.transition, pres.bands.toList(), pres.progressMode, pres.progressOpacity)
        }
    }

    for ((deskHz, obsHz) in listOf(120 to 30, 60 to 60, 15 to 15)) {
        val soloDesk = runSolo(deskHz, 60, isObs = false, reverseSeekAt = 35, lowAt = 48)
        val soloObs = runSolo(obsHz, 60, isObs = true)
        val interDesk = PlaybackPresentation()
        val interObs = PlaybackPresentation()
        val outDesk = mutableListOf<StepState>()
        val outObs = mutableListOf<StepState>()
        val deskDt = 1.0 / deskHz
        val obsDt = 1.0 / obsHz
        for (i in 0 until 60) {
            val dPos = if (i >= 35) 200L + (i - 35) * 40L else i * (1000L / deskHz)
            val dCfg = if (i >= 48) low else standard
            val dSnap = PlaybackSnapshot(track1, lineA, dPos, true, PlaybackStatus.READY, meta, listOf(lineA, lineB, lineC))
            val dInstant = !dCfg.performance.animateLayout
            val dVis = interDesk.select(dSnap, dCfg, deskDt, snapTransition = dInstant)
            interDesk.smoothBands(floatArrayOf(0.2f, 0.5f, 0.7f, 0.3f, 0.9f), deskDt)
            interDesk.updateProgress(dSnap, dCfg, eligible = i % 10 != 0, dtSeconds = deskDt, instant = dInstant)
            outDesk.add(StepState(dVis, interDesk.transition, interDesk.bands.toList(),
                interDesk.progressMode, interDesk.progressOpacity))

            val oPos = i * (1000L / obsHz)
            val oSnap = PlaybackSnapshot(track1, lineA, oPos, true, PlaybackStatus.READY, meta, listOf(lineA, lineB, lineC))
            val oInstant = !interObs.initialized || !standard.performance.animateLayout
            val oVis = interObs.select(oSnap, standard, obsDt, snapTransition = oInstant)
            interObs.smoothBands(floatArrayOf(0.2f, 0.5f, 0.7f, 0.3f, 0.9f), obsDt)
            interObs.updateProgress(oSnap, standard, eligible = true, dtSeconds = obsDt, instant = oInstant)
            outObs.add(StepState(oVis, interObs.transition, interObs.bands.toList(),
                interObs.progressMode, interObs.progressOpacity))
        }
        check(outDesk == soloDesk) { "Desktop presentation drifted under $deskHz/$obsHz interleaving" }
        check(outObs == soloObs) { "OBS presentation drifted under $deskHz/$obsHz interleaving" }
    }
    println("Shared PlaybackPresentation parity and dual-output isolation checks passed")
}
