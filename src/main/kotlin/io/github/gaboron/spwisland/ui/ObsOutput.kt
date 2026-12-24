// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.platform.ObsChannel
import io.github.gaboron.spwisland.platform.SkikoRuntime
import io.github.gaboron.spwisland.platform.SpectrumSource
import java.util.concurrent.locks.LockSupport

internal class ObsOutput(
    private val snapshot: () -> PlaybackSnapshot,
    private val spectrum: SpectrumSource,
    private val requestAudio: (Boolean) -> Unit,
    private val report: (Throwable) -> Unit,
    private val openChannel: () -> ObsChannel = { ObsChannel() }
) : AutoCloseable {
    @Volatile private var options: IslandSettings? = null
    private var worker: Thread? = null
    private var closed = false

    @Synchronized fun configure(settings: IslandSettings) {
        if (closed) return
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
                            SkikoRuntime.load()
                            ObsCanvas().use { stream(channel, it) }
                            failed = false
                        } else LockSupport.parkNanos(250_000_000)
                    }
                }
            } catch (error: Throwable) {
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
                if (idle) channel.pulse() else {
                    val levels = when {
                        !snap.playing || !settings.sideContent.showsSpectrum -> silence
                        live && !spectrum.usesSyntheticFallback() -> spectrum.levels()
                        else -> SyntheticSpectrum.levels(snap.positionMs)
                    }
                    val frame = canvas.render(snap, settings, levels, (start - last) / 1e9)
                    if (options != null) channel.publish(frame.width, frame.height, frame.material, frame.pixels, settings)
                }
                previous = snap
                previousSettings = settings
                last = start
                val fps = minOf(settings.obsFps, settings.performance.maxObsFrameRate)
                val period = if (idle) 100_000_000L else 1_000_000_000L / fps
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
    }
}
