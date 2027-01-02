// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.IslandBackgroundStyle
import io.github.gaboron.spwisland.core.IslandSettings
import java.awt.Color
import kotlin.math.roundToInt
import kotlin.math.pow

internal val IslandSettings.islandTheme: IslandTheme
    get() = when (backgroundStyle) {
        IslandBackgroundStyle.CLASSIC_LIGHT,
        IslandBackgroundStyle.CLASSIC_LIGHT_COLOR -> IslandTheme.LIGHT
        IslandBackgroundStyle.ARTWORK_FLOW -> IslandTheme.FLOW
        else -> IslandTheme.DARK
    }

/** Fixed theme colors are independent of the current cover. */
internal enum class IslandTheme(val light: Boolean, val dim: Color, val translation: Color, val muted: Color) {
    DARK(false, Color(126, 129, 138), Color(177, 182, 195), Color(165, 174, 192)),
    LIGHT(true, Color(91, 96, 107), Color(68, 75, 90), Color(73, 82, 99)),
    FLOW(false, Color(168, 176, 192), Color(211, 218, 233), Color(213, 220, 235));

    val background = if (light) Color(248, 249, 252) else Color(7, 8, 12)
    val border = if (light) Color(0, 0, 0, 42) else Color(255, 255, 255, 19)
    val foreground = if (light) Color(20, 23, 30) else Color.WHITE
    val outline = if (light) Color(255, 255, 255, 215) else Color(0, 0, 0, 200)
    val status = if (light) Color(70, 85, 103) else Color(115, 131, 149)
    val waiting = if (light) Color(39, 53, 72) else Color(190, 204, 221)
    val button = if (light) Color(36, 43, 56) else Color(223, 228, 237)
    val disabledButton = if (light) Color(128, 135, 148) else Color(110, 118, 132)
    val track = if (light) Color(189, 194, 205) else Color(72, 77, 89)
    val info = LyricColors(muted, dim, null)
}

data class LyricColors(val text: Color, val dim: Color, val outline: Color?)

internal data class IslandPalette(val theme: IslandTheme, val lyric: Color, val background: Color,
                                  val spectrum: Color, val accent: Color, val lyricOutline: Boolean) {
    fun colors(text: Color, forceOutline: Boolean = false) =
        LyricColors(text, theme.dim, theme.outline.takeIf { lyricOutline || forceOutline })

    private val backgroundFillTarget by lazy(LazyThreadSafetyMode.PUBLICATION) { progressTargetRgb(background) }
    private val blackFillTarget by lazy(LazyThreadSafetyMode.PUBLICATION) { progressTargetRgb(Color.BLACK) }

    private fun progressTargetRgb(base: Color): Int {
        val hsb = Color.RGBtoHSB(base.red, base.green, base.blue, null)
        val brightness = if (theme.light) hsb[2] - .10f
            else (hsb[2] + .10f).coerceAtMost(maxOf(lyric.red, lyric.green, lyric.blue) / 255f * .35f)
        return Color.HSBtoRGB(hsb[0], hsb[1] * .82f, brightness)
    }

    /** Replace the base tint at the same opacity without allocating Color/HSB objects per frame. */
    fun progressFillRgb(alpha: Int, amount: Double, base: Color = background): Int {
        val filled = when {
            base === background -> backgroundFillTarget
            base === Color.BLACK -> blackFillTarget
            else -> progressTargetRgb(base)
        }
        fun mix(a: Int, b: Int) = (a + (b - a) * amount).roundToInt().coerceIn(0, 255)
        val r = mix(base.red, filled ushr 16 and 255)
        val g = mix(base.green, filled ushr 8 and 255)
        val b = mix(base.blue, filled and 255)
        return ((alpha and 255) shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Replace the base tint at the same opacity. */
    fun progressFill(alpha: Int, amount: Double, base: Color = background): Color =
        Color(progressFillRgb(alpha, amount, base), true)

    companion object {
        private val FLOW_BACKGROUND = Color(31, 41, 67)
        private const val BACKGROUND_BRIGHTNESS = .11f
        private const val MAX_BACKGROUND_SATURATION = .65f
        private const val MAX_LYRIC_SATURATION = .42f
        // Match the neutral/chromatic saturation cutoff used when sampling artwork in Artwork.cpp.
        private const val MIN_COVER_SATURATION = .12f
        private const val MAX_LIGHT_ACCENT_SATURATION = .85f
        private const val LIGHT_ACCENT_BRIGHTNESS = .68f
        private const val MIN_LIGHT_ACCENT_BRIGHTNESS = .21f
        private const val MIN_COVER_CONTRAST = 10.0
        private const val MIN_TRANSPARENT_CONTRAST = 4.5

        // The incoming and outgoing lyric rows can share a frame during transitions.
        private class Entry(val settings: IslandSettings, val cover: Int?, val palette: IslandPalette)
        @Volatile private var current: Entry? = null
        @Volatile private var outgoing: Entry? = null

        fun from(settings: IslandSettings, coverRgb: Int?): IslandPalette {
            val last = current
            if (last != null && last.settings === settings && last.cover == coverRgb) return last.palette
            val other = outgoing
            if (other != null && other.settings === settings && other.cover == coverRgb) return other.palette
            val palette = create(settings, coverRgb)
            outgoing = last
            current = Entry(settings, coverRgb, palette)
            return palette
        }

        private fun create(settings: IslandSettings, coverRgb: Int?): IslandPalette {
            val theme = settings.islandTheme
            val flow = theme == IslandTheme.FLOW
            val cover = coverRgb?.let { Color(it) }
            val hsb = cover?.let { Color.RGBtoHSB(it.red, it.green, it.blue, null) }
            val chromaticHsb = hsb?.takeIf { it[1] >= MIN_COVER_SATURATION }
            val backgroundHsb = if (settings.backgroundStyle.tintBackground) chromaticHsb else null
            val foregroundHsb = if (settings.coverColor) chromaticHsb else null
            val background = when {
                flow -> if (hsb == null) FLOW_BACKGROUND else Color.getHSBColor(hsb[0], hsb[1].coerceAtMost(.65f), .24f)
                backgroundHsb == null -> theme.background
                theme.light -> Color.getHSBColor(backgroundHsb[0], backgroundHsb[1] * .09f, .99f)
                else -> Color.getHSBColor(backgroundHsb[0], backgroundHsb[1].coerceAtMost(MAX_BACKGROUND_SATURATION), BACKGROUND_BRIGHTNESS)
            }
            val lyric = when {
                foregroundHsb == null -> theme.foreground
                theme.light -> Color.getHSBColor(foregroundHsb[0], foregroundHsb[1].coerceAtMost(.8f), .21f)
                else -> brightCoverColor(foregroundHsb[0], foregroundHsb[1], background)
            }
            val spectrum = when {
                foregroundHsb == null -> theme.foreground
                theme.light -> Color.getHSBColor(foregroundHsb[0], foregroundHsb[1].coerceAtMost(.85f), .35f)
                else -> Color.getHSBColor(foregroundHsb[0], foregroundHsb[1].coerceAtMost(.55f), 1f)
            }
            val accent = when {
                foregroundHsb == null -> theme.foreground
                theme.light -> lightAccentColor(foregroundHsb[0], foregroundHsb[1], background)
                else -> brightCoverColor(foregroundHsb[0], foregroundHsb[1], background)
            }
            // Test the least distinct lyric shade over the worst-case desktop for this palette.
            val outline = when {
                flow -> true
                theme.light -> contrast(theme.dim, composite(background, settings.opacity, 0)) < MIN_TRANSPARENT_CONTRAST
                foregroundHsb != null && backgroundHsb != null -> {
                    val visible = composite(background, settings.opacity, 255)
                    minOf(contrast(lyric, visible), contrast(theme.dim, visible),
                        contrast(theme.translation, visible)) < MIN_TRANSPARENT_CONTRAST
                }
                else -> false
            }
            return IslandPalette(theme, lyric, background, spectrum, accent, outline)
        }

        private fun lightAccentColor(hue: Float, saturation: Float, background: Color): Color {
            val preferred = saturation.coerceAtMost(MAX_LIGHT_ACCENT_SATURATION)
            val color = Color.getHSBColor(hue, preferred, LIGHT_ACCENT_BRIGHTNESS)
            if (contrast(color, background) >= MIN_TRANSPARENT_CONTRAST) return color
            var low = MIN_LIGHT_ACCENT_BRIGHTNESS
            var high = LIGHT_ACCENT_BRIGHTNESS
            repeat(8) {
                val middle = (low + high) / 2f
                if (contrast(Color.getHSBColor(hue, preferred, middle), background) >= MIN_TRANSPARENT_CONTRAST)
                    low = middle else high = middle
            }
            return Color.getHSBColor(hue, preferred, low)
        }

        private fun brightCoverColor(hue: Float, saturation: Float, background: Color): Color {
            val preferred = saturation.coerceAtMost(MAX_LYRIC_SATURATION)
            val color = Color.getHSBColor(hue, preferred, 1f)
            if (contrast(color, background) >= MIN_COVER_CONTRAST) return color
            var low = 0f
            var high = preferred
            repeat(8) {
                val middle = (low + high) / 2f
                if (contrast(Color.getHSBColor(hue, middle, 1f), background) >= MIN_COVER_CONTRAST)
                    low = middle else high = middle
            }
            return Color.getHSBColor(hue, low, 1f)
        }

        private fun composite(color: Color, opacity: Int, desktop: Int): Color {
            val alpha = opacity.coerceIn(0, 100) / 100.0
            fun channel(value: Int) = (value * alpha + desktop * (1 - alpha)).roundToInt()
            return Color(channel(color.red), channel(color.green), channel(color.blue))
        }

        private fun contrast(first: Color, second: Color): Double {
            val a = luminance(first)
            val b = luminance(second)
            return (maxOf(a, b) + .05) / (minOf(a, b) + .05)
        }

        private fun luminance(color: Color): Double {
            fun linear(channel: Int): Double {
                val value = channel / 255.0
                return if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
            }
            return .2126 * linear(color.red) + .7152 * linear(color.green) + .0722 * linear(color.blue)
        }
    }
}
