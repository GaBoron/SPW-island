// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import io.github.gaboron.spwisland.core.PerformanceProfile
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import javax.swing.JWindow
import javax.swing.SwingUtilities

/** A transparent private peer exercises real Win32 state without focusing an application. */
internal fun checkWindowsOverlay() {
    lateinit var handle: HWND
    var peer = 0L
    SwingUtilities.invokeAndWait {
        val overlay = WindowsOverlay()
        val window = JWindow()
        try {
            check(!overlay.reinforceTopmost(window))
            window.focusableWindowState = false
            window.isAutoRequestFocus = false
            window.opacity = 0f
            window.setBounds(-30000, -30000, 16, 16)
            window.isVisible = true
            peer = Native.getWindowID(window)
            handle = HWND(Native.getWindowPointer(window))
            check(overlay.reinforceTopmost(window))
            val state = IntArray(4)
            NativeOverlay.topmostState(peer, false, state)
            check(state[0] == state[1] && state[2] == 0 && state[3] == 0)
            for (enabled in listOf(true, false)) {
                overlay.clickThrough(window, enabled)
                val snapshot = NativeWindowDiagnostics.read(window)
                check(snapshot["nativeExists"] == true && snapshot["nativeTopmost"] == true)
                check(snapshot["nativeVisible"] == true && snapshot["minimized"] == false)
                check(snapshot["nativeBounds"] != null && snapshot["showCommand"] != null)
                val style = snapshot["nativeStyle"] as Map<*, *>
                check(style["layered"] == true && style["clickThrough"] == enabled)
            }
            overlay.foregroundIsFullscreen(window)
        } finally {
            window.dispose()
        }
    }
    // AWT tears down the HWND asynchronously on the toolkit thread.
    val deadline = System.nanoTime() + 2_000_000_000L
    while (User32.INSTANCE.IsWindow(handle) && System.nanoTime() < deadline) Thread.sleep(5)
    check(!User32.INSTANCE.IsWindow(handle))
    val state = IntArray(4)
    NativeOverlay.topmostState(peer, false, state)
    check(state[0] == 0 && state[1] == 0)
    check(NativeOverlay.clickThrough(peer, true) == 1400)
    check(!NativeOverlay.fullscreen(peer))
    println("Windows overlay state, transparency, healthy peer and disposed peer checks passed")
    checkForcedTopmostReorder()
    checkObserverLifecycle()
}

private fun isWindowAbove(upper: HWND, lower: HWND): Boolean {
    var cursor = User32.INSTANCE.GetWindow(lower, com.sun.jna.platform.win32.WinDef.DWORD(User32.GW_HWNDPREV.toLong()))
    var steps = 0
    while (cursor != null && steps < 128) {
        if (cursor.pointer == upper.pointer) return true
        cursor = User32.INSTANCE.GetWindow(cursor, com.sun.jna.platform.win32.WinDef.DWORD(User32.GW_HWNDPREV.toLong()))
        steps++
    }
    return false
}

private fun checkForcedTopmostReorder() {
    SwingUtilities.invokeAndWait {
        val overlay = WindowsOverlay()
        val lower = JWindow().apply {
            focusableWindowState = false
            isAutoRequestFocus = false
            isAlwaysOnTop = true
            opacity = 0f
            setBounds(-30000, -30000, 32, 32)
        }
        val upper = JWindow().apply {
            focusableWindowState = false
            isAutoRequestFocus = false
            isAlwaysOnTop = true
            opacity = 0f
            setBounds(-30000, -30000, 32, 32)
        }
        try {
            lower.isVisible = true
            val lowerHandle = HWND(Native.getWindowPointer(lower))
            check(overlay.reinforceTopmost(lower))
            upper.isVisible = true
            val upperHandle = HWND(Native.getWindowPointer(upper))
            check(isWindowAbove(upperHandle, lowerHandle)) { "Expected second topmost peer to start above first" }
            // Normal periodic reinforcement keeps a healthy topmost peer untouched.
            check(overlay.reinforceTopmost(lower, force = false))
            check(isWindowAbove(upperHandle, lowerHandle)) { "Periodic check should not reorder healthy topmost peer" }
            // Explicit forced raise promotes the island above the competing topmost peer.
            check(overlay.reinforceTopmost(lower, force = true))
            check(isWindowAbove(lowerHandle, upperHandle)) { "Forced raise must promote peer above competing topmost peer" }
        } finally {
            upper.dispose()
            lower.dispose()
        }
    }
    println("Forced topmost Z-order promotion above competing topmost window passed")
}

private fun checkObserverLifecycle() {
    val changed = Semaphore(0)
    WindowsSystemUi { changed.release() }.use { observer ->
        for (mode in listOf(PerformanceProfile.STANDARD, PerformanceProfile.LOW)) {
            changed.drainPermits()
            observer.update(true, mode)
            check(changed.tryAcquire(3, TimeUnit.SECONDS))
            check(observer.hiddenReason != "system_ui_pending")
            observer.update(false, mode)
            check(observer.hiddenReason == null)
        }
    }
    repeat(10) {
        WindowsSystemUi {}.use { it.update(true, PerformanceProfile.STANDARD) }
    }
    val deadline = System.nanoTime() + 3_000_000_000L
    fun running() = Thread.getAllStackTraces().keys.any { it.isAlive && it.name == "SPW Island system UI" }
    while (running() && System.nanoTime() < deadline) Thread.sleep(10)
    check(!running())
    println("System UI activation, profile switching and immediate shutdown passed")
}
