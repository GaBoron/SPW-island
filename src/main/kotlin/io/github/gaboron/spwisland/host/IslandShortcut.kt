// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import com.xuncorp.spw.workshop.api.ActionShortcut
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.event.KeyEvent
import io.github.gaboron.spwisland.diagnostics.IslandLog

/** Registration must stay on the plugin start thread; SPW owns bindings and conflicts. */
internal class IslandShortcut(
    private val toggle: () -> Unit,
    private val raise: () -> Unit
) : AutoCloseable {
    private val registrations = mutableListOf<AutoCloseable>()
    @Volatile private var closed = false

    fun start() {
        if (closed) return
        val granted = WorkshopApi.manager.isPermissionGranted(PluginPermission.KEY_BINDINGS)
        IslandLog.state("permissions", "key_bindings", granted.toString())
        if (!granted) return
        registerShortcut(
            id = "toggle-island",
            label = "显示 / 隐藏词岛",
            defaultShortcut = ActionShortcut(KeyEvent.VK_D, ActionShortcut.CONTROL or ActionShortcut.SHIFT),
            action = toggle
        )
        registerShortcut(
            id = "raise-island",
            label = "强制唤醒并置顶词岛",
            defaultShortcut = ActionShortcut(
                KeyEvent.VK_D,
                ActionShortcut.CONTROL or ActionShortcut.ALT
            ),
            action = raise
        )
    }

    private fun registerShortcut(id: String, label: String, defaultShortcut: ActionShortcut, action: () -> Unit) {
        try {
            val handle = WorkshopApi.manager.keyBindingManager.register(
                id, label,
                defaultShortcut,
                hasGlobal = true,
                handler = Runnable {
                    if (!closed && WorkshopApi.manager.isPermissionGranted(PluginPermission.KEY_BINDINGS)) action()
                }
            )
            registrations += handle
            IslandLog.event("shortcut", "registered", mapOf("id" to id))
        } catch (error: PluginPermissionDeniedException) {
            IslandLog.failure("shortcut", "permission.revoked", error)
            // Permission can be revoked between the check and registration.
        }
    }

    override fun close() {
        closed = true
        try {
            registrations.forEach { registration ->
                IslandLog.attempt("shortcut", "unregister.failed") { registration.close() }
            }
        } finally {
            registrations.clear()
        }
    }
}
