// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.*
import java.awt.geom.AffineTransform
import java.awt.geom.Path2D
import javax.swing.JPanel
import io.github.gaboron.spwisland.core.desktopBackdrop
import io.github.gaboron.spwisland.core.performance
import io.github.gaboron.spwisland.diagnostics.DiagnosticLatency
import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.platform.WindowsFramePower
import io.github.gaboron.spwisland.telemetry.TelemetryService

/** Stable translucent backing surface; animation changes the child silhouette, not the native bitmap. */
class IslandSurface(val island: IslandPanel, private val constructedAtNs: Long = System.nanoTime()) : JPanel(null) {
    internal var hoverPose = IslandHoverMotion.Pose.SHOWN
    internal var gpuRedraw: (() -> Unit)? = null
    @Volatile internal var frameBudgetNs = 16_666_666L
    @Volatile internal var playbackActive = false
    private val framePower = WindowsFramePower()
    internal val preciseFrameTiming: Boolean
        get() = island.settings.performance.preciseFrameTiming && !hoverPose.fullyHidden &&
            frameBudgetNs < IslandFrameScheduler.PAUSED_INTERVAL_NS

    internal fun <T> duringFrame(work: () -> T): T =
        if (preciseFrameTiming) framePower.duringFrame(island.settings.performance, work) else work()

    private var firstFrame = true
    private var diagnosticsClosed = false
    private var previousFrameNs = 0L
    private var backend = "unknown"
    private fun performanceContext() = mapOf("backend" to backend,
        "background" to island.settings.backgroundStyle, "multiLine" to island.settings.experimentalMultiLine)
    private val renderWork = DiagnosticLatency("frame.render", ::performanceContext)
    private val renderInterval = DiagnosticLatency("frame.interval", ::performanceContext)

    @Synchronized internal fun frameProduced(startedNs: Long, renderer: String) {
        if (diagnosticsClosed) return
        backend = renderer
        val now = System.nanoTime()
        val profile = island.settings.performance
        val frameWorkNs = now - startedNs
        val intervalNs = if (previousFrameNs != 0L) startedNs - previousFrameNs else 0L
        renderWork.record(frameWorkNs, frameBudgetNs, profile)
        if (previousFrameNs != 0L) renderInterval.record(intervalNs, frameBudgetNs, profile)
        val eligible = !hoverPose.fullyHidden && playbackActive &&
            !island.settings.lowPerformance && frameBudgetNs < IslandFrameScheduler.PAUSED_INTERVAL_NS
        val glassActive = island.settings.desktopBackdrop == io.github.gaboron.spwisland.core.IslandBackgroundStyle.LIQUID_GLASS
        TelemetryService.shared.recordFrame(
            frameTimeNs = frameWorkNs,
            frameBudgetNs = frameBudgetNs,
            activeIntervalNs = if (intervalNs > 0L) intervalNs else frameBudgetNs,
            glassMode = glassActive,
            sampleEligible = eligible
        )
        previousFrameNs = startedNs
        if (firstFrame) {
            firstFrame = false
            val firstMs = (System.nanoTime() - constructedAtNs) / 1_000_000L
            TelemetryService.shared.recordFirstFrameMs(firstMs)
            IslandLog.duration("window.first_frame", constructedAtNs, performanceContext() +
                mapOf("evidence" to "paint_commands_only_compositor_unverified"))
        }
    }

    @Synchronized internal fun pauseFrameDiagnostics() {
        if (previousFrameNs != 0L) { renderWork.close(); renderInterval.close() }
        previousFrameNs = 0L
    }
    @Synchronized internal fun closeDiagnostics() {
        diagnosticsClosed = true
        renderWork.close(); renderInterval.close()
    }
    init { isOpaque = false; isDoubleBuffered = false; island.isDoubleBuffered = false; add(island) }

    internal fun hoverFrame(): IslandHoverGeometry.Frame = island.frame(hoverPose)

    override fun paintChildren(graphics: Graphics) {
        // Skia owns the pixels. Swing children only supply layout and hit targets.
        if (!hoverPose.fullyHidden) gpuRedraw?.invoke()
    }

    fun inputRegion(): Shape {
        val shape = hoverFrame().shape
        val edge = BasicStroke(2f).createStrokedShape(shape)
        val offset = AffineTransform.getTranslateInstance(island.x.toDouble(), island.y.toDouble())
        // Each disjoint island winds once, in either direction. An even edge winding cannot
        // cancel its interior. Let the native hit mask rasterize the union in one pass,
        // avoiding an Area intersection of hundreds of almost coincident curves per frame.
        return Path2D.Double(Path2D.WIND_NON_ZERO).apply {
            append(shape.getPathIterator(offset), false)
            repeat(2) { append(edge.getPathIterator(offset), false) }
        }
    }
}
