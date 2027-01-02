// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.diagnostics.IslandLog

/** The worker owns the native observer. Synchronization keeps signals inside its lifetime. */
internal class WindowsSystemUi(private val changed: () -> Unit) : AutoCloseable {
    private external fun open(): Long
    private external fun signal(handle: Long, command: Int): Boolean
    private external fun next(handle: Long): Int
    private external fun release(handle: Long)

    @Volatile private var enabled = false
    @Volatile private var closed = false
    private var worker: Thread? = null
    private var handle = 0L
    private var generation = 0L
    @Volatile private var nextCheck = 0L
    @Volatile var hiddenReason: String? = null
        private set

    init { WindowsEngine.ensureLoaded() }

    fun update(active: Boolean, profile: PerformanceProfile, now: Long = System.nanoTime()) {
        if (closed) return
        if (enabled == active && (!active || now < nextCheck)) return
        synchronized(this) {
            if (closed) return
            val toggled = enabled != active
            if (toggled) {
                enabled = active
                generation++
                hiddenReason = if (active) "system_ui_pending" else null
            }
            if (toggled || active && now >= nextCheck) {
                if (active && worker == null) {
                    worker = IslandLog.thread("SPW Island system UI") { observe() }.apply { isDaemon = true; start() }
                }
                nextCheck = now + profile.visibilityCheckIntervalMs * 1_000_000
                request()
            }
        }
    }

    private fun request() {
        if (handle == 0L) return
        val command = if (closed) -1 else if (enabled) 1 else 0
        check(signal(handle, command)) { "无法唤醒系统界面监听线程" }
    }

    private fun observe() {
        var current = 0L
        try {
            current = open()
            check(current != 0L) { "无法创建系统界面监听器" }
            synchronized(this) {
                handle = current
                request()
            }
            while (true) {
                val token = synchronized(this) { generation }
                val result = next(current)
                if (result == -1) break
                check(result >= 0) { "系统界面监听等待失败" }
                if (result ushr 8 != 0) IslandLog.warn("window", "system_ui.hook_unavailable",
                    mapOf("missingHooks" to (result ushr 8)))
                val reason = when (result and 255) {
                    1 -> "system_switcher"
                    2 -> "system_shell"
                    3 -> "system_capture"
                    else -> null
                }
                if (publish(token, reason)) {
                    IslandLog.state("window", "system_ui", reason ?: "inactive")
                    changed()
                }
            }
        } catch (error: Throwable) {
            IslandLog.failure("window", "system_ui.observer_failed", error)
        } finally {
            val notify = synchronized(this) {
                handle = 0L
                worker = null
                val wasHidden = hiddenReason != null
                hiddenReason = null
                wasHidden && !closed
            }
            if (current != 0L) release(current)
            if (notify) changed()
        }
    }

    @Synchronized private fun publish(token: Long, reason: String?): Boolean {
        if (closed || !enabled) return false
        if (generation != token) {
            request()
            return false
        }
        if (reason == hiddenReason) return false
        hiddenReason = reason
        return true
    }

    @Synchronized override fun close() {
        closed = true
        enabled = false
        hiddenReason = null
        request()
    }
}
