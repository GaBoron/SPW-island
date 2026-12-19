// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import java.nio.DoubleBuffer
import java.nio.LongBuffer

/** Required per plugin class loader. The DLL is also used by WindowsFrameQueue. */
internal object WindowsEngine {
    init {
        System.load(WindowsNativeResources.extract("/native/spw-island-engine.dll").toString())
    }

    fun ensureLoaded() = Unit

    external fun fontFile(family: String, weight: Int): String?
    external fun processThrottled(): Boolean
    external fun enterFramePower(): Long
    external fun restoreFramePower(previous: Long)

    external fun sampleMotion(input: LongBuffer, words: Int, time: Long, poses: DoubleBuffer): Int
    external fun lineProgress(transition: Double): Double
    external fun transition(state: DoubleBuffer, show: Boolean, dt: Double, instant: Boolean,
                            travel: Double, overshoot: Double, settle: Double): Boolean
}
