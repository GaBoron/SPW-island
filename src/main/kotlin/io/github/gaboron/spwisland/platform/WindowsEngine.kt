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

    external fun matchFont(text: String, weight: Int, byGlyph: Boolean, italic: Boolean): WindowsFont?
    external fun processThrottled(): Boolean
    external fun enterFramePower(): Long
    external fun restoreFramePower(previous: Long)

    external fun sampleMotion(input: LongBuffer, words: Int, time: Long, poses: DoubleBuffer): Int
    external fun stepLyricRow(state: DoubleBuffer, y: Double, scale: Double, seconds: Double)
    external fun transition(state: DoubleBuffer, show: Boolean, dt: Double, instant: Boolean,
                            travel: Double, overshoot: Double, settle: Double): Boolean
}

/** DirectWrite's face index identifies one entry in a .ttc collection. */
internal data class WindowsFont(val name: String, val file: String, val index: Int)
