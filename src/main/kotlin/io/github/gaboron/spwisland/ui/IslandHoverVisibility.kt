// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Point
import java.awt.Shape

/** Combines requested visibility and stable hover suppression through one reversible reveal motion. */
internal class IslandHoverVisibility {
    private val motion = IslandHoverMotion()
    private var pose = IslandHoverMotion.Pose.SHOWN
    val animating: Boolean get() = motion.animating
    val hoverHidden: Boolean get() = pose.fullyHidden && entryRegion != null

    /** Keep testing the original screen-space contour even if the lyric changes under the pointer. */
    fun canIdle(enabled: Boolean, mouse: Point?): Boolean =
        enabled && hoverHidden && mouse != null && entryRegion?.contains(mouse) == true

    /** Retire a policy-hidden native window only after its last visible frame has collapsed. */
    fun shouldRender(show: Boolean, windowVisible: Boolean, animate: Boolean): Boolean =
        show || animate && windowVisible && (pose.reveal > 0.0 || animating)

    fun update(enabled: Boolean, mouse: Point?, region: Shape, dt: Double, instant: Boolean,
               notch: Boolean, show: Boolean = true): IslandHoverMotion.Pose =
        update(enabled, mouse, dt, instant, notch, show) { region }

    inline fun update(enabled: Boolean, mouse: Point?, dt: Double, instant: Boolean,
                      notch: Boolean, show: Boolean = true, region: () -> Shape): IslandHoverMotion.Pose {
        // Start the reveal with one transparent preparation frame. Time spent waiting for
        // the pointer must not advance the animation or affect an in-flight reversal.
        val motionDt = if (hoverHidden) 0.0 else dt
        // An unavailable/stale pointer must fail open, including after compositor restart.
        if (!enabled || mouse == null) entryRegion = null
        else {
            if (entryRegion?.contains(mouse) == false) entryRegion = null
            if (entryRegion == null) {
                val candidate = region()
                if (candidate.contains(mouse)) entryRegion = candidate
            }
        }
        return advancePose(show && (!enabled || entryRegion == null), motionDt, instant, notch)
    }

    @PublishedApi internal fun advancePose(show: Boolean, dt: Double, instant: Boolean, notch: Boolean): IslandHoverMotion.Pose {
        pose = motion.update(show, dt, instant, notch)
        return pose
    }

    @PublishedApi internal var entryRegion: Shape? = null
}
