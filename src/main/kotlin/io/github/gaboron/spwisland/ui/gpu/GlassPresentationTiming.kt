// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.diagnostics.DiagnosticLatency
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
    private var hasPrevious = false
    private var previousNs = 0L
    private var hasSource = false
    private var sourceNs = 0L

    fun setSource(value: Long?) {
        if (value == null) {
            hasSource = false
        } else {
            sourceNs = value
            hasSource = true
        }
    }

    override fun device(skikoVersion: String, os: OS, api: GraphicsApi, deviceName: String?) = this

    override fun afterFrameRender() {
        if (!hasSource) return
        val source = sourceNs
        hasSource = false
        val now = System.nanoTime()
        latency.record(now - source, 0, PerformanceProfile.STANDARD)
        if (hasPrevious) interval.record(now - previousNs, 0, PerformanceProfile.STANDARD)
        previousNs = now
        hasPrevious = true
    }

    fun resetInterval() {
        hasPrevious = false
        hasSource = false
    }

    override fun close() {
        resetInterval()
        latency.close()
        interval.close()
    }
}
