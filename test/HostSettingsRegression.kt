// SPDX-License-Identifier: GPL-3.0-only
@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)
package io.github.gaboron.spwisland.host

import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import io.github.gaboron.spwisland.core.IslandAnchor
import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.LyricFontWeight
import io.github.gaboron.spwisland.ui.IslandMenuCommands
import java.nio.file.Files
import java.util.function.Consumer

internal fun checkHostSettings() {
    val path = Files.createTempFile("island-settings-", ".json")
    val manager = object : ConfigManager {
        override fun getConfig(): ConfigHelper = IslandConfigFile(path)
        override fun getConfig(fileName: String) = getConfig()
        override fun addConfigChangeListener(listener: Consumer<ConfigHelper>) = Unit
        override fun addConfigChangeListener(fileName: String, listener: Consumer<ConfigHelper>) = Unit
        override fun removeConfigChangeListener(listener: Consumer<ConfigHelper>) = Unit
    }
    val original = """{"corner_roundness":0,"screen":"left","center_x":-860,"top":34,
        "bass_vibration":true,"font_family":"Example","font_weight":700,"translation":"bad","unknown":[42]}"""
    val anchor = checkNotNull(IslandAnchor.fromStorage("bottom_right"))
    try {
        Files.writeString(path, original)
        HostSettings(manager) {}.use { store ->
            val settings = store.read()
            check(settings.cornerRoundness == 0 && settings.translation && settings.bassVibration)
            check(settings.fontFamily == "Example" && settings.fontWeight.storageName == "700")
            check(settings.positionX == -860 && settings.positionY == 34)
            check(settings.screen == "left" && settings.positionAnchor == IslandAnchor.TOP_CENTER)
            check(Files.readString(path) == original)
            store.savePosition("right", 2550, 800, anchor)
            store.setFont("Selected", LyricFontWeight.REGULAR)
            Files.writeString(path, original.replace(":0,", ":37,"))
            store.refresh()
            check(store.read().cornerRoundness == 37)
        }
        HostSettings(manager) {}.use { store ->
            val restored = store.read()
            check(restored.screen == "right" && restored.positionAnchor == anchor)
            check(restored.positionX == 2550 && restored.positionY == 800)
            check(restored.fontFamily == "Selected" && restored.fontWeight == LyricFontWeight.REGULAR)
            store.resetPosition()
        }
        HostSettings(manager) {}.use { store ->
            val reset = store.read()
            check(reset.screen.isEmpty() && reset.positionAnchor == null)
            check(reset.positionX == null && reset.positionY == null)
            check(reset.cornerRoundness == 37 && Files.readString(path).contains("\"unknown\":[42]"))
        }
        Files.writeString(path, """{"corner_roundness":"bad","font_family":false,"font_size":31}""")
        HostSettings(manager) {}.use { store ->
            check(store.read() == IslandSettings(fontSize = 31))
        }
        Files.writeString(path, """{"corner_roundness":101,"screen":"left","position_anchor":"bottom_left",
            "position_x":-120,"position_y":"bad","top":900}""")
        HostSettings(manager) {}.use { store ->
            val partial = store.read()
            check(partial.cornerRoundness == IslandSettings().cornerRoundness)
            check(partial.positionX == -120 && partial.positionY == null)
            check(partial.positionAnchor == IslandAnchor.fromStorage("top_left"))
        }
        Files.writeString(path, """{"enabled":false,"click_through":true,"auto_hide_on_hover":true,
            "hide_spw_player_foreground":true,"screen":"right","center_x":2200,"top":100,
            "scroll_volume":true,"font_family":"Selected","unknown":[42]}""")
        var notifications = 0
        val recovered = IslandSettings(scrollVolume = true, fontFamily = "Selected")
        HostSettings(manager) { notifications++ }.use { store ->
            val menu = IslandMenuCommands(store) {}
            menu.execute(menu.entries().single { it.label == "找回词岛" }.id)
            check(store.read() == recovered)
            check(notifications == 1)
        }
        HostSettings(manager) {}.use { store ->
            check(store.read() == recovered)
            store.set("auto_hide_on_hover", true)
            val menu = IslandMenuCommands(store) {}
            val toggle = menu.entries().single { it.label == "鼠标穿透" }
            check(toggle.selected)
            menu.execute(toggle.id)
            check(store.read() == recovered)
            store.resetAll()
            check(store.read() == IslandSettings())
        }
        HostSettings(manager) {}.use { store ->
            check(store.read() == IslandSettings())
            check(Files.readString(path).contains("\"unknown\":[42]"))
        }
    } finally {
        Files.deleteIfExists(path)
    }
}
