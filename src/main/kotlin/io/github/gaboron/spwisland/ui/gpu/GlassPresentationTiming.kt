// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.diagnostics.DiagnosticLatency
import io.github.gaboron.spwisland.telemetry.TelemetryGpuSource
import io.github.gaboron.spwisland.telemetry.TelemetryService
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.SkiaLayerAnalytics

/** Skiko resumes on the EDT after Direct3D drawAndSwap. This includes queue stalls,
 * but cannot measure when the compositor actually displays the frame. */
@OptIn(ExperimentalSkikoApi::class)
internal class GlassPresentationTiming : SkiaLayerAnalytics, SkiaLayerAnalytics.DeviceAnalytics, AutoCloseable {
    private val latency = DiagnosticLatency("capture.source_to_present_return")
    private val interval = DiagnosticLatency("capture.fresh_present_interval")
    private var previousNs: Long? = null
    var sourceNs: Long? = null
    @Volatile var deviceName: String? = null
        private set

    override fun device(skikoVersion: String, os: OS, api: GraphicsApi, deviceName: String?) = also {
        this.deviceName = deviceName?.takeIf { it.isNotBlank() }
        TelemetryService.shared.recordEnvironment(
            gpuRaw = this.deviceName,
            renderBackendRaw = api.name,
            gpuSource = TelemetryGpuSource.RENDERER
        )
    }

    override fun afterFrameRender() {
        val source = sourceNs ?: return
        sourceNs = null
        val now = System.nanoTime()
        latency.record(now - source, 0, PerformanceProfile.STANDARD)
        previousNs?.let { interval.record(now - it, 0, PerformanceProfile.STANDARD) }
        previousNs = now
    }

    fun resetInterval() {
        previousNs = null
        sourceNs = null
    }

    override fun close() {
        resetInterval()
        latency.close()
        interval.close()
    }
}
