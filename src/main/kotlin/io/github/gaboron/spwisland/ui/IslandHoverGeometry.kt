// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Shape
import java.awt.Insets
import java.awt.geom.AffineTransform
import kotlin.math.ceil

/** Maps visibility motion to a sticky notch or a centred capsule/circle, without scaling content. */
internal object IslandHoverGeometry {
    data class MaskKey(val width: Int, val height: Int, val notch: Boolean, val roundness: Int,
                       val reveal: Double, val prewarm: Boolean, val controls: ControlIsland?, val inset: Double)
    data class Frame(val shape: Shape, val lyrics: Shape, val maskKey: MaskKey, val opacity: Double,
                     val contentOpacity: Double, val contentOffsetY: Double)

    fun frame(width: Int, height: Int, notch: Boolean, roundness: Int,
              pose: IslandHoverMotion.Pose, previous: Frame? = null, controls: ControlIsland? = null, inset: Double = 0.0): Frame {
        val reveal = pose.reveal
        val prewarm = reveal == 0.0 && pose.animating
        val key = MaskKey(width, height, notch, roundness, reveal, prewarm, controls, inset)
        if (previous != null && previous.maskKey == key) return previous
        val w = (width - 1.0).coerceAtLeast(0.0)
        val h = (height - 1.0).coerceAtLeast(0.0)
        // Request a useful glass crop before revealing, rather than sampling an empty contour.
        val body = when {
            inset > 0.0 -> {
                val top = if (notch) 0.0 else inset
                IslandOutline.body(w - 2 * inset, h - top - inset, notch, roundness, reveal).apply {
                    transform(AffineTransform.getTranslateInstance(inset, top))
                }
            }
            reveal == 1.0 || prewarm -> IslandGeometry.silhouette(width, height, notch, roundness)
            else -> IslandOutline.body(w, h, notch, roundness, reveal)
        }
        val lyrics = if (controls == null || controls.main.x == 0 && controls.main.y == 0) body
            else AffineTransform.getTranslateInstance(controls.main.x.toDouble(), controls.main.y.toDouble())
                .createTransformedShape(body)
        val shape = if (controls == null) lyrics else ControlIslandShape.combine(lyrics, controls, roundness)
        return Frame(shape, lyrics, key,
            smooth(reveal / .08), smooth((reveal - .62) / .38),
            if (notch) (reveal - 1.0) * h * .35 else 0.0)
    }

    /** Reserve both the spreading attachment and the reveal crest before the animation starts. */
    fun padding(width: Int, height: Int, notch: Boolean): Insets {
        val spread = if (notch) IslandGeometry.attachmentSpread(width.toDouble(), height.toDouble()) else 0.0
        val horizontal = ceil(maxOf(spread, width * .04) + 2.0).toInt()
        val bottom = if (notch) ceil(height * .06 + 2.0).toInt() else 2
        return Insets(if (notch) 0 else 2, horizontal, bottom, horizontal)
    }

    private fun smooth(value: Double): Double = value.coerceIn(0.0, 1.0).let { it * it * (3.0 - 2.0 * it) }
}
