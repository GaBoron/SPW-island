// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Point
import kotlin.math.roundToInt

/** One track for drawing, pointer capture and mapping the thumb back to the first visible row. */
internal class QueueScrollbar(private val width: Int, rows: Int, count: Int) {
    private val last = count - rows
    private val top = QueueIsland.HEADER + 5f
    private val track = rows * QueueIsland.ROW - 10f
    val length = maxOf(12f, track * rows / count)
    private val travel = track - length
    private var offset = 0f
    private var draggedTop: Float? = null
    val dragging get() = draggedTop != null

    init { require(last > 0 && travel > 0) }

    fun contains(point: Point) = point.x in width - 15 until width &&
        point.y >= top - 5 && point.y < top + track + 5

    fun thumbTop(first: Int) = draggedTop ?: (top + travel * first / last)

    /** Grab the thumb where it was pressed. A click on the track centers it at the pointer. */
    fun grab(first: Int, y: Int) {
        offset = (y - thumbTop(first)).takeIf { it in 0f..length } ?: length / 2
        draggedTop = thumbTop(first)
    }

    /** Follow the pointer continuously even if just one more song fits beyond the viewport. */
    fun dragTo(y: Int): Int {
        val fraction = ((y - offset - top) / travel).coerceIn(0f, 1f)
        draggedTop = top + fraction * travel
        return (fraction * last).roundToInt()
    }

    fun release() { draggedTop = null }
}
