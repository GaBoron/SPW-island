// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.SettingsStore
import io.github.gaboron.spwisland.diagnostics.IslandLog

/** Shared quick settings for the surface menu and native trays. */
internal class IslandMenuCommands(
    private val store: SettingsStore,
    private val showAbout: () -> Unit
) {
    fun entries(): List<PopupMenuEntry> {
        val value = store.read()
        return buildList {
            add(toggle(TRANSLATION, "显示翻译", value.translation))
            add(toggle(KARAOKE, "逐字高亮", value.karaoke))
            add(toggle(SCROLL_VOLUME, "滚轮调节音量", value.scrollVolume))
            add(toggle(PLAYBACK_QUEUE, "控制播放队列", value.controlPlaybackQueue))
            add(separator())
            add(toggle(ENABLED, "显示词岛", value.enabled))
            add(toggle(CLICK_THROUGH, "鼠标穿透", value.clickThrough || value.autoHideOnHover))
            add(toggle(AUTO_HIDE, "悬停隐藏", value.autoHideOnHover))
            add(toggle(LOW_PERFORMANCE, "低性能模式", value.lowPerformance))
            add(separator())
            add(action(RECOVER, "找回词岛"))
            add(action(RESET_POSITION, "重置位置"))
            add(separator())
            add(action(ABOUT, "关于与状态"))
        }
    }

    fun execute(command: Int) {
        when (command) {
            RECOVER -> recordSettingsAction("recover") { executeCommand(command) }
            RESET_POSITION -> recordSettingsAction("reset_position") { executeCommand(command) }
            else -> executeCommand(command)
        }
    }

    private fun executeCommand(command: Int) {
        val value = store.read()
        when (command) {
            TRANSLATION -> store.set("translation", !value.translation)
            KARAOKE -> store.set("karaoke", !value.karaoke)
            SCROLL_VOLUME -> store.set("scroll_volume", !value.scrollVolume)
            PLAYBACK_QUEUE -> store.set("control_playback_queue", !value.controlPlaybackQueue)
            LOW_PERFORMANCE -> store.set("reduced_motion", !value.lowPerformance)
            CLICK_THROUGH -> {
                val enable = !value.clickThrough && !value.autoHideOnHover
                if (!enable && value.autoHideOnHover) store.set("auto_hide_on_hover", false)
                store.set("click_through", enable)
            }
            AUTO_HIDE -> store.set("auto_hide_on_hover", !value.autoHideOnHover)
            ENABLED -> store.set("enabled", !value.enabled)
            RECOVER -> {
                store.set("auto_hide_on_hover", false)
                store.set("hide_spw_player_foreground", false)
                store.set("click_through", false)
                store.set("enabled", true)
            }
            RESET_POSITION -> store.resetPosition()
            ABOUT -> showAbout()
        }
    }

    private fun recordSettingsAction(name: String, action: () -> Unit) {
        val operation = IslandLog.operation("menu", name)
        try {
            action()
            IslandLog.event("menu", "$name.settings_submitted", mapOf("presentationVerified" to false))
            operation.close()
        } catch (error: Throwable) {
            operation.failed(error)
            throw error
        }
    }

    private fun separator() = PopupMenuEntry(PopupMenuKind.SEPARATOR)
    private fun toggle(id: Int, label: String, selected: Boolean) =
        PopupMenuEntry(PopupMenuKind.TOGGLE, id, selected, label)
    private fun action(id: Int, label: String) = PopupMenuEntry(PopupMenuKind.ACTION, id, label = label)

    private companion object {
        const val LOW_PERFORMANCE = 101
        const val CLICK_THROUGH = 105
        const val AUTO_HIDE = 106
        const val ENABLED = 107
        const val TRANSLATION = 108
        const val KARAOKE = 109
        const val SCROLL_VOLUME = 110
        const val PLAYBACK_QUEUE = 111
        const val RECOVER = 201
        const val RESET_POSITION = 202
        const val ABOUT = 203
    }
}
