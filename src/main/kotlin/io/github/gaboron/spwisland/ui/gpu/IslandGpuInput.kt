// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.ui.IslandSurface
import java.awt.Component
import java.awt.Cursor
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import javax.swing.JComponent
import javax.swing.AbstractButton
import javax.swing.SwingUtilities
import io.github.gaboron.spwisland.ui.PlaybackProgress
import io.github.gaboron.spwisland.ui.QueuePanel

internal fun forwardMouseEvent(origin: Component, target: Component, event: MouseEvent, id: Int = event.id) {
    val point = SwingUtilities.convertPoint(origin, event.point, target)
    target.dispatchEvent(MouseEvent(target, id, event.`when`, event.modifiersEx, point.x, point.y,
        event.xOnScreen, event.yOnScreen, event.clickCount, event.isPopupTrigger, event.button))
}

internal fun forwardWheelEvent(origin: Component, target: Component, event: MouseWheelEvent) {
    val point = SwingUtilities.convertPoint(origin, event.point, target)
    target.dispatchEvent(MouseWheelEvent(target, event.id, event.`when`, event.modifiersEx, point.x, point.y,
        event.xOnScreen, event.yOnScreen, event.clickCount, event.isPopupTrigger, event.scrollType,
        event.scrollAmount, event.wheelRotation, event.preciseWheelRotation))
}

internal fun syncCursorAndTooltip(source: Component, tooltipHost: JComponent?, target: Component?) {
    val cursor = target?.cursor ?: Cursor.getDefaultCursor()
    if (source.cursor != cursor) source.cursor = cursor
    val tooltip = (target as? JComponent)?.toolTipText
    if (tooltipHost != null && tooltipHost.toolTipText != tooltip) tooltipHost.toolTipText = tooltip
}

/** Routes the native canvas's events to the existing Swing controls, including captured drags. */
internal class IslandGpuInput(private val source: Component, private val surface: IslandSurface,
                              private val redraw: () -> Unit) : AutoCloseable {
    private var hover: Component? = null
    private var pressed: Component? = null
    private var interactive = true
    private val listener = object : MouseAdapter() {
        override fun mouseEntered(e: MouseEvent) = move(e)
        override fun mouseMoved(e: MouseEvent) = move(e)
        override fun mouseExited(e: MouseEvent) { hover?.let { forwardMouseEvent(source, it, e, MouseEvent.MOUSE_EXITED) }; hover = null }
        override fun mousePressed(e: MouseEvent) {
            move(e); pressed = target(e); pressed?.let { forwardMouseEvent(source, it, e) }; redraw()
        }
        override fun mouseReleased(e: MouseEvent) {
            val captured = pressed
            captured?.let { forwardMouseEvent(source, it, e) }; pressed = null; move(e); redraw()
        }
        override fun mouseClicked(e: MouseEvent) { target(e)?.let { forwardMouseEvent(source, it, e) }; redraw() }
        override fun mouseDragged(e: MouseEvent) { pressed?.let { forwardMouseEvent(source, it, e) }; redraw() }
        override fun mouseWheelMoved(e: MouseWheelEvent) {
            if (!interactive) return
            val panel = surface.island
            val point = SwingUtilities.convertPoint(source, e.point, panel)
            if (!panel.contains(point)) return
            forwardWheelEvent(source, panel, e)
            redraw()
        }
    }

    init {
        source.addMouseListener(listener); source.addMouseMotionListener(listener)
        source.addMouseWheelListener(listener)
    }

    private fun target(event: MouseEvent): Component? {
        if (!interactive) return null
        val panel = surface.island
        val point = SwingUtilities.convertPoint(source, event.point, panel)
        if (!panel.contains(point)) return null
        return SwingUtilities.getDeepestComponentAt(panel, point.x, point.y)
    }

    private fun move(event: MouseEvent) {
        val next = target(event)
        if (next !== hover) {
            hover?.let { forwardMouseEvent(source, it, event, MouseEvent.MOUSE_EXITED) }
            next?.let { forwardMouseEvent(source, it, event, MouseEvent.MOUSE_ENTERED) }
            hover = next
        }
        next?.let { forwardMouseEvent(source, it, event, MouseEvent.MOUSE_MOVED) }
        syncCursorAndTooltip(source, source as? JComponent ?: source.parent as? JComponent, next)
    }

    fun setInteractive(value: Boolean) {
        if (interactive == value) return
        interactive = value
        if (!value) cancelInteraction()
    }

    private fun cancelInteraction() {
        hover?.let { it.dispatchEvent(MouseEvent(it, MouseEvent.MOUSE_EXITED,
            System.currentTimeMillis(), 0, -1, -1, 0, false)) }
        (pressed as? AbstractButton)?.model?.apply { isArmed = false; isPressed = false }
        (pressed as? PlaybackProgress)?.cancelGesture()
        (pressed as? QueuePanel)?.cancelGesture()
        hover = null; pressed = null
        syncCursorAndTooltip(source, source as? JComponent ?: source.parent as? JComponent, null)
    }

    override fun close() {
        source.removeMouseListener(listener); source.removeMouseMotionListener(listener)
        source.removeMouseWheelListener(listener)
        cancelInteraction()
    }
}
