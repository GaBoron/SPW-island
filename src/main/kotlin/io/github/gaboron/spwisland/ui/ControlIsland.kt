// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.VerticalAnchor
import java.awt.Insets
import java.awt.Rectangle
import kotlin.math.roundToInt

/** Panel-local coordinates. Placement and dragging always refer to the lyric island. */
internal data class ControlIsland(val main: Rectangle, val bounds: Rectangle, val expansion: Double,
                                 val queue: QueueIsland? = null) {
    val above = bounds.y < main.y
    val panelWidth = maxOf(main.x + main.width, bounds.x + bounds.width, queue?.right ?: 0)
    val panelHeight = main.height + maxOf(HEIGHT, queue?.bounds?.height ?: 0) + GAP + BOUNCE
    val infoX = bounds.x + INFO_INSET
    val infoWidth = bounds.width - 2 * INFO_INSET
    val infoBaseline = bounds.y + 25f
    val buttonTop = bounds.y + 31
    val progressX = bounds.x + PROGRESS_INSET
    val progressWidth = (bounds.width - 2 * PROGRESS_INSET).coerceAtLeast(1)
    val progressTop = buttonTop + BUTTON_HEIGHT
    val opacity = smooth((expansion - CONTENT_START) / (1 - CONTENT_START)).toFloat()
    val cornerBlend = smooth((expansion - PINCH) / (CONTENT_START - PINCH))

    // The falling drop gains height before it spreads. Keep the controls inside it.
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
        return near(main) || near(bounds) || queue?.let { near(it.bounds) } == true
    }

    companion object {
        const val WIDTH = 312
        const val HEIGHT = 90
        const val BUTTON_HEIGHT = 26
        private const val INFO_INSET = 42f
        private const val PROGRESS_INSET = 36
        const val GAP = 10
        const val BOUNCE = 4
        const val EXTENT = HEIGHT + GAP + BOUNCE
        const val PINCH = .46
        private const val CONTENT_START = .68
        const val DIAMETER = 36.0
        const val RELEASE_GAP = 6.0

        internal fun extent(includeQueue: Boolean): Int =
            if (includeQueue) maxOf(HEIGHT, QueueIsland.MAX_HEIGHT) + GAP + BOUNCE else EXTENT

        internal fun reservedWidth(maxWidth: Int, includeQueue: Boolean): Int =
            if (includeQueue) maxOf(maxWidth, WIDTH + GAP + QueueIsland.WIDTH) else maxWidth

        internal fun reservedCanvasBounds(screen: Rectangle, lyrics: Rectangle, anchor: VerticalAnchor,
                                          maxWidth: Int, padding: Insets): Rectangle? {
            val reserved = place(screen, lyrics, anchor, maxWidth, 1.0, 1.0) ?: return null
            return Rectangle(
                lyrics.x - reserved.main.x - padding.left,
                lyrics.y - reserved.main.y - padding.top,
                reserved.panelWidth + padding.left + padding.right,
                reserved.panelHeight + padding.top + padding.bottom
            ).intersection(screen)
        }

        /** Keep the native backing window sized and positioned for the queue before its first open. */
        internal fun canvasBounds(screen: Rectangle, lyrics: Rectangle, anchor: VerticalAnchor,
                                  maxWidth: Int, padding: Insets, includeQueue: Boolean,
                                  presentation: Rectangle): Rectangle {
            if (!includeQueue) return presentation
            return reservedCanvasBounds(screen, lyrics, anchor, maxWidth, padding)?.union(presentation) ?: presentation
        }

        internal fun dropReach(t: Double) = t * (RELEASE_GAP + DIAMETER * (.55 + .45 * t))

        private fun bounce(expansion: Double) = BOUNCE * ((expansion - 1) / IslandExpandedMotion.OPEN_OVERSHOOT)
            .coerceIn(0.0, 1.0)

        fun place(screen: Rectangle, lyrics: Rectangle, anchor: VerticalAnchor, maxWidth: Int,
                  expansion: Double, queueReveal: Double = 0.0): ControlIsland? {
            if (expansion <= 0.0) return null
            val roomAbove = lyrics.y - screen.y
            val roomBelow = screen.y + screen.height - lyrics.y - lyrics.height
            val above = if (minOf(roomAbove, roomBelow) >= EXTENT) anchor == VerticalAnchor.BOTTOM
                else roomAbove > roomBelow
            val closedWidth = minOf(WIDTH, maxWidth, screen.width)
            // Match the integer pivot used by IslandPlacement even for a narrower, odd-width lyric.
            val pivot = lyrics.x + lyrics.width / 2
            val left = (pivot - closedWidth / 2).coerceIn(screen.x, screen.x + screen.width - closedWidth)
            val reveal = queueReveal.coerceIn(0.0, 1.0)
            val split = if (reveal > 0) QueueIsland.split(screen, pivot, closedWidth,
                if (above) roomAbove else roomBelow) else null
            // Reserve the landing area once, including when the controls open above the lyrics.
            val origin = minOf(lyrics.x, split?.left ?: left, left)
            val extent = maxOf(HEIGHT, split?.height ?: 0) + GAP + BOUNCE
            val main = Rectangle(lyrics.x - origin, if (above) extent else 0, lyrics.width, lyrics.height)
            val bounce = bounce(expansion).roundToInt()
            val top = if (above) extent - HEIGHT - GAP - bounce else main.height + GAP + bounce
            val controls = Rectangle(left - origin, top, closedWidth, HEIGHT)
            val queue = split?.let {
                val shift = it.shift(reveal)
                controls.x += ((it.left - left) * shift).roundToInt()
                controls.width += ((it.controlWidth - closedWidth) * shift).roundToInt()
                val x = it.left - origin + it.controlWidth + GAP
                val y = if (above) top + HEIGHT - it.height else top
                QueueIsland(Rectangle(x, y, it.width, it.height), controls, reveal)
            }
            return ControlIsland(main, controls, expansion, queue)
        }

        internal fun smooth(t: Double) = t.coerceIn(0.0, 1.0).let { it * it * (3.0 - 2.0 * it) }
    }
}
