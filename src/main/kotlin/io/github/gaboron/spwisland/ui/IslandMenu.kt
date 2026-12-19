// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.SettingsStore
import io.github.gaboron.spwisland.platform.SystemTheme
import java.awt.Component
import java.awt.Point
import java.awt.Window

/** Recovery controls remain available in SPW settings even if the tray is unavailable. */
class IslandMenu(private val store: SettingsStore, private val report: (Throwable) -> Unit,
                 private val owner: Window, status: () -> List<IslandStatusEntry> = { emptyList() }) : AutoCloseable {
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
        if (windowsTray != null) return
        windowsTray = WindowsTray(
            { action { store.set("enabled", !store.read().enabled) } },
            ::showPopup, report
        )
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
    }
}
