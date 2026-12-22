// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.ptr.IntByReference
import java.awt.GraphicsEnvironment
import kotlin.math.roundToInt

internal data class ProbedDisplayEnv(
    val gpu: String? = null,
    val refreshHz: Int? = null,
    val dpiPercent: Int? = null,
    val hdr: Boolean? = null
)

/**
 * Lightweight, non-blocking-safe Windows environment probe for opt-in telemetry.
 * Reuses spw-island-glass.dll DXGI/DisplayConfig code and JNA registry APIs (no subprocesses).
 */
internal object WindowsEnvironmentProbe {
    private interface GlassProbeApi : Library {
        fun GlassProbeEnvironment(
            originX: Int, originY: Int, usePoint: Int,
            gpuBuffer: ByteArray, gpuCapacity: Int,
            outRefreshHz: IntByReference,
            outDpiPercent: IntByReference,
            outHdr: IntByReference
        ): Int
    }

    private val native: GlassProbeApi? by lazy {
        runCatching {
            val dll = WindowsNativeResources.extract("/native/spw-island-glass.dll")
            Native.load(dll.toString(), GlassProbeApi::class.java)
        }.getOrNull()
    }

    fun readWindowsBuild(): Int? = runCatching {
        val raw = Advapi32Util.registryGetStringValue(
            WinReg.HKEY_LOCAL_MACHINE,
            "SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion",
            "CurrentBuildNumber"
        )
        raw.trim().toIntOrNull()?.takeIf { it in 1000..999_999 }
    }.getOrNull()

    fun probeDisplay(pointX: Int? = null, pointY: Int? = null): ProbedDisplayEnv {
        var gpu: String? = null
        var hz: Int? = null
        var dpi: Int? = null
        var hdr: Boolean? = null

        native?.let { api ->
            runCatching {
                val gpuBuf = ByteArray(256)
                val outHz = IntByReference(0)
                val outDpi = IntByReference(0)
                val outHdr = IntByReference(0)
                val usePoint = if (pointX != null && pointY != null) 1 else 0
                val rc = api.GlassProbeEnvironment(
                    pointX ?: 0, pointY ?: 0, usePoint,
                    gpuBuf, gpuBuf.size, outHz, outDpi, outHdr
                )
                if (rc == 0) {
                    val text = gpuBuf.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8).trim()
                    if (text.isNotEmpty()) gpu = text
                    if (outHz.value in 24..1000) hz = outHz.value
                    if (outDpi.value in 50..600) dpi = outDpi.value
                    hdr = outHdr.value == 1
                }
            }
        }

        // AWT fallback if native probe was unavailable or returned 0 for refresh rate / DPI.
        if (hz == null || dpi == null) {
            runCatching {
                val device = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice
                if (hz == null) {
                    hz = device.displayMode.refreshRate.takeIf { it in 24..1000 }
                }
                if (dpi == null) {
                    val scale = device.defaultConfiguration.defaultTransform.scaleX
                    dpi = (scale * 100.0).roundToInt().takeIf { it in 50..600 }
                }
            }
        }

        return ProbedDisplayEnv(gpu = gpu, refreshHz = hz, dpiPercent = dpi, hdr = hdr)
    }
}
