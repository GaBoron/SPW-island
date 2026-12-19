// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.ui.ControlIsland.Companion.DIAMETER
import io.github.gaboron.spwisland.ui.ControlIsland.Companion.PINCH
import io.github.gaboron.spwisland.ui.ControlIsland.Companion.RELEASE_GAP
import java.awt.Shape
import java.awt.geom.AffineTransform
import java.awt.geom.Area
import java.awt.geom.Path2D

/** Work outwards from the lyric edge. Only the silhouette is reflected at the bottom of the screen. */
internal object ControlIslandShape {
    private const val CIRCLE = .5522847498307936
    private const val MAX_CORNER_RADIUS = 28.0

    fun combine(lyrics: Shape, island: ControlIsland, roundness: Int): Shape {
        val edge = if (island.above) lyrics.bounds2D.minY else lyrics.bounds2D.maxY
        val transform = AffineTransform.getTranslateInstance(island.main.centerX, edge)
        if (island.above) transform.scale(1.0, -1.0)
        if (island.expansion < PINCH) {
            // Remove the shared seam, including from the glass distance field and edge highlight.
            val drop = attached(island.expansion / PINCH)
            return Area(lyrics).apply { add(Area(transform.createTransformedShape(drop))) }
        }

        // Finish shaping the drop before controls appear. Lyric size never drives the corner radius.
        val corners = 100.0 + (roundness.coerceIn(0, 100) - 100.0) * island.cornerBlend
        val radius = MAX_CORNER_RADIUS * corners / 100.0
        val capsule = ContinuousCornerPath.roundedRectangle(island.width, island.height, corners, radius)
        transform.translate(island.centerX - island.main.centerX - island.width / 2, island.offset)
        return Path2D.Double(lyrics).apply {
            append(capsule.getPathIterator(transform), false)
            island.queue?.let { queue ->
                val list = ContinuousCornerPath.roundedRectangle(queue.width - 1, queue.height - 1, corners, radius)
                append(list.getPathIterator(AffineTransform.getTranslateInstance(queue.left + .5, queue.top + .5)), false)
            }
        }
    }

    private fun attached(t: Double): Shape {
        val root = 56 * (1 - t * t)
        val bottom = t * (RELEASE_GAP + DIAMETER * (.55 + .45 * t))
        // Blend a shallow bulge into a pendant bulb, keeping tangents shared at each join.
        val pull = ControlIsland.smooth(t / .74)
        fun blend(early: Double, late: Double) = early + (late - early) * pull
        val neck = blend(root * .54, 22 * (1 - t))
        val throat = blend(bottom * .40, RELEASE_GAP * t)
        val dx = blend(root * .14, 0.0)
        val dy = blend(bottom * .26, throat * .58)
        val rx = blend(root * .28, DIAMETER / 2)
        val center = blend(bottom * .84, (throat + bottom) / 2)
        val sideX = blend(root * .08, 0.0)
        val sideY = blend(bottom * .09, (bottom - center) * CIRCLE)
        val tip = rx * CIRCLE
        val release = ControlIsland.smooth((t - .84) / .16)
        val shoulder = neck - dx + tip * release
        val shoulderY = throat + dy * (1 - release)
        return Path2D.Double().apply {
            moveTo(-root, -1.0)
            lineTo(-root, 0.0)
            curveTo(-root * .68, 0.0, -neck - dx, throat - dy, -neck, throat)
            curveTo(-shoulder, shoulderY, -rx - sideX, center - sideY, -rx, center)
            curveTo(-rx + sideX, center + sideY, -tip, bottom, 0.0, bottom)
            curveTo(tip, bottom, rx - sideX, center + sideY, rx, center)
            curveTo(rx + sideX, center - sideY, shoulder, shoulderY, neck, throat)
            curveTo(neck + dx, throat - dy, root * .68, 0.0, root, 0.0)
            lineTo(root, -1.0)
            closePath()
        }
    }
}
