// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.telemetry.TelemetryError
import io.github.gaboron.spwisland.telemetry.TelemetryFallback
import io.github.gaboron.spwisland.telemetry.TelemetryService
import io.github.gaboron.spwisland.diagnostics.DiagnosticExecutors

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The audio worker owns WASAPI. Only complete four-band frames cross into the JVM. */
internal class ProcessSpectrum(private val notifyFallback: (String) -> Unit = {}) : SpectrumSource {
    @Volatile private var closed = false
    @Volatile private var enabled = false
    private var session = 0L
    private val silence = FloatArray(4)
    @Volatile private var sample = silence
    @Volatile private var receivedAt = 0L
    @Volatile private var syntheticFallback = false
    @Volatile private var fallbackNotified = false
    @Volatile override var status = "实时频谱未启用"
        private set
    private var generation = 0L
    private val worker = DiagnosticExecutors.pool(1, 1, 0, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(1), IslandLog.threads("SPW Island audio"), ThreadPoolExecutor.AbortPolicy())

    @Synchronized override fun setEnabled(value: Boolean) {
        if (closed || enabled == value) return
        enabled = value
        val token = ++generation
        worker.queue.clear()
        if (session != 0L) signal(session)
        sample = silence
        receivedAt = 0
        if (value) {
            status = "正在连接 SPW 音频"
            syntheticFallback = false
            worker.execute { capture(token) }
        } else {
            status = "实时频谱未启用"
        }
    }

    @Synchronized private fun active(token: Long) = enabled && !closed && generation == token

    private external fun create(): Long
    private external fun start(handle: Long): Boolean
    private external fun read(handle: Long, levels: FloatArray): Boolean
    private external fun signal(handle: Long)
    private external fun destroy(handle: Long)

    private fun capture(token: Long) {
        if (!active(token)) return
        var handle = 0L
        try {
            WindowsEngine.ensureLoaded()
            handle = create()
            synchronized(this) {
                if (!active(token)) return
                session = handle
            }
            if (!start(handle)) return
            synchronized(this) {
                if (!active(token)) return
                status = "SPW 进程音频频谱"
                IslandLog.state("spectrum", "capture", "ready")
            }
            while (active(token)) {
                val next = FloatArray(4)
                if (!read(handle, next)) return
                synchronized(this) {
                    if (!active(token)) return
                    sample = next
                    receivedAt = System.nanoTime()
                }
            }
        } catch (error: IllegalStateException) {
            if (active(token)) {
                IslandLog.failure("spectrum", "capture.failed", error)
                TelemetryService.shared.recordError(TelemetryError.SPECTRUM_FAILED)
                TelemetryService.shared.recordFallback(TelemetryFallback.SPECTRUM_SYNTHETIC)
                fallback(token, "实时频谱不可用：${error.message}",
                    "当前使用模拟频谱。请检查 Windows 版本和共享音频输出。")
            }
        } finally {
            synchronized(this) {
                session = 0L
                if (generation == token) sample = silence
            }
            if (handle != 0L) destroy(handle)
        }
    }

    private fun fallback(token: Long, detail: String, notice: String) {
        val notify = synchronized(this) {
            if (!active(token)) return
            syntheticFallback = true
            status = detail
            IslandLog.state("spectrum", "capture", "fallback", mapOf("reason" to detail))
            (!fallbackNotified).also { fallbackNotified = true }
        }
        // A host UI call may acquire its plugin monitor; never hold the capture lock here.
        if (notify && active(token)) notifyFallback(notice)
    }

    override fun usesSyntheticFallback(): Boolean = enabled && syntheticFallback
    override fun levels(): FloatArray = if (enabled && System.nanoTime() - receivedAt < 350_000_000) sample else silence
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        enabled = false
        generation++
        sample = silence
        if (session != 0L) signal(session)
        worker.shutdownNow()
    }
}
