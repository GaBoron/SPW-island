// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.diagnostics.DiagnosticExecutors
import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.platform.WindowsEngine
import io.github.gaboron.spwisland.platform.WindowsFrameQueue
import io.github.gaboron.spwisland.platform.WindowsFrameTimer
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/** EDT-owned requests, one worker for waits. Replacing a wait also invalidates an already posted tick. */
internal class IslandFrameScheduler(
    useNative: Boolean = WindowsEngine.available,
    private val dispatch: (Long) -> Unit
) : AutoCloseable {
    private var generation = 0L
    private var closed = false
    private var fallback: JvmFrameQueue? = null
    private var native = if (useNative) IslandLog.attempt("engine", "frame_queue.unavailable") {
        WindowsFrameQueue(::post) { SwingUtilities.invokeLater(::recover) }
    }.getOrNull() else null
    val nativeActive get() = native != null

    fun schedule(delayNs: Long, highResolution: Boolean) {
        if (closed) return
        val ticket = ++generation
        if (native?.schedule(ticket, delayNs, highResolution) == true) return
        native = null
        val queue = fallback ?: JvmFrameQueue(::post).also { fallback = it }
        queue.schedule(ticket, delayNs, highResolution)
    }

    private fun post(ticket: Long) {
        val submitted = System.nanoTime()
        SwingUtilities.invokeLater {
            if (!closed && ticket == generation) dispatch(submitted)
        }
    }

    private fun recover() {
        if (closed || native == null) return
        native = null
        schedule(0L, highResolution = false)
    }

    override fun close() {
        closed = true
        native?.close()
        native = null
        fallback?.close()
    }
}

private class JvmFrameQueue(private val post: (Long) -> Unit) : AutoCloseable {
    private val timer = WindowsFrameTimer()
    private val worker = DiagnosticExecutors.scheduled { task ->
        IslandLog.thread("SPW Island frame scheduler") { timer.use { task.run() } }
    }.apply { removeOnCancelPolicy = true }
    private var pending: Future<*>? = null
    private var precise = false

    fun schedule(ticket: Long, delayNs: Long, highResolution: Boolean) {
        if (worker.isShutdown) return
        pending?.cancel(false)
        val deadline = System.nanoTime() + delayNs
        val submit = Runnable {
            if (highResolution) timer.await(deadline)
            if (!worker.isShutdown) post(ticket)
        }
        if (precise && !highResolution) worker.execute(timer::close)
        precise = highResolution
        pending = if (highResolution) worker.submit(submit)
            else worker.schedule(submit, delayNs, TimeUnit.NANOSECONDS)
    }

    override fun close() {
        pending = null
        worker.shutdownNow()
    }
}
