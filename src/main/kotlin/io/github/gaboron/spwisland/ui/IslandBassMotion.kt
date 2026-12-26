// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Insets
import java.awt.Rectangle
import kotlin.math.exp

/** One outward pulse per low-band attack. The desktop frame clock owns this state. */
internal class IslandBassMotion {
    private var baseline = 0.0
    private var previous = 0.0
    private var age = DURATION
    private var peak = 0.0
    private var start = 0.0

    fun reset() {
        baseline = 0.0
        previous = 0.0
        age = DURATION
    }

    fun update(bass: Float, dt: Double): Double {
        val energy = bass.toDouble()
        age += dt
        // The first normalized band spans 40–250 Hz. Require a fresh rise as well as
        // contrast against the recent level so a sustained bass note cannot retrigger.
        val rise = energy - baseline * 1.2
        if (age >= .13 && energy - previous > .09 && rise > .18) {
            start = expansion()
            peak = maxOf(start, MARGIN * (rise / .45).coerceAtMost(1.0))
            age = 0.0
        }
        previous = energy
        baseline += (energy - baseline) * (1 - exp(-dt / .20))
        return expansion()
    }

    private fun expansion(): Double {
        if (age >= DURATION) return 0.0
        // Fast attack, longer release. Never contract below the resting outline.
        val t = if (age < ATTACK) age / ATTACK else (DURATION - age) / (DURATION - ATTACK)
        val base = if (age < ATTACK) start else 0.0
        return base + (peak - base) * t * t * (3 - 2 * t)
    }

    companion object {
        const val MARGIN = 6
        private const val ATTACK = .04
        private const val DURATION = .22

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
