// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import com.sun.jna.Native
import io.github.gaboron.spwisland.diagnostics.IslandLog
import java.awt.Window

/** State flags shared with native/engine/Overlay.cpp. Only the AWT handle lookup needs JNA. */
internal object NativeOverlay {
    init { WindowsEngine.ensureLoaded() }

    const val TOPMOST = 2
    const val VISIBLE = 4
    const val MINIMIZED = 8
    const val LAYERED = 16
    const val TRANSPARENT = 32
    const val HAS_BOUNDS = 64
    const val SAME_PROCESS = 128

    external fun topmostState(window: Long, changed: Boolean, result: IntArray)
    external fun clickThrough(window: Long, enabled: Boolean): Int
    external fun fullscreen(window: Long): Boolean
    external fun snapshot(window: Long, names: Array<String?>): IntArray
}

/** Windows-only capabilities. All access is from the Swing event thread. */
class WindowsOverlay {
    private val state = IntArray(4)
    private var lastTopmostPeer = 0L
    private var peerGeneration = 0L

    fun reinforceTopmost(window: Window, force: Boolean = false): Boolean {
        if (!window.isDisplayable || !window.isVisible) return false
        val hwnd = Native.getWindowID(window)
        val peerChanged = hwnd != lastTopmostPeer
        val shouldReinforce = peerChanged || force
        NativeOverlay.topmostState(hwnd, shouldReinforce, state)
        val before = state[0]
        if (before == 0) {
            lastTopmostPeer = 0L
            IslandLog.state("window", "topmost", "peer_missing")
            return false
        }
        if (peerChanged) {
            peerGeneration++
            lastTopmostPeer = hwnd
        }
        val wasTopmost = before and NativeOverlay.TOPMOST != 0
        val wasVisible = before and NativeOverlay.VISIBLE != 0
        val wasMinimized = before and NativeOverlay.MINIMIZED != 0
        if (!shouldReinforce && wasTopmost && wasVisible && !wasMinimized) return true

        val after = state[1]
        val exists = after != 0
        val isTopmost = after and NativeOverlay.TOPMOST != 0
        val isVisible = after and NativeOverlay.VISIBLE != 0
        val isMinimized = after and NativeOverlay.MINIMIZED != 0
        val requested = state[2] != 0
        val errorCode = state[3]
        val result = mapOf("peerGeneration" to peerGeneration, "peerChanged" to peerChanged,
            "forced" to force,
            "pointerBits" to Long.SIZE_BITS, "insertAfter" to (-1L).toULong().toString(16),
            "wasTopmost" to wasTopmost, "wasVisible" to wasVisible, "wasMinimized" to wasMinimized,
            "requestSucceeded" to requested, "errorCode" to errorCode,
            "stage" to if (requested) "verify_native_state" else "set_window_pos",
            "nativeExists" to exists, "nativeTopmost" to isTopmost,
            "nativeVisible" to isVisible, "minimized" to isMinimized)
        if (!exists) {
            lastTopmostPeer = 0L
            IslandLog.state("window", "topmost", "peer_changed", result)
            return false
        }
        if (!requested || !isTopmost || !isVisible || isMinimized) {
            IslandLog.state("window", "topmost", "retry_required", result)
            // ERROR_INVALID_WINDOW_HANDLE is transient only when our target actually disappeared.
            // A still-valid target must retain the failure evidence, including invalid insert-after handles.
            val detail = when {
                errorCode == 1400 -> "目标窗口仍有效；置顶请求句柄无效"
                !requested -> "系统拒绝置顶请求"
                else -> "请求成功但原生状态校验未通过"
            }
            error("无法维持词岛置顶：$errorCode（$detail）")
        }
        IslandLog.state("window", "topmost", "verified", result)
        if (!wasTopmost || !wasVisible || wasMinimized) IslandLog.event("window", "topmost.repaired", result)
        return true
    }

    fun clickThrough(window: Window, enabled: Boolean) {
        if (!window.isDisplayable) return
        val error = NativeOverlay.clickThrough(Native.getWindowID(window), enabled)
        check(error == 0) { "无法更新词岛鼠标穿透：$error" }
    }

    fun foregroundIsFullscreen(window: Window): Boolean =
        window.isDisplayable && NativeOverlay.fullscreen(Native.getWindowID(window))
}
