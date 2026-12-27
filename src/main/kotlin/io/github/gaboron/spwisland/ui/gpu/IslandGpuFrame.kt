// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.ui.*
import java.awt.Rectangle

/**
 * Synchronous frame input for a single [IslandGpuScene.paint] call.
 * Borrowed mutable fields (`bands`, `controls`, `progressBounds`, `queue`) are valid only until `paint` returns
 * and must never be sent to another thread. Controls and queue are supplied only by the desktop overlay.
 */
internal data class IslandGpuFrame(
    val width: Int, val height: Int, val content: IslandContentGeometry, val controlIsland: ControlIsland?,
    val settings: IslandSettings, val snapshot: PlaybackSnapshot,
    val lyrics: IslandLyricsLayout,
    val bands: FloatArray, val transition: Double,
    val progressMode: BackgroundProgressMode, val progressOpacity: Double,
    val info: ShapedText?, val infoText: String?, val controls: List<Control>, val progress: PlaybackProgress.Presentation?,
    val progressBounds: Rectangle?, val queue: QueueContent?, val nativeBlur: Boolean
) {
    data class Control(val bounds: Rectangle, val icon: PlaybackIcon, val color: Int, val pressed: Boolean)
}
