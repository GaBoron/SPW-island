// SPDX-License-Identifier: GPL-3.0-only
@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)
package io.github.gaboron.spwisland.host

import com.xuncorp.spw.workshop.api.config.ConfigManager
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import io.github.gaboron.spwisland.core.*
import java.util.function.Consumer
import java.nio.file.Files
import kotlin.math.roundToInt
import io.github.gaboron.spwisland.diagnostics.IslandLog

class HostSettings(private val manager: ConfigManager, private val changed: () -> Unit) : SettingsStore, AutoCloseable {
    private val lock = Any()
    private val config = IslandConfigFile(manager.getConfig("island.json").getConfigPath())
    private var closed = false
    private var saveInProgress = false
    @Volatile private var accepted: IslandSettings = IslandSettings()
    private var hasAccepted = false
    private var fingerprint: ByteArray? = null
    private val watcher = IslandConfigWatch(config.getConfigPath(), ::refresh) {
        IslandLog.failure("settings", "sync.failed", it)
    }
    // Notifications are hints only. Keep our helper instead of adopting the settings form's
    // mutable cache, which can still contain the position from before the latest drag.
    private val listener = Consumer<ConfigHelper> { watcher.request() }
    init {
        loadSettings()
        accepted = decode()
        hasAccepted = true
        SettingsDiagnostics.changed(null, accepted, "initial")
        manager.addConfigChangeListener("island.json", listener)
        watcher.start()
    }

    override fun read(): IslandSettings = accepted
    private fun loadSettings() {
        // Native sliders use floating-point values. Persist whole-number settings as integers
        // so reopening SPW does not inherit noisy fractional values from the slider thumb.
        if (!Files.exists(config.getConfigPath()) || !config.reload()) return
        val normalized = normalizeIntegerSettings() or normalizeBackgroundProgressSetting()
        if (normalized) saveConfig()
    }
    private fun decode(): IslandSettings {
        val current = if (hasAccepted) accepted else null
        return readPosition().applyTo(IslandSettings(
        // An incomplete settings write must not change an accepted visibility policy.
        enabled = config.get("enabled", current?.enabled ?: true), translation = config.get("translation", true),
        karaoke = config.get("karaoke", true),
        forceKaraoke = config.get("force_karaoke", false),
        experimentalMultiLine = config.get("experimental_multi_line", false),
        hidePaused = config.get("hide_paused", current?.hidePaused ?: false),
        hideFullscreen = config.get("hide_fullscreen", current?.hideFullscreen ?: true),
        hideSpwPlayerForeground = config.get("hide_spw_player_foreground", current?.hideSpwPlayerForeground ?: false),
        clickThrough = config.get("click_through", current?.clickThrough ?: false),
        autoHideOnHover = config.get("auto_hide_on_hover", current?.autoHideOnHover ?: false),
        scrollVolume = config.get("scroll_volume", false),
        controlPlaybackQueue = config.get("control_playback_queue", false),
        // Keep the original key so existing users retain their enabled setting after the rename.
        lowPerformance = config.get("reduced_motion", false),
        obsEnabled = config.get("obs_enabled", false),
        obsX = boundedNumber("obs_x", 50),
        obsY = boundedNumber("obs_y", 0),
        obsScale = boundedNumber("obs_scale", 100),
        obsFps = boundedNumber("obs_fps", 30),
        obsWidth = boundedNumber("obs_width", 1920),
        obsHeight = boundedNumber("obs_height", 1080),
        notch = config.get("shape", "pill") == "notch",
        cornerRoundness = boundedNumber("corner_roundness", 95),
        coverColor = config.get("cover_color", false),
        backgroundStyle = IslandBackgroundStyle.fromStorage(config.get("background_style", "classic")),
        backgroundProgress = backgroundProgressMode(),
        fixedWidth = config.get("fixed_width", false),
        bassVibration = config.get("bass_vibration", false),
        sideContent = when (config.get("leading_content", "cover_spectrum")) {
            "spectrum" -> SideContent.SPECTRUM
            "cover" -> SideContent.COVER
            "none" -> SideContent.NONE
            else -> SideContent.COVER_SPECTRUM
        },
        fontFamily = readFontFamily(),
        fontWeight = readFontWeight(),
        fontSize = boundedNumber("font_size", 22), maxWidth = boundedNumber("max_width", 640),
        opacity = boundedNumber("opacity", 96), offsetMs = boundedNumber("offset_ms", 0)
    ))
    }

    private fun readPosition(): PositionState {
        val screen = config.get("screen", "")
        if (screen.isEmpty()) return PositionState()
        val anchor = IslandAnchor.fromStorage(config.get("position_anchor", ""))
        if (anchor != null) {
            val x = optionalNumber("position_x")
            val y = optionalNumber("position_y")
            val pivot = IslandAnchor(
                if (x == null) HorizontalAnchor.CENTER else anchor.horizontal,
                if (y == null) VerticalAnchor.TOP else anchor.vertical
            )
            return PositionState(screen, x, y, pivot)
        }
        // Old coordinates describe the top midpoint. Never mix axes from different anchors.
        val center = optionalNumber("center_x")
        val top = optionalNumber("top")
        return if (center != null || top != null) PositionState(screen, center, top, IslandAnchor.TOP_CENTER)
        else PositionState(screen)
    }

    internal fun refresh(): Boolean {
        var retry = false
        val notify = synchronized(lock) {
            if (closed) return true
            if (saveInProgress || !Files.exists(config.getConfigPath())) return false
            val bytes = Files.readAllBytes(config.getConfigPath())
            if (bytes.isEmpty()) return false
            if (fingerprint?.contentEquals(bytes) == true) return true
            // Failed/partial writes must not replace the last usable snapshot with defaults.
            val retainedPosition = if (hasAccepted) accepted.positionState() else null
            val retainedFont = if (hasAccepted) accepted.fontState() else null
            if (!config.reload(bytes)) return false
            val value = decodePreservingPluginSettings(retainedPosition, retainedFont)
            val positionRestored = restorePosition(retainedPosition)
            val fontRestored = restoreFont(retainedFont)
            // Decode numeric sliders without writing back during every form edit.
            val needsSave = positionRestored || fontRestored
            if (needsSave && !saveConfig()) return false
            // A later host write can race with save(). Recheck the file on the next notification or retry,
            // and never decode the mutable helper again to replace our owned state.
            fingerprint = if (needsSave) null else bytes
            retry = needsSave
            (value != accepted).also {
                if (it) SettingsDiagnostics.changed(accepted, value, "host")
                accepted = value
            }
        }
        if (notify) changed()
        return !retry
    }

    private fun decodePreservingPluginSettings(position: PositionState?, font: FontState?): IslandSettings {
        val decoded = decode()
        val positioned = position?.applyTo(decoded) ?: decoded
        return font?.applyTo(positioned) ?: positioned
    }

    private fun saveConfig(): Boolean {
        // All writes, including stale-state restoration, can notify listeners synchronously.
        saveInProgress = true
        return try { config.save() } finally { saveInProgress = false }
    }

    /** Position is plugin-owned state; SPW's settings form can write back a stale config snapshot. */
    private fun restorePosition(retained: PositionState?): Boolean {
        if (retained == null || readPosition() == retained) return false
        writePosition(retained)
        return true
    }

    private fun writePosition(position: PositionState) {
        config.set("screen", position.screen)
        config.set("position_x", position.x ?: Int.MIN_VALUE)
        config.set("position_y", position.y ?: Int.MIN_VALUE)
        config.set("position_anchor", position.anchor?.storageName ?: "")
    }

    private fun IslandSettings.positionState() = PositionState(screen, positionX, positionY, positionAnchor)

    private fun readFontFamily(): String = config.get("font_family", "").take(100).trim()

    private fun readFontWeight(): LyricFontWeight = LyricFontWeight.fromStorage(
        config.primitive("font_weight").toString().toDoubleOrNull()?.toInt()?.toString() ?: "400"
    )

    private fun readFont(): FontState = FontState(readFontFamily(), readFontWeight())

    /** The font picker owns these keys; SPW's settings form can save an older snapshot. */
    private fun restoreFont(retained: FontState?): Boolean {
        if (retained == null || readFont() == retained) return false
        config.set("font_family", retained.family)
        config.set("font_weight", retained.weight.storageName)
        return true
    }

    private fun IslandSettings.fontState() = FontState(fontFamily, fontWeight)

    // Text fields coexist with numeric values saved by sliders.
    private fun numericValue(raw: Any?): Double? = when (raw) {
        is String -> raw.trim().toDoubleOrNull()
        is Number -> raw.toDouble()
        else -> null
    }

    private fun boundedNumber(key: String, default: Int): Int {
        val limits = INTEGER_SETTINGS.getValue(key)
        return number(key, default, limits.first, limits.last)
    }

    private fun number(key: String, default: Int, min: Int, max: Int): Int =
        numericValue(config.primitive(key))?.takeIf { it in min.toDouble()..max.toDouble() }
            ?.roundToInt() ?: default

    private fun optionalNumber(key: String): Int? =
        number(key, Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE).takeUnless { it == Int.MIN_VALUE }

    private fun backgroundProgressMode(): BackgroundProgressMode =
        when (val value = config.primitive("background_progress")) {
            true -> BackgroundProgressMode.FILL
            is String -> when (value) {
                "fill" -> BackgroundProgressMode.FILL
                "top_line" -> BackgroundProgressMode.TOP_LINE
                else -> BackgroundProgressMode.OFF
            }
            else -> BackgroundProgressMode.OFF
        }

    private fun normalizeBackgroundProgressSetting(): Boolean {
        val value = config.primitive("background_progress")
        if (value !is Boolean) return false
        config.set("background_progress", if (value) "fill" else "off")
        return true
    }

    private fun normalizeIntegerSettings(): Boolean {
        var changed = false
        for ((key, limits) in INTEGER_SETTINGS) {
            val raw = config.primitive(key)
            val value = numericValue(raw) ?: continue
            if (value !in limits.first.toDouble()..limits.last.toDouble()) continue
            val rounded = value.roundToInt()
            if (raw !is Number || value != rounded.toDouble()) {
                config.set(key, rounded)
                changed = true
            }
        }
        return changed
    }
    override fun set(key: String, value: Any) = update { it.set(key, value) }
    override fun setClickThrough(enabled: Boolean) = update { writeClickThrough(enabled) }

    private fun writeClickThrough(enabled: Boolean) {
        config.set("click_through", enabled)
        if (!enabled) config.set("auto_hide_on_hover", false)
    }

    override fun recoverIsland() = update(replacesPosition = true) {
        it.set("enabled", true)
        writeClickThrough(false)
        it.set("hide_spw_player_foreground", false)
        writePosition(PositionState())
    }

    fun setFont(family: String, weight: LyricFontWeight) = update(replacesFont = true) {
        it.set("font_family", family.take(100).trim())
        it.set("font_weight", weight.storageName)
    }
    override fun savePosition(screen: String, x: Int, y: Int, anchor: IslandAnchor) = update(replacesPosition = true) {
        writePosition(PositionState(screen, x, y, anchor))
    }
    override fun resetPosition() = update(replacesPosition = true) {
        writePosition(PositionState())
    }
    override fun resetAll() = update(replacesPosition = true, replacesFont = true) { helper ->
        IslandSettingsDefaults.values.forEach { (key, value) -> helper.set(key, value) }
    }
    private fun update(replacesPosition: Boolean = false, replacesFont: Boolean = false,
                       change: (ConfigHelper) -> Unit) {
        synchronized(lock) {
            if (closed) return
            val retainedPosition = if (replacesPosition || !hasAccepted) null else accepted.positionState()
            val retainedFont = if (replacesFont || !hasAccepted) null else accepted.fontState()
            // Brief truncation and concurrent edits are normal for SPW's form. Retry a complete
            // read/merge/save, rather than saving defaults or reporting a transient race as failure.
            var saved = false
            for (attempt in 0 until 6) {
                if (!Files.exists(config.getConfigPath()) || config.reload()) {
                    restorePosition(retainedPosition)
                    restoreFont(retainedFont)
                    change(config)
                    val next = decodePreservingPluginSettings(retainedPosition, retainedFont)
                    if (saveConfig()) {
                        SettingsDiagnostics.changed(accepted, next, "plugin", attempt + 1)
                        accepted = next
                        fingerprint = null
                        saved = true
                        break
                    }
                }
                if (attempt < 5) Thread.sleep(10)
            }
            check(saved) { "词岛设置保存失败或配置仍在写入，未覆盖已有设置。" }
        }
        changed()
    }
    override fun close() {
        synchronized(lock) { closed = true }
        watcher.close()
        manager.removeConfigChangeListener(listener)
    }

    private data class IntegerLimits(val first: Int, val last: Int)
    private data class PositionState(
        val screen: String = "",
        val x: Int? = null,
        val y: Int? = null,
        val anchor: IslandAnchor? = null
    ) {
        fun applyTo(settings: IslandSettings) = settings.copy(
            screen = screen, positionX = x, positionY = y, positionAnchor = anchor
        )
    }
    private data class FontState(val family: String, val weight: LyricFontWeight) {
        fun applyTo(settings: IslandSettings) = settings.copy(fontFamily = family, fontWeight = weight)
    }

    private companion object {
        val INTEGER_SETTINGS = mapOf(
            "obs_x" to IntegerLimits(0, 100),
            "obs_y" to IntegerLimits(0, 100),
            "obs_scale" to IntegerLimits(25, 300),
            "obs_fps" to IntegerLimits(1, 60),
            "obs_width" to IntegerLimits(320, 7680),
            "obs_height" to IntegerLimits(180, 4320),
            "corner_roundness" to IntegerLimits(0, 100),
            "font_size" to IntegerLimits(12, 72),
            "max_width" to IntegerLimits(280, 1200),
            "opacity" to IntegerLimits(35, 100),
            "offset_ms" to IntegerLimits(-2000, 2000)
        )
    }
}
