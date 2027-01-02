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

    override fun equals(other: Any?): Boolean = this === other || (other is IslandGpuFrame &&
        width == other.width && height == other.height && content == other.content &&
        controlIsland == other.controlIsland && settings == other.settings && snapshot == other.snapshot &&
        lyrics == other.lyrics && bands.contentEquals(other.bands) && transition == other.transition &&
        progressMode == other.progressMode && progressOpacity == other.progressOpacity &&
        info == other.info && infoText == other.infoText && controls == other.controls &&
        progress == other.progress && progressBounds == other.progressBounds &&
        queue == other.queue && nativeBlur == other.nativeBlur)

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + content.hashCode()
        result = 31 * result + (controlIsland?.hashCode() ?: 0)
        result = 31 * result + settings.hashCode()
        result = 31 * result + snapshot.hashCode()
        result = 31 * result + lyrics.hashCode()
        result = 31 * result + bands.contentHashCode()
        result = 31 * result + transition.hashCode()
        result = 31 * result + progressMode.hashCode()
        result = 31 * result + progressOpacity.hashCode()
        result = 31 * result + (info?.hashCode() ?: 0)
        result = 31 * result + (infoText?.hashCode() ?: 0)
        result = 31 * result + controls.hashCode()
        result = 31 * result + (progress?.hashCode() ?: 0)
        result = 31 * result + (progressBounds?.hashCode() ?: 0)
        result = 31 * result + (queue?.hashCode() ?: 0)
        result = 31 * result + nativeBlur.hashCode()
        return result
    }
}
