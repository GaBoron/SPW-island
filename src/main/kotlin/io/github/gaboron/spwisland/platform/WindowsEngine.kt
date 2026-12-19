// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import io.github.gaboron.spwisland.diagnostics.IslandLog
import java.nio.DoubleBuffer
import java.nio.LongBuffer

internal object WindowsEngine {
    val available: Boolean by lazy {
        if (System.getProperty("spw.island.nativeEngine") == "false") return@lazy false
        IslandLog.attempt("engine", "load.failed") {
            System.load(WindowsNativeResources.extract("/native/spw-island-engine.dll").toString())
        }.isSuccess
    }

    external fun sampleMotion(input: LongBuffer, words: Int, time: Long, poses: DoubleBuffer): Int
}
