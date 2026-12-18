// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.VerticalAnchor
import java.awt.Rectangle
import kotlin.math.roundToInt

/** Both rectangles are panel-local. Placement and dragging always refer to the lyric island. */
internal data class ControlIsland(val main: Rectangle, val bounds: Rectangle, val expansion: Double) {
    val above = bounds.y < main.y
    val panelWidth = maxOf(main.x + main.width, bounds.x + bounds.width)
    val panelHeight = main.height + EXTENT
    val infoX = bounds.x + INFO_INSET
    val infoWidth = bounds.width - 2 * INFO_INSET
    val infoBaseline = bounds.y + 25f
    val buttonTop = bounds.y + 31
    val progressX = bounds.x + PROGRESS_INSET
    val progressWidth = (bounds.width - 2 * PROGRESS_INSET).coerceAtLeast(1)
    val progressTop = buttonTop + BUTTON_HEIGHT
    val opacity = smooth((expansion - CONTENT_START) / (1 - CONTENT_START)).toFloat()
    val cornerBlend = smooth((expansion - PINCH) / (CONTENT_START - PINCH))

    // The falling drop gains height before it spreads. Keep both renderers' content inside it.
    private val travel = ((expansion - PINCH) / (1 - PINCH)).coerceIn(0.0, 1.0)
    private val spread = smooth(travel)
    val width = DIAMETER + (bounds.width - 1 - DIAMETER) * spread
    val height = DIAMETER + (bounds.height - 1 - DIAMETER) * travel * (2 - travel)
    val contentScale = (width + 1) / bounds.width
    val centerX = main.centerX + (bounds.centerX - main.centerX) * spread
    val offset = RELEASE_GAP + (GAP + 1 - RELEASE_GAP) * travel + bounce(expansion)
    val centerY = if (above) main.y + .5 - offset - height / 2 else main.height - .5 + offset + height / 2

    fun retainsHover(x: Int, y: Int, margin: Int): Boolean {
        // The gap retains an existing hover, but never participates in hit testing.
        fun near(rect: Rectangle) = x >= rect.x - margin && x < rect.x + rect.width + margin &&
            y >= rect.y - margin && y < rect.y + rect.height + margin
        return near(main) || near(bounds)
    }

    companion object {
        const val WIDTH = 312
        const val HEIGHT = 90
        const val BUTTON_HEIGHT = 26
        private const val INFO_INSET = 42f
        private const val PROGRESS_INSET = 36
        const val GAP = 10
        private const val BOUNCE = 4
        const val EXTENT = HEIGHT + GAP + BOUNCE
        const val PINCH = .46
        private const val CONTENT_START = .68
        const val DIAMETER = 36.0
        const val RELEASE_GAP = 6.0

        private fun bounce(expansion: Double) = BOUNCE * ((expansion - 1) / IslandExpandedMotion.OPEN_OVERSHOOT)
            .coerceIn(0.0, 1.0)

        fun place(screen: Rectangle, lyrics: Rectangle, anchor: VerticalAnchor, maxWidth: Int,
                  expansion: Double): ControlIsland? {
            if (expansion <= 0.0) return null
            val roomAbove = lyrics.y - screen.y
            val roomBelow = screen.y + screen.height - lyrics.y - lyrics.height
            val above = if (minOf(roomAbove, roomBelow) >= EXTENT) anchor == VerticalAnchor.BOTTOM
                else roomAbove > roomBelow
            val width = minOf(WIDTH, maxWidth, screen.width)
            // Match the integer pivot used by IslandPlacement even for a narrower, odd-width lyric.
            val left = (lyrics.x + lyrics.width / 2 - width / 2)
                .coerceIn(screen.x, screen.x + screen.width - width)
            val main = Rectangle(maxOf(0, lyrics.x - left), if (above) EXTENT else 0, lyrics.width, lyrics.height)
            val bounce = bounce(expansion).roundToInt()
            val top = if (above) BOUNCE - bounce else main.height + GAP + bounce
            return ControlIsland(main, Rectangle(maxOf(0, left - lyrics.x), top, width, HEIGHT), expansion)
        }

        internal fun smooth(t: Double) = t.coerceIn(0.0, 1.0).let { it * it * (3.0 - 2.0 * it) }
    }
}
