// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import java.awt.Component
import java.awt.Window
import java.awt.KeyEventPostProcessor
import java.awt.KeyboardFocusManager
import java.beans.PropertyChangeListener
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import javax.swing.AbstractButton
import javax.swing.JComponent
import javax.swing.SwingUtilities

/** Either native peer can receive a hit after activation; both route to the same Swing controls. */
internal class SwingGlassInput(private val sources: List<Component>, private val content: JComponent,
                                private val owner: Window, private val changed: () -> Unit) : AutoCloseable {
    private var hovered: Component? = null
    private var pressed: Component? = null
    private var closed = false
    private val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
    private val keyboard = KeyEventPostProcessor { e ->
        if (!closed && SwingUtilities.getWindowAncestor(e.component) === owner)
            SwingUtilities.invokeLater { if (!closed) changed() }
        false
    }
    private val focusChanged = PropertyChangeListener { e ->
        val oldInOwner = e.oldValue is Component && SwingUtilities.getWindowAncestor(e.oldValue as Component) === owner
        val newInOwner = e.newValue is Component && SwingUtilities.getWindowAncestor(e.newValue as Component) === owner
        if (oldInOwner || newInOwner)
            SwingUtilities.invokeLater { if (!closed) changed() }
    }
    private val listener = object : MouseAdapter() {
        override fun mouseEntered(e: MouseEvent) = move(e)
        override fun mouseMoved(e: MouseEvent) = move(e)
        override fun mouseExited(e: MouseEvent) {
            if (closed) return
            hovered?.let { send(it, e, MouseEvent.MOUSE_EXITED) }; hovered = null; changed()
        }
        override fun mousePressed(e: MouseEvent) {
            if (closed) return
            if (!owner.isFocused) owner.requestFocus()
            move(e); pressed = target(e)
            pressed?.let { it.requestFocusInWindow(); send(it, e) }
            changed()
        }
        override fun mouseReleased(e: MouseEvent) {
            if (closed) return
            pressed?.let { send(it, e) }
            if (closed) return
            pressed = null; move(e); changed()
        }
        override fun mouseClicked(e: MouseEvent) {
            if (closed) return
            target(e)?.let { send(it, e) }
            changed()
        }
        override fun mouseDragged(e: MouseEvent) {
            if (closed) return
            pressed?.let { send(it, e) }
            changed()
        }
        override fun mouseWheelMoved(e: MouseWheelEvent) {
            if (closed) return
            var target = deepest(e)
            while (target != null && target !== content && target.mouseWheelListeners.isEmpty()) target = target.parent
            if (target != null && target.mouseWheelListeners.isNotEmpty()) {
                forwardWheelEvent(e.component, target, e)
            }
            changed()
        }
    }

    init {
        sources.forEach { source ->
            source.addMouseListener(listener)
            source.addMouseMotionListener(listener)
            source.addMouseWheelListener(listener)
        }
        focus.addKeyEventPostProcessor(keyboard)
        focus.addPropertyChangeListener("focusOwner", focusChanged)
    }

    private fun deepest(e: MouseEvent): Component? {
        val p = SwingUtilities.convertPoint(e.component, e.point, content)
        return SwingUtilities.getDeepestComponentAt(content, p.x, p.y)
    }

    private fun target(e: MouseEvent): Component? {
        var target = deepest(e)
        while (target != null && target !== content && target !is AbstractButton &&
            target.mouseListeners.isEmpty() && target.mouseMotionListeners.isEmpty()) target = target.parent
        return target
    }

    private fun move(e: MouseEvent) {
        if (closed) return
        val next = target(e)
        if (next !== hovered) {
            hovered?.let { forwardMouseEvent(e.component, it, e, MouseEvent.MOUSE_EXITED) }
            next?.let { forwardMouseEvent(e.component, it, e, MouseEvent.MOUSE_ENTERED) }
            hovered = next
            changed()
        }
        next?.let { forwardMouseEvent(e.component, it, e, MouseEvent.MOUSE_MOVED) }
        sources.forEach { source -> syncCursorAndTooltip(source, source as? JComponent, next) }
    }

    private fun send(target: Component, e: MouseEvent, id: Int = e.id) =
        forwardMouseEvent(e.component, target, e, id)

    override fun close() {
        closed = true
        sources.forEach { source ->
            source.removeMouseListener(listener)
            source.removeMouseMotionListener(listener)
            source.removeMouseWheelListener(listener)
            syncCursorAndTooltip(source, source as? JComponent, null)
        }
        focus.removeKeyEventPostProcessor(keyboard)
        focus.removePropertyChangeListener("focusOwner", focusChanged)
        (pressed as? AbstractButton)?.model?.apply { isArmed = false; isPressed = false }
        pressed = null; hovered = null
    }
}
