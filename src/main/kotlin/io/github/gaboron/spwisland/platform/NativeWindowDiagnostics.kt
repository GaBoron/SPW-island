// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import com.sun.jna.Native
import java.awt.Window

/** OS state describes the native window, not the compositor's final pixels. */
internal object NativeWindowDiagnostics {
    private const val HEADER = 3
    private const val STRIDE = 5
    private const val MAX_ABOVE = 64

    fun read(window: Window): Map<String, Any?> {
        val names = arrayOfNulls<String>(MAX_ABOVE + 2)
        val data = NativeOverlay.snapshot(Native.getWindowID(window), names)
        // Rows 0 and 1 are the overlay and foreground. Each has flags and a native rectangle.
        fun flag(row: Int, mask: Int) = data[HEADER + row * STRIDE] and mask != 0
        fun bounds(row: Int): List<Int>? {
            if (!flag(row, NativeOverlay.HAS_BOUNDS)) return null
            val i = HEADER + row * STRIDE
            return listOf(data[i + 1], data[i + 2], data[i + 3], data[i + 4])
        }
        val exists = data[HEADER] != 0
        val aboveClasses = mutableListOf<String>()
        val overlappingAbove = mutableListOf<Map<String, Any?>>()
        for (row in 2 until (data.size - HEADER) / STRIDE) {
            val name = names[row].orEmpty()
            val topmost = flag(row, NativeOverlay.TOPMOST)
            if (topmost) aboveClasses += name
            overlappingAbove += mapOf("class" to name, "topmost" to topmost,
                "sameProcess" to flag(row, NativeOverlay.SAME_PROCESS), "bounds" to bounds(row))
        }
        return mapOf("nativeExists" to exists, "nativeVisible" to flag(0, NativeOverlay.VISIBLE),
            "minimized" to if (exists) flag(0, NativeOverlay.MINIMIZED) else "unknown",
            "showCommand" to data[0].takeIf { it >= 0 },
            "nativeTopmost" to flag(0, NativeOverlay.TOPMOST),
            "nativeStyle" to mapOf("layered" to flag(0, NativeOverlay.LAYERED),
                "clickThrough" to flag(0, NativeOverlay.TRANSPARENT)),
            "nativeBounds" to bounds(0), "foregroundClass" to names[1], "foregroundBounds" to bounds(1),
            "overlappingTopmostAbove" to aboveClasses,
            "overlappingWindowsAbove" to overlappingAbove,
            "zOrderSample" to mapOf("inspected" to data[1], "truncated" to (data[2] != 0),
                "region" to "native_backing_rect", "evidence" to "z_order_only_compositor_unverified"),
            "compositorVisibility" to "unknown")
    }
}
