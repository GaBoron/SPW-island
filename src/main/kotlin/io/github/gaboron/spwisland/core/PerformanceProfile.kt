// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

enum class SpectrumMode { LIVE, SYNTHETIC }

/** Central performance budget for rendering, background work and optional host integration. */
enum class PerformanceProfile(
    val maxFrameRate: Int,
    val maxObsFrameRate: Int,
    val animateLayout: Boolean,
    val detailedKaraoke: Boolean,
    val renderBackgroundProgress: Boolean,
    val renderDesktopBackdrop: Boolean,
    val animateArtworkFlow: Boolean,
    val spectrumMode: SpectrumMode,
    val lyricLookAhead: Int,
    val maxBackdropFrameRate: Int,
    val preciseFrameTiming: Boolean,
    val hiddenPointerIntervalNs: Long,
    val screenCheckIntervalNs: Long,
    val topmostCheckIntervalNs: Long,
    val topmostRetryIntervalNs: Long,
    val visibilityCheckIntervalMs: Long,
    val metadataRecoveryIntervalMs: Long,
    val lyricsApiMaxRetries: Int,
    val lyricsApiRetryDelayMs: Long,
    val externalPlaybackIntervalMs: Long,
    val playbackQueueIntervalMs: Long,
    val diagnosticSampleIntervalNs: Long,
    val diagnosticStallTimeoutNs: Long,
    val performanceReportIntervalNs: Long,
    val collectTelemetryFrameHistograms: Boolean,
    val telemetryFlushIntervalMs: Long
) {
    STANDARD(120, 60, true, true, true, true, animateArtworkFlow = true, spectrumMode = SpectrumMode.LIVE,
        lyricLookAhead = 3,
        maxBackdropFrameRate = 240,
        preciseFrameTiming = true,
        hiddenPointerIntervalNs = 1_000_000_000L / 30,
        screenCheckIntervalNs = 400_000_000L,
        topmostCheckIntervalNs = 1_000_000_000L,
        topmostRetryIntervalNs = 1_000_000_000L,
        visibilityCheckIntervalMs = 1_000L,
        metadataRecoveryIntervalMs = 2_000L,
        lyricsApiMaxRetries = 3,
        lyricsApiRetryDelayMs = 350L,
        externalPlaybackIntervalMs = 500L,
        playbackQueueIntervalMs = 1_000L,
        diagnosticSampleIntervalNs = 1_000_000_000L,
        diagnosticStallTimeoutNs = 5_000_000_000L,
        performanceReportIntervalNs = 10_000_000_000L,
        collectTelemetryFrameHistograms = true,
        telemetryFlushIntervalMs = 15L * 60L * 1_000L),
    LOW(15, 15, false, false, false, false, animateArtworkFlow = false, spectrumMode = SpectrumMode.SYNTHETIC,
        lyricLookAhead = 1,
        maxBackdropFrameRate = 15,
        preciseFrameTiming = false,
        hiddenPointerIntervalNs = 1_000_000_000L / 15,
        screenCheckIntervalNs = 1_500_000_000L,
        topmostCheckIntervalNs = 5_000_000_000L,
        topmostRetryIntervalNs = 5_000_000_000L,
        visibilityCheckIntervalMs = 5_000L,
        metadataRecoveryIntervalMs = 10_000L,
        lyricsApiMaxRetries = 1,
        lyricsApiRetryDelayMs = 800L,
        externalPlaybackIntervalMs = 1_000L,
        playbackQueueIntervalMs = 5_000L,
        diagnosticSampleIntervalNs = 5_000_000_000L,
        diagnosticStallTimeoutNs = 15_000_000_000L,
        performanceReportIntervalNs = 30_000_000_000L,
        collectTelemetryFrameHistograms = false,
        telemetryFlushIntervalMs = 60L * 60L * 1_000L)
}

val IslandSettings.performance: PerformanceProfile
    get() = if (lowPerformance) PerformanceProfile.LOW else PerformanceProfile.STANDARD

/** Only materials that actually sample the desktop should request a native surface. */
internal val IslandSettings.desktopBackdrop: IslandBackgroundStyle?
    get() = when (backgroundStyle) {
        IslandBackgroundStyle.GAUSSIAN_BLUR, IslandBackgroundStyle.LIQUID_GLASS ->
            backgroundStyle.takeIf { performance.renderDesktopBackdrop }
        else -> null
    }

internal val IslandSettings.animateArtworkFlow: Boolean
    get() = backgroundStyle == IslandBackgroundStyle.ARTWORK_FLOW && performance.animateArtworkFlow
