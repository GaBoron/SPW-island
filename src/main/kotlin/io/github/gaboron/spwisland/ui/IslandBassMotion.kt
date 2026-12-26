// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Insets
import java.awt.Rectangle
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** One short, damped oscillation per low-band attack. The desktop frame clock owns this state. */
internal class IslandBassMotion {
    private var baseline = 0.0
    private var previous = 0.0
    private var age = DURATION
    private var strength = 0.0

    fun reset() {
        baseline = 0.0
        previous = 0.0
        age = DURATION
    }

    fun update(bass: Float, dt: Double): Int {
        val energy = bass.toDouble()
        age += dt
        // The first normalized band spans 40–250 Hz. Require a fresh rise as well as
        // contrast against the recent level so a sustained bass note cannot retrigger.
        val rise = energy - baseline * 1.2
        if (age >= .13 && energy - previous > .06 && rise > .12) {
            strength = (rise / .48).coerceAtMost(1.0)
            age = 0.0
        }
        previous = energy
        baseline += (energy - baseline) * (1 - exp(-dt / .20))
        if (age >= DURATION) return 0
        val phase = age / DURATION
        return (MARGIN * strength * (1 - phase) * sin(3 * PI * phase)).roundToInt()
    }

    companion object {
        const val MARGIN = 4
        private const val DURATION = .20

        fun reserve(padding: Insets, notch: Boolean) {
            if (notch) {
                padding.left += MARGIN
                padding.right += MARGIN
            } else {
                padding.top += MARGIN
                padding.bottom += MARGIN
            }
        }

        fun shift(bounds: Rectangle, screen: Rectangle, notch: Boolean, offset: Int) {
            if (notch) {
                bounds.x = (bounds.x + offset).coerceIn(screen.x, screen.x + screen.width - bounds.width)
            } else {
                bounds.y = (bounds.y + offset).coerceIn(screen.y, screen.y + screen.height - bounds.height)
            }
        }

        /** Keep the resting anchor clear of the edge. A notch must stay flush against the top. */
        fun workArea(screen: Rectangle, notch: Boolean, width: Int, height: Int): Rectangle =
            Rectangle(screen).apply {
                val room = if (notch) screen.width - width else screen.height - height
                val inset = (room / 2).coerceIn(0, MARGIN)
                if (notch) grow(-inset, 0) else grow(0, -inset)
            }
    }
}
