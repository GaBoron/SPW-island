// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland

import io.github.gaboron.spwisland.core.PlaybackMode
import io.github.gaboron.spwisland.host.externalModes
import io.github.gaboron.spwisland.host.checkConfigWatch
import io.github.gaboron.spwisland.host.checkQueueSelection
import io.github.gaboron.spwisland.core.PlaybackRateRegression
import io.github.gaboron.spwisland.core.checkActiveLyrics
import io.github.gaboron.spwisland.core.checkLyricsTranslation
import io.github.gaboron.spwisland.platform.checkDesktopCropRequests
import io.github.gaboron.spwisland.platform.checkLocalTrackMetadata
import io.github.gaboron.spwisland.ui.checkClassicLight
import io.github.gaboron.spwisland.ui.checkControlIsland
import io.github.gaboron.spwisland.ui.checkFontPreview
import io.github.gaboron.spwisland.ui.checkFrameTiming
import io.github.gaboron.spwisland.ui.checkHoverIdle
import io.github.gaboron.spwisland.ui.checkLyricPreparation
import io.github.gaboron.spwisland.ui.checkWindowSpectrumCapture
import io.github.gaboron.spwisland.ui.gpu.checkGaussianBlur
import io.github.gaboron.spwisland.ui.gpu.checkArtworkFlow
import io.github.gaboron.spwisland.ui.gpu.checkLineContrast
import io.github.gaboron.spwisland.ui.gpu.checkNativeMotion
import io.github.gaboron.spwisland.ui.gpu.checkNativeMotionGpu

object RegressionChecks {
    @JvmStatic fun main(args: Array<String>) {
        if (args.contentEquals(arrayOf("--local-metadata"))) {
            checkLocalTrackMetadata()
            return
        }
        if (args.contentEquals(arrayOf("--lyrics-translation"))) {
            checkLyricsTranslation()
            return
        }
        if (args.firstOrNull() == "--lyrics-benchmark") {
            io.github.gaboron.spwisland.ui.gpu.LyricBenchmark.main(args.drop(1).toTypedArray())
            return
        }
        if (args.contentEquals(arrayOf("--engine-gpu"))) {
            checkNativeMotionGpu()
            return
        }
        if (args.contentEquals(arrayOf("--engine"))) {
            checkFrameTiming()
            checkNativeMotion()
            return
        }
        if (args.contentEquals(arrayOf("--flow-gpu"))) {
            checkArtworkFlow(gpu = true)
            return
        }
        if (args.contentEquals(arrayOf("--scene-benchmark"))) {
            io.github.gaboron.spwisland.ui.SceneReplayBenchmark.run()
            return
        }
        if (args.contentEquals(arrayOf("--windows-blur"))) {
            io.github.gaboron.spwisland.ui.gpu.checkWindowsBlur()
            return
        }
        if (args.contentEquals(arrayOf("--windows-overlay"))) {
            io.github.gaboron.spwisland.platform.checkWindowsOverlay()
            return
        }
        check(externalModes["unknown"] == null)
        check(externalModes.keys.toList() == listOf("sequential", "repeatAll", "repeatOne", "shuffle"))
        check(externalModes.values.toList() == PlaybackMode.entries)
        PlaybackRateRegression.main(args)
        checkActiveLyrics()
        checkLyricsTranslation()
        checkDesktopCropRequests()
        checkLocalTrackMetadata()
        checkLyricPreparation()
        checkWindowSpectrumCapture()
        checkFrameTiming()
        checkNativeMotion()
        checkHoverIdle()
        checkControlIsland()
        checkQueueSelection()
        checkConfigWatch()
        checkLineContrast()
        checkClassicLight()
        checkFontPreview()
        io.github.gaboron.spwisland.ui.checkPlaybackPresentation()
        io.github.gaboron.spwisland.ui.checkObs()
        io.github.gaboron.spwisland.ui.checkSceneReplay()
        io.github.gaboron.spwisland.ui.gpu.checkSkikoBindings()
        checkArtworkFlow()
        checkGaussianBlur()
    }
}
