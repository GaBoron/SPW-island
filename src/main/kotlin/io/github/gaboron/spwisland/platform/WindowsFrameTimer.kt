// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT.HANDLE
import com.sun.jna.ptr.LongByReference
import com.sun.jna.win32.StdCallLibrary
import io.github.gaboron.spwisland.diagnostics.IslandLog
import java.util.concurrent.TimeUnit

/** Single owner: the frame scheduler thread. No process-wide timer resolution request. */
internal class WindowsFrameTimer : AutoCloseable {
    private interface Timers : StdCallLibrary {
        fun CreateWaitableTimerExW(attributes: Pointer?, name: Pointer?, flags: Int, access: Int): HANDLE?
        fun SetWaitableTimer(timer: HANDLE, due: LongByReference, period: Int,
                             callback: Pointer?, argument: Pointer?, resume: Boolean): Boolean
    }

    private val api by lazy { Native.load("kernel32", Timers::class.java) }
    private val due by lazy { LongByReference() }
    private var handle: HANDLE? = null
    private var unavailable = false

    fun await(deadlineNs: Long) {
        if (!unavailable) {
            val result = IslandLog.attempt("window", "frame_timer.unavailable") { waitNative(deadlineNs) }
            if (result.isSuccess) return
            unavailable = true
            close()
        }
        TimeUnit.NANOSECONDS.sleep(deadlineNs - System.nanoTime())
    }

    private fun waitNative(deadlineNs: Long) {
        val timer = handle ?: checkNotNull(api.CreateWaitableTimerExW(null, null,
            CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, SYNCHRONIZE or TIMER_MODIFY_STATE)) {
            "CreateWaitableTimerExW: ${Native.getLastError()}"
        }.also { handle = it }
        val remaining = deadlineNs - System.nanoTime()
        if (remaining <= 0) return
        // Negative due times are relative, in units of 100 ns. Arm once per frame.
        due.value = -((remaining + 99) / 100)
        check(api.SetWaitableTimer(timer, due, 0, null, null, false)) {
            "SetWaitableTimer: ${Native.getLastError()}"
        }
        // Bound shutdown even on a broken timer. Only display-rate waits come here.
        val status = Kernel32.INSTANCE.WaitForSingleObject(timer, 100)
        check(status == 0) { "WaitForSingleObject: $status" }
    }

    override fun close() {
        val timer = handle ?: return
        handle = null
        IslandLog.attempt("window", "frame_timer.close_failed") {
            check(Kernel32.INSTANCE.CloseHandle(timer)) { "CloseHandle: ${Native.getLastError()}" }
        }
    }

    private companion object {
        const val CREATE_WAITABLE_TIMER_HIGH_RESOLUTION = 2
        const val TIMER_MODIFY_STATE = 2
        const val SYNCHRONIZE = 0x00100000
    }
}
