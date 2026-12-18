// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

/** Settle the released drop with one rebound. Closing ends as soon as it rejoins the lyrics. */
internal class IslandExpandedMotion {
    private val motion = IslandTransitionMotion(false, OPEN_OVERSHOOT)
    val animating: Boolean get() = motion.animating

    fun update(expanded: Boolean, dt: Double, instant: Boolean, notch: Boolean): Double =
        motion.update(expanded, dt, instant, notch)

    companion object {
        const val OPEN_OVERSHOOT = .07
    }
}
