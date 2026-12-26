// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Insets
import java.awt.Rectangle
import kotlin.math.exp

/** Follow the live low band directly, with a faster attack than release. */
internal class IslandBassMotion {
    private var expansion = 0.0

    fun reset() {
        expansion = 0.0
    }

    fun update(bass: Float, dt: Double): Double {
        // Normalized 40–250 Hz energy. Previous beats never change the threshold or gain.
        val strength = ((bass - THRESHOLD) / (FULL_BASS - THRESHOLD)).coerceIn(0f, 1f)
        val target = MARGIN * strength.toDouble()
        val response = if (target > expansion) .016 else .035
        expansion += (target - expansion) * (1 - exp(-dt / response))
        if (target == 0.0 && expansion < .04) expansion = 0.0
        return expansion
    }

    companion object {
        const val MARGIN = 6
        private const val THRESHOLD = .22f
        private const val FULL_BASS = .55f

        fun reserve(padding: Insets, notch: Boolean) {
            padding.left += MARGIN
            padding.right += MARGIN
            if (!notch) padding.top += MARGIN
            padding.bottom += MARGIN
        }

        /** Limit expansion on small displays without shrinking the lyric layout. */
        fun margin(screen: Rectangle, notch: Boolean, width: Int, height: Int): Int =
            minOf((screen.width - width) / 2, (screen.height - height) / (if (notch) 1 else 2))
                .coerceIn(0, MARGIN)

        fun workArea(screen: Rectangle, notch: Boolean, margin: Int): Rectangle =
            Rectangle(screen).apply {
                grow(-margin, if (notch) 0 else -margin)
                if (notch) height -= margin
            }
    }
}
