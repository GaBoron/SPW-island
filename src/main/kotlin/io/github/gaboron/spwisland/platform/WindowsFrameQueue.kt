// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import io.github.gaboron.spwisland.diagnostics.IslandLog

/** The JVM owns the worker thread. Only that thread frees the queue after the last native wait. */
internal class WindowsFrameQueue(
    private val post: (Long) -> Unit,
    private val failed: () -> Unit
) : AutoCloseable {
    private external fun create(): Long
    private external fun replace(handle: Long, ticket: Long, delayNs: Long, precise: Boolean)
    private external fun await(handle: Long): Long
    private external fun destroy(handle: Long)

    private var handle = 0L
    private var closed = false
    private val worker = IslandLog.thread("SPW Island native frame queue") { consume() }

    init {
        check(WindowsEngine.available)
        handle = create()
        check(handle != 0L) { "Cannot create the frame queue" }
        try {
            worker.start()
        } catch (error: Throwable) {
            destroy(handle)
            throw error
        }
    }

    @Synchronized fun schedule(ticket: Long, delayNs: Long, precise: Boolean): Boolean {
        if (closed) return false
        require(ticket > 0 && delayNs in 0..MAX_DELAY_NS)
        replace(handle, ticket, delayNs, precise)
        return true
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
            failed()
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
        replace(handle, 0L, 0L, false)
    }

    private companion object {
        // The coarse Win32 wait takes an unsigned millisecond timeout.
        const val MAX_DELAY_NS = 86_400_000_000_000L
    }
}
