// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.ui.ControlIsland.Companion.PINCH
import java.awt.Shape
import java.awt.geom.AffineTransform
import java.awt.geom.Area
import java.awt.geom.Path2D

/** Work outwards from the lyric edge. Only the silhouette is reflected at the bottom of the screen. */
internal object ControlIslandShape {
    fun combine(lyrics: Shape, island: ControlIsland, roundness: Int): Shape {
        val edge = if (island.above) lyrics.bounds2D.minY else lyrics.bounds2D.maxY
        val transform = AffineTransform.getTranslateInstance(island.main.centerX, edge)
        if (island.above) transform.scale(1.0, -1.0)
        if (island.expansion < PINCH) {
            // Remove the shared seam, including from the glass distance field and edge highlight.
            val drop = IslandOutline.attached(island.expansion / PINCH)
            return Area(lyrics).apply { add(Area(transform.createTransformedShape(drop))) }
        }

        // Finish shaping the drop before controls appear. Lyric size never drives the corner radius.
        val corners = 100.0 + (roundness.coerceIn(0, 100) - 100.0) * island.cornerBlend
        val capsule = IslandOutline.panel(island.width, island.height, corners)
        transform.translate(island.centerX - island.main.centerX - island.width / 2, island.offset)
        val shape = Path2D.Double(lyrics)
        val queue = island.queue
        if (queue != null && queue.reveal < PINCH) {
            // Turn the same drop sideways. Its root fits the straight edge between the two corners.
            val side = AffineTransform.getTranslateInstance(island.centerX + island.width / 2, island.centerY)
            side.quadrantRotate(-1)
            val drop = IslandOutline.attached(queue.reveal / PINCH, 16.0)
            val joined = Area(transform.createTransformedShape(capsule))
            joined.add(Area(side.createTransformedShape(drop)))
            shape.append(joined, false)
            return shape
        }
        shape.append(capsule.getPathIterator(transform), false)
        if (queue != null) {
            val rounding = 100.0 + (corners - 100.0) * queue.cornerBlend
            val list = IslandOutline.panel(queue.width - 1, queue.height - 1, rounding)
            shape.append(list.getPathIterator(AffineTransform.getTranslateInstance(queue.left + .5, queue.top + .5)), false)
        }
        return shape
    }
}
