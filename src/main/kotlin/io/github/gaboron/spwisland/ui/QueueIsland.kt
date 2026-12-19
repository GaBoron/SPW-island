// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Rectangle
import kotlin.math.roundToInt

/** Keep the list to the right of the lyric pivot and grow outwards from the moving controls. */
internal data class QueueIsland(val bounds: Rectangle, val controls: Rectangle, val reveal: Double) {
    val right = bounds.x + bounds.width
    val rows = (bounds.height - HEADER - FOOTER) / ROW
    val opacity = ControlIsland.smooth((reveal - .62) / .38).toFloat()
    val left = controls.x + controls.width + (ControlIsland.GAP * reveal).roundToInt()
    val width = minOf(bounds.width * reveal, (right - left).toDouble())
    private val stretch = ControlIsland.smooth(reveal / .62)
    val height = bounds.height * stretch
    val top = bounds.y * stretch + controls.centerY * (1 - stretch)

    data class Split(val left: Int, val controlWidth: Int, val width: Int, val height: Int)

    companion object {
        const val HEADER = 34
        const val ROW = 29
        private const val FOOTER = 12
        private const val WIDTH = 256
        private const val MAX_ROWS = 5

        fun split(screen: Rectangle, pivot: Int, closedWidth: Int, room: Int): Split? {
            val available = screen.width - ControlIsland.GAP
            val controlWidth = minOf(closedWidth, maxOf(available - 156, available * 55 / 100))
            val width = minOf(WIDTH, available - controlWidth)
            if (width < 1) return null
            val rows = ((room - ControlIsland.GAP - 4 - HEADER - FOOTER) / ROW).coerceIn(1, MAX_ROWS)
            // Give up slightly less than half the new span so the transport stays near the pivot.
            val shift = ((width + ControlIsland.GAP) * .42).roundToInt()
            val left = (pivot - controlWidth / 2 - shift)
                .coerceIn(screen.x, screen.x + available - width - controlWidth)
            return Split(left, controlWidth, width, HEADER + rows * ROW + FOOTER)
        }
    }
}
