// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.LyricFontWeight
import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.platform.SkikoRuntime
import io.github.gaboron.spwisland.platform.WindowsEngine
import javax.swing.SwingUtilities

/** One Win32 message loop per open picker. Only applying settings returns to the host UI thread. */
internal class WindowsFontPicker(
    private val apply: (String, LyricFontWeight) -> Unit,
    private val report: (Throwable) -> Unit
) : AutoCloseable {
    private var window = 0L
    private var running = false
    @Volatile private var closed = false

    private external fun runPicker(family: String, weight: Int, size: Int, preview: FontPreview)
    private external fun notifyWindow(handle: Long, close: Boolean)

    @Synchronized fun show(settings: IslandSettings) {
        if (closed) return
        if (running) {
            if (window != 0L) notifyWindow(window, false)
            return
        }
        running = true
        IslandLog.thread("SPW Island font picker") {
            try {
                WindowsEngine.ensureLoaded()
                SkikoRuntime.load()
                FontPreview(settings).use {
                    if (!closed) runPicker(settings.fontFamily, settings.fontWeight.value, settings.fontSize, it)
                }
            } catch (error: Throwable) {
                if (!closed) report(IllegalStateException("字体窗口启动失败", error))
            } finally {
                synchronized(this) { window = 0L; running = false }
            }
        }.start()
    }

    // Called synchronously by the native loop before the first show and after confirmation.
    @Synchronized private fun opened(handle: Long): Boolean {
        window = handle
        return !closed
    }

    private fun selected(name: String, weight: Int) {
        SwingUtilities.invokeLater { if (!closed) apply(name, LyricFontWeight(weight)) }
    }

    @Synchronized override fun close() {
        closed = true
        if (window != 0L) notifyWindow(window, true)
    }
}
