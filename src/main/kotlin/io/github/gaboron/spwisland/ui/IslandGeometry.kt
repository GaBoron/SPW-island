// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Shape

object IslandGeometry {
    private data class SilhouetteKey(val width: Int, val height: Int, val notch: Boolean,
                                     val roundness: Int)
    private var cachedKey: SilhouetteKey? = null
    private var cachedShape: Shape? = null

    internal fun bodyStretch(width: Double, height: Double) = minOf(height * 1.25, width * .16)

    internal fun attachmentSpread(width: Double, height: Double) =
        bodyStretch(width, height) + minOf(height * .85, width * .14)

    internal fun notchRadius(width: Double, height: Double, roundness: Int): Double {
        val limit = minOf((width - 20).coerceAtLeast(0.0) / 2, (height - 14).coerceAtLeast(0.0))
        return minOf(height * .45, 32.0, limit) * roundness.coerceIn(0, 100) / 100.0
    }

    /** Width reserved outside the element-safe rectangle for each curved side. */
    fun frameInset(height: Double, notch: Boolean, cornerRoundness: Int): Double {
        val h = (height - 1.0).coerceAtLeast(0.0)
        val scale = cornerRoundness.coerceIn(0, 100) / 100.0
        val radius = if (notch) {
            minOf(h * .45, 32.0) * scale + 10.0
        } else h / 2.0 * scale
        return .5 + radius
    }

    @Synchronized
    fun silhouette(width: Int, height: Int, notch: Boolean, cornerRoundness: Int = 95): Shape {
        val key = SilhouetteKey(width, height, notch, cornerRoundness.coerceIn(0, 100))
        if (key == cachedKey) return cachedShape!!
        val w = (width - 1).coerceAtLeast(0).toDouble()
        val h = (height - 1).coerceAtLeast(0).toDouble()
        return cache(key, IslandOutline.body(w, h, notch, key.roundness))
    }

    /** The visible body's lower corner, accounting for the half-pixel border on both sides. */
    fun bodyRadius(width: Int, height: Int, notch: Boolean, cornerRoundness: Int): Double {
        val w = (width - 1.0).coerceAtLeast(0.0)
        val h = (height - 1.0).coerceAtLeast(0.0)
        return if (notch) notchRadius(w, h, cornerRoundness)
            else minOf(w, h) / 2.0 * cornerRoundness.coerceIn(0, 100) / 100.0
    }

    fun progressEdgeInset(width: Int, height: Int, notch: Boolean, cornerRoundness: Int): Double =
        (if (notch) 10.5 else .5) + bodyRadius(width, height, notch, cornerRoundness)

    private fun cache(key: SilhouetteKey, shape: Shape): Shape {
        cachedKey = key
        cachedShape = shape
        return shape
    }
}
