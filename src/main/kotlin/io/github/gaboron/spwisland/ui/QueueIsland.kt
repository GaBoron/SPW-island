// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.ui.ControlIsland.Companion.DIAMETER
import io.github.gaboron.spwisland.ui.ControlIsland.Companion.GAP
import io.github.gaboron.spwisland.ui.ControlIsland.Companion.PINCH
import io.github.gaboron.spwisland.ui.ControlIsland.Companion.RELEASE_GAP
import java.awt.Rectangle
import kotlin.math.roundToInt

/** Keep the list to the right of the lyric pivot and grow outwards from the moving controls. */
internal data class QueueIsland(val bounds: Rectangle, val controls: Rectangle, val reveal: Double) {
    val right = bounds.x + bounds.width
    val rows = (bounds.height - HEADER - FOOTER) / ROW
    val opacity = ControlIsland.smooth((reveal - .68) / .32).toFloat()
    val cornerBlend = ControlIsland.smooth((reveal - PINCH) / (.68 - PINCH))
    private val spread = spread(reveal)
    val left = controls.maxX + RELEASE_GAP - 1 + (GAP + 1 - RELEASE_GAP) * spread
    val width = DIAMETER + 1 + (bounds.width - DIAMETER - 1) * spread
    val height = DIAMETER + 1 + (bounds.height - DIAMETER - 1) * spread
    val top = controls.centerY + (bounds.centerY - controls.centerY) * spread - height / 2
    val scale = minOf(width / bounds.width, height / bounds.height)
    val contentX = left + (width - bounds.width * scale) / 2
    val contentY = top + (height - bounds.height * scale) / 2

    data class Split(val left: Int, val controlWidth: Int, val width: Int, val height: Int) {
        // Let the tip lead the motion. At the screen edge the controls yield exactly the space it needs.
        fun shift(reveal: Double): Double {
            val reach = DIAMETER + RELEASE_GAP
            val span = width + GAP
            return if (reveal < PINCH) ControlIsland.dropReach(reveal / PINCH) / span
                else (reach + (span - reach) * spread(reveal)) / span
        }
    }

    companion object {
        const val HEADER = 34
        const val ROW = 29
        private const val FOOTER = 12
        internal const val WIDTH = 256
        private const val MAX_ROWS = 7
        const val MAX_HEIGHT = HEADER + MAX_ROWS * ROW + FOOTER

        private fun spread(reveal: Double): Double {
            val t = ((reveal - PINCH) / (1 - PINCH)).coerceIn(0.0, 1.0)
            // Continue the tip's outward motion after separation, then settle at full size.
            return ControlIsland.smooth(t) + .3 * t * (1 - t) * (1 - t)
        }

        fun split(screen: Rectangle, pivot: Int, closedWidth: Int, room: Int): Split? {
            val available = screen.width - ControlIsland.GAP
            val controlWidth = minOf(closedWidth, maxOf(available - 156, available * 55 / 100))
            val width = minOf(WIDTH, available - controlWidth)
            if (width < 1) return null
            val rows = ((room - GAP - ControlIsland.BOUNCE - HEADER - FOOTER) / ROW).coerceIn(1, MAX_ROWS)
            // Give up slightly less than half the new span so the transport stays near the pivot.
            val shift = ((width + ControlIsland.GAP) * .42).roundToInt()
            val left = (pivot - controlWidth / 2 - shift)
                .coerceIn(screen.x, screen.x + available - width - controlWidth)
            return Split(left, controlWidth, width, HEADER + rows * ROW + FOOTER)
        }
    }
}
