// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.SpectrumMode
import io.github.gaboron.spwisland.core.performance

/** EDT only. Hidden windows still tick, so brief interruptions need no separate timer. */
internal class WindowSpectrumCapture(private val setEnabled: (Boolean) -> Unit) {
    private var running = false
    private var idleSinceNs: Long? = null

    fun update(settings: IslandSettings, playing: Boolean, pose: IslandHoverMotion.Pose, nowNs: Long) {
        if (!settings.enabled || !settings.sideContent.showsSpectrum ||
            settings.performance.spectrumMode != SpectrumMode.LIVE) {
            stop()
            return
        }

        // Hover suppression can fully collapse the content without hiding the native peer.
        if (playing && pose.reveal > 0.0) {
            idleSinceNs = null
            if (!running) {
                setEnabled(true)
                running = true
            }
        } else if (running) {
            val since = idleSinceNs
            if (since == null) idleSinceNs = nowNs
            else if (nowNs - since >= STOP_DELAY_NS) stop()
        }
    }

    fun stop() {
        idleSinceNs = null
        if (running) {
            setEnabled(false)
            running = false
        }
    }

    private companion object {
        // Avoid relaunching the process for a quick pointer crossing or track change.
        const val STOP_DELAY_NS = 500_000_000L
    }
}
