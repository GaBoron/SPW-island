// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.diagnostics.DiagnosticExecutors
import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.platform.WindowsFrameTimer
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/** EDT-owned requests, one worker for waits. Replacing a wait also invalidates an already posted tick. */
internal class IslandFrameScheduler(private val dispatch: (Long) -> Unit) : AutoCloseable {
    private val timer = WindowsFrameTimer()
    private val worker = DiagnosticExecutors.scheduled { task ->
        IslandLog.thread("SPW Island frame scheduler") { timer.use { task.run() } }
    }.apply { removeOnCancelPolicy = true }
    private var pending: Future<*>? = null
    private var generation = 0L
    private var precise = false

    fun schedule(delayNs: Long, highResolution: Boolean) {
        if (worker.isShutdown) return
        pending?.cancel(false)
        val ticket = ++generation
        val deadline = System.nanoTime() + delayNs
        val submit = Runnable {
            if (highResolution) timer.await(deadline)
            if (worker.isShutdown) return@Runnable
            val submitted = System.nanoTime()
            SwingUtilities.invokeLater {
                if (ticket == generation) {
                    pending = null
                    dispatch(submitted)
                }
            }
        }
        if (precise && !highResolution) worker.execute(timer::close)
        precise = highResolution
        pending = if (highResolution) worker.submit(submit)
            else worker.schedule(submit, delayNs, TimeUnit.NANOSECONDS)
    }

    override fun close() {
        generation++
        pending = null
        worker.shutdownNow()
    }
}
