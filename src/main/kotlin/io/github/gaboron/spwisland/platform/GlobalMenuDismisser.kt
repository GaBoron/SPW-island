// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import io.github.gaboron.spwisland.diagnostics.IslandLog

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser.HHOOK
import com.sun.jna.platform.win32.WinUser.LowLevelMouseProc
import com.sun.jna.platform.win32.WinUser.MSG
import com.sun.jna.platform.win32.WinUser.MSLLHOOKSTRUCT
import java.awt.Window
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities

/** Watches presses while a popup is preparing or visible, without consuming the original click. */
internal class GlobalMenuDismisser(private val onOutsidePress: () -> Unit) : AutoCloseable {
    private class HookSession {
        lateinit var callback: LowLevelMouseProc
        val hook = AtomicReference<HHOOK?>()
        @Volatile var threadId = 0
    }

    private val user32 = User32.INSTANCE
    private val kernel32 = Kernel32.INSTANCE
    @Volatile private var activeSession: HookSession? = null

    fun arm(window: Window): Boolean {
        disarm()
        if (!window.isDisplayable) return false
        val pointer = Native.getWindowPointer(window) ?: return false
        if (Pointer.nativeValue(pointer) == 0L) return false
        val rect = com.sun.jna.platform.win32.WinDef.RECT()
        if (!user32.GetWindowRect(HWND(pointer), rect)) return false

        val session = HookSession()
        session.callback = object : LowLevelMouseProc {
            override fun callback(nCode: Int, wParam: WPARAM, info: MSLLHOOKSTRUCT): LRESULT {
                IslandLog.attempt("GlobalMenuDismisser", "callback.callback_failed") {
                    if (nCode >= 0 && activeSession === session) {
                        val message = wParam.toInt()
                        if ((message == WM_LBUTTONDOWN || message == WM_RBUTTONDOWN || message == WM_MBUTTONDOWN) &&
                            (!window.isVisible || info.pt.x < rect.left || info.pt.x >= rect.right ||
                                info.pt.y < rect.top || info.pt.y >= rect.bottom)
                        ) {
                            SwingUtilities.invokeLater {
                                IslandLog.guard("GlobalMenuDismisser", "invokeLater.callback_failed") { if (activeSession === session) onOutsidePress() }
                            }
                        }
                    }
                }
                return user32.CallNextHookEx(null, nCode, wParam, LPARAM(Pointer.nativeValue(info.pointer)))
            }
        }
        activeSession = session

        val ready = CountDownLatch(1)
        val installed = AtomicInteger(-1)
        Thread({
            val message = MSG()
            user32.PeekMessage(message, null, 0, 0, PM_NOREMOVE)
            session.threadId = kernel32.GetCurrentThreadId()
            val hook = user32.SetWindowsHookEx(WH_MOUSE_LL, session.callback, kernel32.GetModuleHandle(null), 0)
            if (hook == null) {
                IslandLog.warn("menu", "outside_click_hook.unavailable", mapOf("win32Error" to Native.getLastError()))
                installed.set(0)
                ready.countDown()
                return@Thread
            }
            session.hook.set(hook)
            if (activeSession !== session) {
                session.hook.getAndSet(null)?.let(user32::UnhookWindowsHookEx)
                installed.set(0)
                ready.countDown()
                return@Thread
            }
            installed.set(1)
            ready.countDown()
            try {
                while (true) {
                    val result = user32.GetMessage(message, null, 0, 0)
                    if (result <= 0) break
                    user32.TranslateMessage(message)
                    user32.DispatchMessage(message)
                }
            } finally {
                session.hook.getAndSet(null)?.let(user32::UnhookWindowsHookEx)
            }
        }, "spw-menu-hook-pump").apply { isDaemon = true; uncaughtExceptionHandler = IslandLog.uncaught("GlobalMenuDismisser") }.start()

        val installedSuccessfully = try {
            ready.await(2, TimeUnit.SECONDS) && installed.get() == 1
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!installedSuccessfully) {
            IslandLog.warn("menu", "outside_click_hook.not_ready")
            disarm()
        }
        return installedSuccessfully
    }

    fun disarm() {
        val session = activeSession ?: return
        activeSession = null
        session.hook.getAndSet(null)?.let(user32::UnhookWindowsHookEx)
        if (session.threadId != 0) user32.PostThreadMessage(session.threadId, WM_QUIT, WPARAM(0), LPARAM(0))
    }

    override fun close() = disarm()

    private companion object {
        const val WH_MOUSE_LL = 14
        const val WM_LBUTTONDOWN = 0x0201
        const val WM_RBUTTONDOWN = 0x0204
        const val WM_MBUTTONDOWN = 0x0207
        const val WM_QUIT = 0x0012
        const val PM_NOREMOVE = 0
    }
}
