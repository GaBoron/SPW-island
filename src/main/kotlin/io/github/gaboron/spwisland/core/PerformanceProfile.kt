// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

enum class SpectrumMode { LIVE, SYNTHETIC }

/** Central performance budget for rendering, background work and optional host integration. */
enum class PerformanceProfile(
    val maxFrameRate: Int,
    val animateLayout: Boolean,
    val detailedKaraoke: Boolean,
    val renderBackgroundProgress: Boolean,
    val renderDesktopBackdrop: Boolean,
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
    val externalPlaybackIntervalMs: Long,
    val playbackQueueIntervalMs: Long,
    val diagnosticSampleIntervalNs: Long,
    val diagnosticStallTimeoutNs: Long,
    val performanceReportIntervalNs: Long
) {
    STANDARD(120, true, true, true, true, SpectrumMode.LIVE,
        lyricLookAhead = 3,
        maxBackdropFrameRate = 240,
        preciseFrameTiming = true,
        hiddenPointerIntervalNs = 1_000_000_000L / 30,
        screenCheckIntervalNs = 400_000_000L,
        topmostCheckIntervalNs = 1_000_000_000L,
        topmostRetryIntervalNs = 1_000_000_000L,
        visibilityCheckIntervalMs = 1_000L,
        metadataRecoveryIntervalMs = 2_000L,
        externalPlaybackIntervalMs = 500L,
        playbackQueueIntervalMs = 1_000L,
        diagnosticSampleIntervalNs = 1_000_000_000L,
        diagnosticStallTimeoutNs = 5_000_000_000L,
        performanceReportIntervalNs = 10_000_000_000L),
    LOW(15, false, false, false, false, SpectrumMode.SYNTHETIC,
        lyricLookAhead = 1,
        maxBackdropFrameRate = 15,
        preciseFrameTiming = false,
        hiddenPointerIntervalNs = 1_000_000_000L / 15,
        screenCheckIntervalNs = 1_500_000_000L,
        topmostCheckIntervalNs = 5_000_000_000L,
        topmostRetryIntervalNs = 5_000_000_000L,
        visibilityCheckIntervalMs = 5_000L,
        metadataRecoveryIntervalMs = 10_000L,
        externalPlaybackIntervalMs = 1_000L,
        playbackQueueIntervalMs = 5_000L,
        diagnosticSampleIntervalNs = 5_000_000_000L,
        diagnosticStallTimeoutNs = 15_000_000_000L,
        performanceReportIntervalNs = 30_000_000_000L)
}

val IslandSettings.performance: PerformanceProfile
    get() = if (lowPerformance) PerformanceProfile.LOW else PerformanceProfile.STANDARD

/** A null style disables desktop capture without changing the saved preference. */
internal val IslandSettings.desktopBackdrop: IslandBackgroundStyle?
    get() = backgroundStyle.takeIf { performance.renderDesktopBackdrop && it != IslandBackgroundStyle.CLASSIC }
