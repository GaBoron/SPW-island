// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland

import io.github.gaboron.spwisland.core.PlaybackRateRegression
import io.github.gaboron.spwisland.core.checkActiveLyrics
import io.github.gaboron.spwisland.platform.checkDesktopCropRequests
import io.github.gaboron.spwisland.ui.checkHoverIdle
import io.github.gaboron.spwisland.ui.checkLyricPreparation
import io.github.gaboron.spwisland.ui.checkWindowSpectrumCapture
import io.github.gaboron.spwisland.ui.gpu.checkLineContrast

object RegressionChecks {
    @JvmStatic fun main(args: Array<String>) {
        PlaybackRateRegression.main(args)
        checkActiveLyrics()
        checkDesktopCropRequests()
        checkLyricPreparation()
        checkWindowSpectrumCapture()
        checkHoverIdle()
        checkLineContrast()
    }
}
