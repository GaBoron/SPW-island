// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.platform.WindowsEngine
import java.awt.geom.Path2D
import java.awt.geom.PathIterator

/** JNI supplies one contour at a time. Path2D owns its copy for layout, hit testing and Skia. */
internal object IslandOutline {
    init { WindowsEngine.ensureLoaded() }

    private val scratch = ThreadLocal.withInitial { DoubleArray(4 * 24 * 7 + 16) }
    private external fun pill(width: Double, height: Double, rounding: Double, reveal: Double, out: DoubleArray): Int
    private external fun notch(width: Double, height: Double, rounding: Double, reveal: Double,
                              radius: Double, stretch: Double, spread: Double, out: DoubleArray): Int
    private external fun controls(width: Double, height: Double, rounding: Double, out: DoubleArray): Int
    private external fun drop(t: Double, halfWidth: Double, bottom: Double, gap: Double,
                              diameter: Double, out: DoubleArray): Int

    fun body(width: Double, height: Double, notch: Boolean, rounding: Int, reveal: Double = 1.0) = build { out ->
        if (notch) notch(width, height, rounding.toDouble(), reveal,
            IslandGeometry.notchRadius(width, height, rounding), IslandGeometry.bodyStretch(width, height),
            IslandGeometry.attachmentSpread(width, height), out)
        else pill(width, height, rounding.toDouble(), reveal, out)
    }

    fun panel(width: Double, height: Double, rounding: Double) = build { controls(width, height, rounding, it) }

    fun attached(t: Double, halfWidth: Double = 56.0) = build {
        drop(t, halfWidth, ControlIsland.dropReach(t), ControlIsland.RELEASE_GAP, ControlIsland.DIAMETER, it)
    }

    private inline fun build(write: (DoubleArray) -> Int): Path2D.Double {
        val data = scratch.get()
        val length = write(data)
        check(length in 0..data.size) { "Invalid native outline length" }
        val path = Path2D.Double(Path2D.WIND_NON_ZERO, length / 2)
        var i = 0
        while (i < length) {
            when (data[i++].toInt()) {
                PathIterator.SEG_MOVETO -> path.moveTo(data[i++], data[i++])
                PathIterator.SEG_LINETO -> path.lineTo(data[i++], data[i++])
                PathIterator.SEG_CUBICTO -> path.curveTo(data[i++], data[i++], data[i++], data[i++], data[i++], data[i++])
                PathIterator.SEG_CLOSE -> path.closePath()
                else -> error("Invalid native outline verb")
            }
        }
        return path
    }
}
