// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import java.awt.Color
import java.awt.Shape
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JPanel
import javax.swing.JWindow

/** DirectComposition bypasses AWT's alpha hit map. A shaped, nonfocusable input peer owns mouse capture. */
internal class WindowsGpuInput(private val owner: Window) : AutoCloseable {
    val component = JPanel(null).apply {
        background = Color.BLACK
        isDoubleBuffered = false
    }
    private val window = JWindow(owner).apply {
        type = Window.Type.UTILITY
        focusableWindowState = false
        isAutoRequestFocus = false
        isAlwaysOnTop = true
        background = Color.BLACK
        contentPane = component
        // Zero alpha is excluded from Windows hit testing. The minimum nonzero uniform
        // alpha keeps input active without an AWT per-pixel bitmap or repainting lyrics.
        opacity = 1f / 255f
    }
    private var regionKey: Any? = null
    private val native = WindowsOverlay()
    internal val captureWindow: Window get() = window
    private val visibility = object : ComponentAdapter() {
        override fun componentHidden(event: ComponentEvent) {
            // A queued HIDDEN notification can arrive after the owner has already reopened.
            if (!owner.isVisible) window.isVisible = false
        }
    }
    private val activation = object : WindowAdapter() {
        override fun windowActivated(event: WindowEvent) {
            // Raising a focusable owner must not leave its transparent input peer behind the canvas.
            if (window.isVisible) window.toFront()
        }
    }

    init {
        owner.addComponentListener(visibility)
        owner.addWindowListener(activation)
    }

    fun update(key: Any, clickThrough: Boolean, shape: () -> Shape) {
        if (clickThrough || !owner.isVisible) {
            if (window.isVisible) window.isVisible = false
            return
        }
        val x = owner.x
        val y = owner.y
        val width = owner.width
        val height = owner.height
        if (window.x != x || window.y != y || window.width != width || window.height != height) {
            window.setBounds(x, y, width, height)
        }
        if (regionKey != key) { window.shape = shape(); regionKey = key }
        if (!window.isVisible) window.isVisible = true
    }

    fun hide() { if (window.isVisible) window.isVisible = false }

    fun verifyNativeState() {
        if (owner.isVisible && window.isVisible) {
            check(native.reinforceTopmost(window)) { "辅助窗口输入层不可用" }
        }
    }

    fun raiseTopmost() {
        if (owner.isVisible && window.isVisible) {
            check(native.reinforceTopmost(window, force = true)) { "辅助窗口输入层不可用" }
        }
    }

    override fun close() {
        owner.removeComponentListener(visibility)
        owner.removeWindowListener(activation)
        window.dispose()
    }
}
