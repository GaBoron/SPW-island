// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import com.sun.jna.Native
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT.HANDLE
import com.sun.jna.win32.StdCallLibrary
import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.diagnostics.IslandLog

/** The EDT is shared with SPW. Only opt out of EcoQoS for the duration of island work. */
internal class WindowsFramePower {
    private interface Power : StdCallLibrary {
        fun GetProcessInformation(process: HANDLE, type: Int, data: IntArray, size: Int): Boolean
        fun GetThreadInformation(thread: HANDLE, type: Int, data: IntArray, size: Int): Boolean
        fun SetThreadInformation(thread: HANDLE, type: Int, data: IntArray, size: Int): Boolean
    }

    private val api by lazy { Native.load("kernel32", Power::class.java) }
    private var unavailable = false
    private var nextCheck = 0L
    private var throttled = false

    fun <T> duringFrame(profile: PerformanceProfile, work: () -> T): T {
        if (!profile.preciseFrameTiming || unavailable) return work()
        val previous = IslandLog.attempt("window", "frame_power.unavailable") {
            enter(profile)
        }.onFailure { unavailable = true }.getOrNull() ?: return work()
        try {
            return work()
        } finally {
            IslandLog.attempt("window", "frame_power.restore_failed") {
                setThreadPower(previous)
            }.onFailure { unavailable = true }
        }
    }

    private fun enter(profile: PerformanceProfile): IntArray? {
        val now = System.nanoTime()
        if (now >= nextCheck) {
            val process = intArrayOf(VERSION, 0, 0)
            check(api.GetProcessInformation(Kernel32.INSTANCE.GetCurrentProcess(),
                PROCESS_POWER_THROTTLING, process, STATE_SIZE)) { "GetProcessInformation: ${Native.getLastError()}" }
            throttled = process[2] and EXECUTION_SPEED != 0
            nextCheck = now + profile.screenCheckIntervalNs
            IslandLog.state("window", "process_execution_throttled", throttled.toString())
        }
        if (!throttled) return null
        // Snapshot the thread's own control and state masks. Inheriting the host policy
        // and explicitly requesting EcoQoS are distinct states on return.
        val previous = intArrayOf(VERSION, 0, 0)
        check(api.GetThreadInformation(Kernel32.INSTANCE.GetCurrentThread(),
            THREAD_POWER_THROTTLING, previous, STATE_SIZE)) { "GetThreadInformation: ${Native.getLastError()}" }
        if (previous[1] and EXECUTION_SPEED != 0 && previous[2] and EXECUTION_SPEED == 0) return null
        setThreadPower(intArrayOf(VERSION, previous[1] or EXECUTION_SPEED, previous[2] and EXECUTION_SPEED.inv()))
        return previous
    }

    private fun setThreadPower(state: IntArray) {
        check(api.SetThreadInformation(Kernel32.INSTANCE.GetCurrentThread(),
            THREAD_POWER_THROTTLING, state, STATE_SIZE)) { "SetThreadInformation: ${Native.getLastError()}" }
    }

    private companion object {
        const val PROCESS_POWER_THROTTLING = 4
        const val THREAD_POWER_THROTTLING = 3
        const val EXECUTION_SPEED = 1
        const val VERSION = 1
        const val STATE_SIZE = 3 * Int.SIZE_BYTES
    }
}
