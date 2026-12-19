// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.ui.IslandHoverMotion
import io.github.gaboron.spwisland.ui.IslandSurface
import io.github.gaboron.spwisland.ui.LiquidGlassSurface
import java.awt.Color
import java.awt.Graphics
import java.awt.Robot
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.JWindow
import javax.swing.SwingUtilities

/** Opt-in visible Windows 11 check. Only probe the synthetic step in our own window. */
internal fun checkWindowsBlur() {
    val robot = Robot()
    lateinit var source: JFrame
    lateinit var owner: JFrame
    lateinit var popup: JWindow
    lateinit var surface: IslandSurface
    lateinit var renderer: IslandGpuRenderer
    val errors = mutableListOf<Throwable>()
    fun window() = JFrame().apply {
        isUndecorated = true
        focusableWindowState = false
        isAlwaysOnTop = true
    }
    println("Testing Windows composition in process ${ProcessHandle.current().pid()}")
    SwingUtilities.invokeAndWait {
        source = window()
        owner = window()
        popup = JWindow(source)
        surface = IslandSurface(materialPanel())
        renderer = IslandGpuRenderer(owner, surface, { errors.add(it) }) { errors.add(it) }
    }
    try {
        SwingUtilities.invokeAndWait {
            source.contentPane = object : JPanel() {
                override fun paintComponent(g: Graphics) {
                    g.color = Color.BLACK
                    g.fillRect(0, 0, width / 2, height)
                    g.color = Color.WHITE
                    g.fillRect(width / 2, 0, width / 2, height)
                }
            }
            source.setBounds(100, 100, 352, 208)
            source.isVisible = true
            owner.background = Color(0, 0, 0, 0)
            owner.contentPane = surface
            owner.setBounds(116, 116, 320, 176)
            owner.addNotify()
            owner.validate()
            renderer.install()
            owner.isVisible = true
            renderer.draw()
        }

        fun checkStep(label: String, expected: (Int, Int) -> Boolean) {
            // The top samples pass through the island, the lower ones through its transparent margin.
            repeat(50) {
                Thread.sleep(40)
                val left = robot.getPixelColor(272, 138).red
                val right = robot.getPixelColor(280, 138).red
                val outsideLeft = robot.getPixelColor(272, 260).red
                val outsideRight = robot.getPixelColor(280, 260).red
                if (outsideLeft < 12 && outsideRight > 240 && expected(left, right)) return
                check(it < 49) { "Expected $label, inside $left/$right, outside $outsideLeft/$outsideRight" }
            }
        }
        fun blurred() = checkStep("blur") { left, right -> left > 25 && right in (left + 1)..210 }
        fun clear() = checkStep("clear step") { left, right -> left < 15 && right > 240 }
        blurred()
        SwingUtilities.invokeAndWait {
            check(renderer.active && renderer.frames > 0 && renderer.cropRequests == 0L)
            check(renderer.glassStatus.summary == "Windows 原生合成") { renderer.glassStatus }
            surface.island.setSize(120, 96)
            renderer.draw()
        }
        clear()
        SwingUtilities.invokeAndWait {
            surface.island.setSize(320, 96)
            renderer.draw()
        }
        blurred()
        SwingUtilities.invokeAndWait {
            surface.hoverPose = IslandHoverMotion.Pose.HIDDEN
            renderer.draw()
        }
        clear()
        SwingUtilities.invokeAndWait {
            surface.hoverPose = IslandHoverMotion.Pose.SHOWN
            renderer.draw()
        }
        blurred()
        SwingUtilities.invokeAndWait {
            surface.island.settings = surface.island.settings.copy(lowPerformance = true)
            renderer.draw()
            check(renderer.cropRequests == 0L)
            check(errors.isEmpty()) { errors.toString() }
        }
        checkStep("classic background") { left, right -> left < 15 && right in 105..155 }
        SwingUtilities.invokeAndWait {
            owner.isVisible = false
            val settings = surface.island.settings.copy(lowPerformance = false)
            val menu = LiquidGlassSurface({ settings }, { errors.add(it) }, 32.0)
            menu.background = Color.BLACK
            popup.focusableWindowState = false
            popup.isAlwaysOnTop = true
            popup.background = Color(0, 0, 0, 0)
            popup.contentPane = menu
            popup.setBounds(116, 116, 320, 96)
            popup.addNotify()
            popup.validate()
            menu.showWhenReady { popup.isVisible = true }
        }
        checkStep("tinted popup") { left, right -> left in 8..35 && right in (left + 1)..55 }
        SwingUtilities.invokeAndWait { check(errors.isEmpty()) { errors.toString() } }
        println("Windows host backdrop, clipping, hover recovery, classic fallback and native popup passed")
    } finally {
        SwingUtilities.invokeAndWait {
            popup.dispose()
            renderer.close()
            surface.closeDiagnostics()
            surface.island.close()
            owner.dispose()
            source.dispose()
        }
    }
}
