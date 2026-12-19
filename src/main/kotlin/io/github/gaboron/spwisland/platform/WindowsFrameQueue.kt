// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import io.github.gaboron.spwisland.diagnostics.IslandLog

/** The JVM owns the worker thread. Only that thread frees the queue after the last native wait. */
internal class WindowsFrameQueue(
    private val post: (Long) -> Unit,
    private val failed: (Throwable) -> Unit
) : AutoCloseable {
    private external fun create(): Long
    private external fun replace(handle: Long, ticket: Long, started: Long, now: Long, interval: Long, precise: Boolean): Long
    private external fun await(handle: Long): Long
    private external fun destroy(handle: Long)

    private var handle = 0L
    private var closed = false
    private val worker = IslandLog.thread("SPW Island native frame queue") { consume() }

    init {
        WindowsEngine.ensureLoaded()
        handle = create()
        check(handle != 0L) { "Cannot create the frame queue" }
        try {
            worker.start()
        } catch (error: Throwable) {
            destroy(handle)
            throw error
        }
    }

    @Synchronized fun schedule(ticket: Long, started: Long, interval: Long, precise: Boolean,
                               now: Long = System.nanoTime()): Long {
        if (closed) return -1
        require(ticket > 0 && interval in 0..MAX_DELAY_NS)
        return replace(handle, ticket, started, now, interval, precise)
    }

    private fun consume() {
        try {
            while (true) {
                val ticket = await(handle)
                if (ticket == 0L) return
                check(ticket > 0) { "Windows frame wait failed" }
                post(ticket)
            }
        } catch (error: Throwable) {
            IslandLog.failure("engine", "frame_queue.failed", error)
            failed(error)
        } finally {
            synchronized(this) {
                closed = true
                destroy(handle)
                handle = 0L
            }
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        replace(handle, 0L, 0L, 0L, 0L, false)
    }

    private companion object {
        // The coarse Win32 wait takes an unsigned millisecond timeout.
        const val MAX_DELAY_NS = 86_400_000_000_000L
    }
}
