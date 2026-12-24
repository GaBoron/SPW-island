// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

/** Persisted defaults for the complete plugin configuration, including settings hidden on one platform. */
object IslandSettingsDefaults {
    private val defaults = IslandSettings()

    val values: Map<String, Any> = linkedMapOf(
        "enabled" to defaults.enabled,
        "translation" to defaults.translation,
        "karaoke" to defaults.karaoke,
        "force_karaoke" to defaults.forceKaraoke,
        "experimental_multi_line" to defaults.experimentalMultiLine,
        "hide_paused" to defaults.hidePaused,
        "hide_fullscreen" to true,
        "hide_spw_player_foreground" to defaults.hideSpwPlayerForeground,
        "click_through" to defaults.clickThrough,
        "auto_hide_on_hover" to defaults.autoHideOnHover,
        "control_playback_queue" to defaults.controlPlaybackQueue,
        "reduced_motion" to defaults.lowPerformance,
        "obs_enabled" to defaults.obsEnabled,
        "obs_x" to defaults.obsX,
        "obs_y" to defaults.obsY,
        "obs_scale" to defaults.obsScale,
        "obs_fps" to defaults.obsFps,
        "obs_width" to defaults.obsWidth,
        "obs_height" to defaults.obsHeight,
        "telemetry_enabled" to defaults.telemetryEnabled,
        "telemetry_prompted" to defaults.telemetryPrompted,
        "shape" to "pill",
        "corner_roundness" to defaults.cornerRoundness,
        "cover_color" to defaults.coverColor,
        "background_style" to defaults.backgroundStyle.storageName,
        "background_progress" to "off",
        "fixed_width" to defaults.fixedWidth,
        "leading_content" to "cover_spectrum",
        "font_family" to defaults.fontFamily,
        "font_weight" to defaults.fontWeight.storageName,
        "font_size" to defaults.fontSize,
        "max_width" to defaults.maxWidth,
        "opacity" to defaults.opacity,
        "offset_ms" to defaults.offsetMs,
        "screen" to defaults.screen,
        "position_x" to Int.MIN_VALUE,
        "position_y" to Int.MIN_VALUE,
        "position_anchor" to "",
        "center_x" to Int.MIN_VALUE,
        "top" to Int.MIN_VALUE,
        "vertical_anchor" to "free"
    )
}
