// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.platform.WindowsEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One independent transition per control. No native handle or callback survives an update. */
internal class IslandTransitionMotion(initialOpen: Boolean, private val openOvershoot: Double,
                                      private val timing: Timing = Timing()) {
    data class Timing(val open: Double = .44, val notchClose: Double = .38,
                      val pillClose: Double = .40, val settle: Double = .16)

    private val state = ByteBuffer.allocateDirect(9 * Double.SIZE_BYTES).order(ByteOrder.nativeOrder())
        .asDoubleBuffer().apply {
            if (initialOpen) {
                put(0, 1.0)
                put(1, 1.0)
            }
        }
    var animating = false
        private set

    fun update(show: Boolean, dt: Double, instant: Boolean, notch: Boolean): Double {
        val target = if (show) 1.0 else 0.0
        if (!animating && state[0] == target) return target
        val travel = if (show) timing.open else if (notch) timing.notchClose else timing.pillClose
        animating = WindowsEngine.transition(state, show, dt, instant, travel, openOvershoot, timing.settle)
        return state[0]
    }
}
