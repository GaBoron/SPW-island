// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.SettingsStore
import io.github.gaboron.spwisland.platform.SystemTheme
import io.github.gaboron.spwisland.diagnostics.IslandLog
import java.awt.*
import javax.swing.*

/** Recovery controls remain available in SPW settings even if the tray is unavailable. */
class IslandMenu(private val store: SettingsStore, private val report: (Throwable) -> Unit,
                 private val owner: Window, status: () -> List<IslandStatusEntry> = { emptyList() }) : AutoCloseable {
    private var tray: TrayIcon? = null
    private var windowsTray: WindowsTray? = null
    private val commands = IslandMenuCommands(store, ::about)
    private val popup = LightweightPopupMenu(owner, report, store::read)
    private val aboutDialog = AboutDialog(owner, report, status, store::read)
    val aboutVisible: Boolean get() = aboutDialog.isVisible
    private fun action(block: () -> Unit) { try { block() } catch (e: Exception) { report(e) } }
    fun popup(owner: Component, x: Int, y: Int) {
        val origin = owner.locationOnScreen
        showPopup(Point(origin.x + x, origin.y + y))
    }
    fun installTray() {
        popup.prewarm(commands.entries(), !SystemTheme.isLight())
        if (windowsTray != null || tray != null) return
        try {
            windowsTray = WindowsTray(
                { action { store.set("enabled", !store.read().enabled) } },
                ::showPopup, report)
            return
        } catch (error: Exception) { report(error) }
        if (!SystemTray.isSupported() || tray != null) return
        val created = TrayIcon(ApplicationIdentity.icon, ApplicationIdentity.NAME).apply {
            isImageAutoSize = true
            addActionListener { SwingUtilities.invokeLater { action { store.set("enabled", !store.read().enabled) } } }
            addMouseListener(object : java.awt.event.MouseAdapter() {
                override fun mousePressed(event: java.awt.event.MouseEvent) = showPopup(event)
                override fun mouseReleased(event: java.awt.event.MouseEvent) = showPopup(event)
                private fun showPopup(event: java.awt.event.MouseEvent) {
                    if (!event.isPopupTrigger) return
                    val anchor = Point(event.xOnScreen, event.yOnScreen)
                    if (SwingUtilities.isEventDispatchThread()) this@IslandMenu.showPopup(anchor)
                    else SwingUtilities.invokeLater { this@IslandMenu.showPopup(anchor) }
                }
            })
        }
        SystemTray.getSystemTray().add(created)
        tray = created
        IslandLog.warn("tray", "awt_fallback.installed", mapOf("independentIdentity" to false))
    }
    private fun showPopup(anchor: Point) {
        popup.show(
            commands.entries(),
            useDark = !SystemTheme.isLight(),
            anchor = anchor
        ) { command ->
            action { commands.execute(command) }
        }
    }
    fun about() = aboutDialog.show()
    override fun close() {
        popup.close()
        windowsTray?.close(); windowsTray = null
        aboutDialog.close()
        tray?.let { SystemTray.getSystemTray().remove(it) }; tray = null
    }
}
