// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

enum class SideContent(val showsSpectrum: Boolean, val showsSides: Boolean) {
    COVER_SPECTRUM(true, true),
    SPECTRUM(true, true),
    COVER(false, true),
    NONE(false, false)
}
enum class BackgroundProgressMode { OFF, FILL, TOP_LINE }

enum class IslandBackgroundStyle(
    val storageName: String,
    val tintBackground: Boolean = false,
    val isClassic: Boolean = false
) {
    CLASSIC("classic", isClassic = true),
    CLASSIC_COLOR("classic_color", tintBackground = true, isClassic = true),
    CLASSIC_LIGHT("classic_light", isClassic = true),
    CLASSIC_LIGHT_COLOR("classic_light_color", tintBackground = true, isClassic = true),
    ARTWORK_FLOW("artwork_flow"),
    GAUSSIAN_BLUR("gaussian_blur"),
    LIQUID_GLASS("liquid_glass");

    companion object {
        fun fromStorage(value: String): IslandBackgroundStyle =
            entries.firstOrNull { it.storageName == value } ?: CLASSIC
    }
}

data class IslandSettings(
    val enabled: Boolean = true,
    val translation: Boolean = true,
    val karaoke: Boolean = true,
    val forceKaraoke: Boolean = false,
    val experimentalMultiLine: Boolean = false,
    val hidePaused: Boolean = false,
    val hideFullscreen: Boolean = true,
    val hideSpwPlayerForeground: Boolean = false,
    val clickThrough: Boolean = false,
    val autoHideOnHover: Boolean = false,
    val scrollVolume: Boolean = false,
    val controlPlaybackQueue: Boolean = false,
    val lowPerformance: Boolean = false,
    val obsEnabled: Boolean = false,
    val obsX: Int = 50,
    val obsY: Int = 0,
    val obsScale: Int = 100,
    val obsFps: Int = 30,
    val obsWidth: Int = 1920,
    val obsHeight: Int = 1080,
    val telemetryEnabled: Boolean = false,
    val telemetryPrompted: Boolean = false,
    val notch: Boolean = false,
    val cornerRoundness: Int = 95,
    val coverColor: Boolean = false,
    val backgroundStyle: IslandBackgroundStyle = IslandBackgroundStyle.CLASSIC,
    val backgroundProgress: BackgroundProgressMode = BackgroundProgressMode.OFF,
    val fixedWidth: Boolean = false,
    val sideContent: SideContent = SideContent.COVER_SPECTRUM,
    val fontFamily: String = "",
    val fontWeight: LyricFontWeight = LyricFontWeight.REGULAR,
    val fontSize: Int = 22,
    val maxWidth: Int = 640,
    val opacity: Int = 96,
    val offsetMs: Int = 0,
    val screen: String = "",
    val positionX: Int? = null,
    val positionY: Int? = null,
    val positionAnchor: IslandAnchor? = null,
    val legacyCenterX: Int? = null,
    val legacyTop: Int? = null
) : java.io.Serializable

interface SettingsStore {
    fun read(): IslandSettings
    fun set(key: String, value: Any)
    fun setFont(family: String, weight: LyricFontWeight) {
        set("font_family", family)
        set("font_weight", weight.storageName)
    }
    fun savePosition(screen: String, x: Int, y: Int, anchor: IslandAnchor)
    fun resetPosition()
    fun resetAll()
}
