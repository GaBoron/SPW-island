// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Shape
import java.awt.geom.Area
import java.awt.geom.Path2D
import java.awt.geom.PathIterator
import java.awt.geom.Rectangle2D

/** Intersect only nearby contours; parsing the whole line for every grapheme exhausts the host heap. */
internal class LyricGlyphOutline private constructor(private val contours: List<Contour>, private val winding: Int) {
    class Budget(var work: Int = 0)
    private data class Contour(val path: Path2D.Double, val bounds: Rectangle2D, val segments: Int)
    // Adjacent contours usually belong to nearby glyphs. Keep path order even for bidi runs.
    private val spans = DoubleArray(((contours.size + GROUP - 1) / GROUP) * 2)
    private val defaultBudget = Budget()

    init {
        for (i in contours.indices) {
            val box = contours[i].bounds
            val slot = i / GROUP * 2
            if (i % GROUP == 0) {
                spans[slot] = box.minX
                spans[slot + 1] = box.maxX
            } else {
                spans[slot] = minOf(spans[slot], box.minX)
                spans[slot + 1] = maxOf(spans[slot + 1], box.maxX)
            }
        }
    }

    fun nearby(bounds: Rectangle2D, budget: Budget = defaultBudget): Shape? {
        val selected = Path2D.Double(winding)
        var segments = 0
        for (slot in spans.indices step 2) {
            if (spans[slot] >= bounds.maxX || spans[slot + 1] <= bounds.minX) continue
            val first = slot / 2 * GROUP
            for (i in first until minOf(first + GROUP, contours.size)) {
                val contour = contours[i]
                if (!contour.bounds.intersects(bounds)) continue
                segments += contour.segments
                if (segments > 2_048 || budget.work + segments > 131_072) return null
                selected.append(contour.path, false)
            }
        }
        budget.work += segments
        return selected
    }

    fun clipped(bounds: Rectangle2D, budget: Budget = defaultBudget): Shape? =
        nearby(bounds, budget)?.let { Area(it).apply { intersect(Area(bounds)) } }

    companion object {
        private const val GROUP = 16

        fun from(shape: Shape): LyricGlyphOutline? {
            val iterator = shape.getPathIterator(null)
            val winding = iterator.windingRule
            val contours = mutableListOf<Contour>()
            val point = DoubleArray(6)
            var path = Path2D.Double(winding)
            var count = 0
            var total = 0
            fun finish() {
                if (count > 0) contours += Contour(path, path.bounds2D, count)
                path = Path2D.Double(winding); count = 0
            }
            while (!iterator.isDone) {
                if (++total > 32_768) return null
                when (iterator.currentSegment(point)) {
                    PathIterator.SEG_MOVETO -> { finish(); path.moveTo(point[0], point[1]) }
                    PathIterator.SEG_LINETO -> path.lineTo(point[0], point[1])
                    PathIterator.SEG_QUADTO -> path.quadTo(point[0], point[1], point[2], point[3])
                    PathIterator.SEG_CUBICTO -> path.curveTo(point[0], point[1], point[2], point[3], point[4], point[5])
                    PathIterator.SEG_CLOSE -> path.closePath()
                }
                count++
                iterator.next()
            }
            finish()
            return LyricGlyphOutline(contours, winding)
        }
    }
}
