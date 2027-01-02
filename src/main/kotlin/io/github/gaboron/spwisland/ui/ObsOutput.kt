// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.diagnostics.DiagnosticLatency
import io.github.gaboron.spwisland.platform.ObsChannel
import io.github.gaboron.spwisland.platform.SkikoRuntime
import io.github.gaboron.spwisland.platform.SpectrumSource
import io.github.gaboron.spwisland.ui.gpu.NativeDraw
import io.github.gaboron.spwisland.ui.gpu.SkikoBindingException
import java.util.concurrent.locks.LockSupport

internal class ObsOutput(
    private val snapshot: () -> PlaybackSnapshot,
    private val spectrum: SpectrumSource,
    private val requestAudio: (Boolean) -> Unit,
    private val report: (Throwable) -> Unit,
    private val prepareRuntime: () -> Unit = { SkikoRuntime.load(); NativeDraw.ensureBound() },
    private val openChannel: () -> ObsChannel = { ObsChannel() }
) : AutoCloseable {
    @Volatile private var options: IslandSettings? = null
    @Volatile private var bindingFailed = false
    private var worker: Thread? = null
    private var closed = false
    private var disconnects = 0L
    private var retries = 0L
    private var lastMaskRedraws = 0L
    private var lastPublishedBytes = 0L
    private var lastFullPublishes = 0L
    private var lastForegroundOnlyPublishes = 0L
    private val renderLatency = DiagnosticLatency("obs.render") {
        mapOf("maskRedraws" to lastMaskRedraws, "disconnects" to disconnects, "retries" to retries)
    }
    private val publishLatency = DiagnosticLatency("obs.publish") {
        mapOf("publishedBytes" to lastPublishedBytes, "fullPublishes" to lastFullPublishes,
            "foregroundOnlyPublishes" to lastForegroundOnlyPublishes)
    }

    @Synchronized fun configure(settings: IslandSettings) {
        if (closed || bindingFailed) return
        options = settings.takeIf { it.obsEnabled }
        if (options != null && worker == null) {
            worker = Thread(::run, "SPW Island OBS").apply { isDaemon = true }
            worker!!.start()
        }
        LockSupport.unpark(worker)
    }

    private fun run() {
        var failed = false
        while (true) {
            synchronized(this) {
                if (options == null) {
                    worker = null
                    return
                }
            }
            try {
                openChannel().use { channel ->
                    while (options != null) {
                        if (channel.connected()) {
                            prepareRuntime()
                            ObsCanvas().use { stream(channel, it) }
                            disconnects++
                            failed = false
                        } else LockSupport.parkNanos(250_000_000)
                    }
                }
            } catch (error: SkikoBindingException) {
                bindingFailed = true
                if (!failed) report(error)
                synchronized(this) {
                    options = null
                    worker = null
                }
                return
            } catch (error: Throwable) {
                retries++
                if (!failed) report(error)
                failed = true
                if (options != null) LockSupport.parkNanos(2_000_000_000)
            } finally { requestAudio(false) }
        }
    }

    private fun stream(channel: ObsChannel, canvas: ObsCanvas) {
        var last = System.nanoTime()
        var previous: PlaybackSnapshot? = null
        var previousSettings: IslandSettings? = null
        var settled = last
        var audio = false
        val silence = FloatArray(4)
        val synthetic = FloatArray(4)
        try {
            while (channel.connected()) {
                val settings = options ?: return
                val start = System.nanoTime()
                val snap = snapshot()
                val live = snap.playing && settings.sideContent.showsSpectrum &&
                    settings.performance.spectrumMode == SpectrumMode.LIVE
                if (live != audio) {
                    requestAudio(live)
                    audio = live
                }
                if (snap.playing || snap != previous || settings != previousSettings) settled = start
                val idle = start - settled > 1_000_000_000 && !settings.animateArtworkFlow
                val fps = minOf(settings.obsFps, settings.performance.maxObsFrameRate)
                val period = if (idle) 100_000_000L else 1_000_000_000L / fps
                if (idle) channel.pulse() else {
                    val levels = when {
                        !snap.playing || !settings.sideContent.showsSpectrum -> silence
                        live && !spectrum.usesSyntheticFallback() -> spectrum.levels()
                        else -> SyntheticSpectrum.levels(snap.positionMs, synthetic)
                    }
                    val renderStart = System.nanoTime()
                    val dt = ((start - last) / 1e9).coerceIn(0.0, .1)
                    val frame = canvas.render(snap, settings, levels, dt)
                    val renderEnd = System.nanoTime()
                    lastMaskRedraws = canvas.maskRedraws
                    renderLatency.record(renderEnd - renderStart, period, settings.performance)
                    if (options != null) {
                        channel.publish(frame.width, frame.height, frame.material, frame.pixels, settings, frame.maskToken)
                        lastPublishedBytes = channel.publishedBytes
                        lastFullPublishes = channel.fullPublishes
                        lastForegroundOnlyPublishes = channel.foregroundOnlyPublishes
                        publishLatency.record(System.nanoTime() - renderEnd, period, settings.performance)
                    }
                }
                previous = snap
                previousSettings = settings
                last = start
                LockSupport.parkNanos((period - (System.nanoTime() - start)).coerceAtLeast(1_000_000))
            }
        } finally { requestAudio(false) }
    }

    override fun close() {
        val thread = synchronized(this) {
            closed = true
            options = null
            worker
        }
        LockSupport.unpark(thread)
        thread?.join(1500)
        renderLatency.close()
        publishLatency.close()
    }
}
