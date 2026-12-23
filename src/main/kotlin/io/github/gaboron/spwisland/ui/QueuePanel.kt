// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.PlaybackQueue
import java.awt.Cursor
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.SwingUtilities

/** Swing hit target for the Skia queue. Only visible rows are shaped and retained. */
internal class QueuePanel(private val actions: PlaybackActions) : JComponent() {
    private val motion = IslandTransitionMotion(false, 0.0,
        timing = IslandTransitionMotion.Timing(open = .44, pillClose = .34, notchClose = .34))
    val animating get() = motion.animating
    var open = false
        private set
    private var data: PlaybackQueue? = null
    private var rows = 0
    private var first = 0
    private var remainder = 0.0
    private var pointer: Point? = null
    private var hovered = -1
    private var pressed: String? = null
    private var cached: QueueContent? = null
    private var scrollbar: QueueScrollbar? = null
    private var barActive = false
    val dragging get() = scrollbar?.dragging == true

    init {
        isVisible = false
        val mouse = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) = hover(e.point)
            override fun mouseEntered(e: MouseEvent) = hover(e.point)
            override fun mouseExited(e: MouseEvent) = hover(null)
            override fun mousePressed(e: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(e) || !open || !isVisible) return
                val bar = scrollbar
                if (bar != null && bar.contains(e.point)) {
                    pressed = null
                    bar.grab(first, e.y)
                    remainder = 0.0
                    drag(e.point)
                } else pressed = entryAt(e.point)?.id
            }
            override fun mouseDragged(e: MouseEvent) = drag(e.point)
            override fun mouseReleased(e: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(e)) return
                if (dragging) {
                    drag(e.point)
                    scrollbar?.release()
                    hover(e.point)
                    return
                }
                val id = pressed
                pressed = null
                if (open && isVisible && id != null && id == entryAt(e.point)?.id) actions.playQueueEntry(id)
            }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    fun toggle() {
        open = !open
        actions.showQueue(open)
        if (!open) cancelGesture()
    }

    fun cancelGesture() {
        pressed = null
        scrollbar?.release()
        hover(null)
    }

    fun dismiss() {
        if (open) toggle()
        motion.update(false, 0.0, instant = true, notch = false)
        layoutQueue(null)
    }

    fun update(expanded: Boolean, dt: Double, instant: Boolean): Double {
        if (!expanded && open) toggle()
        return motion.update(open, dt, instant, notch = false).coerceIn(0.0, 1.0)
    }

    fun layoutQueue(island: QueueIsland?) {
        isVisible = island?.reveal == 1.0 && open
        if (island == null) {
            data = null
            cached = null
            scrollbar = null
            first = 0
            remainder = 0.0
            return
        }
        val resized = width != island.bounds.width || rows != island.rows
        bounds = island.bounds
        rows = island.rows
        val next = if (open) actions.queueSnapshot() else data
        if (!resized && next === data) return
        val count = next?.entries?.size ?: 0
        if (resized || count != data?.entries?.size) {
            scrollbar = if (count > rows) QueueScrollbar(width, rows, count) else null
        }
        if (!dragging && (resized || next?.currentIndex != data?.currentIndex || next?.current?.id != data?.current?.id)) {
            // Keep a preceding song for context only when the current row still fits.
            first = (next?.currentIndex ?: 0) - if (rows > 1) 1 else 0
        }
        data = next
        first = first.coerceIn(0, lastStart())
        cached = null
        hover(pointer)
    }

    private fun lastStart() = ((data?.entries?.size ?: 0) - rows).coerceAtLeast(0)

    private fun drag(point: Point) {
        val bar = scrollbar ?: return
        if (!bar.dragging) return
        first = bar.dragTo(point.y)
        cached = null
        hover(point)
    }

    fun scroll(rotation: Double) {
        if (!open || !isVisible || dragging) return
        remainder += rotation
        val steps = remainder.toInt()
        remainder -= steps
        val next = (first + steps).coerceIn(0, lastStart())
        if (next == first) return
        first = next
        pressed = null
        cached = null
        hover(pointer)
    }

    private fun rowAt(point: Point?): Int {
        if (point == null || !contains(point) || point.y < QueueIsland.HEADER ||
            scrollbar?.contains(point) == true) return -1
        val row = (point.y - QueueIsland.HEADER) / QueueIsland.ROW
        return if (row < rows && first + row < (data?.entries?.size ?: 0)) first + row else -1
    }

    private fun entryAt(point: Point) = data?.entries?.getOrNull(rowAt(point))

    private fun hover(point: Point?) {
        pointer = point
        val active = dragging || (point != null && scrollbar?.contains(point) == true)
        val index = if (active) -1 else rowAt(point)
        if (index == hovered && active == barActive && cached != null) return
        hovered = index
        barActive = active
        cached = null
        cursor = Cursor.getPredefinedCursor(if (index >= 0 || active) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR)
        toolTipText = data?.entries?.getOrNull(index)?.let {
            // Keep media titles as plain text, including titles that start with an HTML tag.
            "${index + 1}. ${it.title}" + if (it.artist.isBlank()) "" else " · ${it.artist}"
        }
    }

    fun content(island: QueueIsland?, palette: IslandPalette): QueueContent? {
        if (island == null || island.opacity <= 0f) return null
        return cached?.takeIf { it.theme == palette.theme && it.accent == palette.accent }
            ?: QueueContent(width, rows, data, first, hovered, scrollbar, barActive, palette).also { cached = it }
    }
}
