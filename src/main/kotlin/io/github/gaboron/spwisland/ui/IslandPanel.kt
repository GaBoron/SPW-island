// SPDX-License-Identifier: GPL-3.0-only
// Visual adaptation of Dynamic Lyrics Island by Lyricify / WXRIW. See THIRD_PARTY_NOTICES.md.
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import java.awt.*
import javax.swing.*
import io.github.gaboron.spwisland.ui.gpu.IslandGpuFrame

interface PlaybackActions {
    fun previous(); fun toggle(); fun next(); fun seek(positionMs: Long) {}
    fun cyclePlaybackMode() {}
    fun showQueue(visible: Boolean) {}
    fun queueSnapshot(): PlaybackQueue? = null
    fun playQueueEntry(id: String) {}
    fun adjustVolume(delta: Double, completed: (Double?) -> Unit) { completed(null) }
    fun setVolume(value: Double, completed: (Double?) -> Unit) { completed(null) }
}

class IslandPanel(private val actions: PlaybackActions, report: (Throwable) -> Unit = {}) : JPanel(null), AutoCloseable {
    internal val presentation = PlaybackPresentation()
    private val volumeFeedback = IslandVolumeFeedback(actions::adjustVolume, actions::setVolume)
    private val lyricLayouts = IslandLyricsLayout.Cache()
    private val lyricsPreparation = IslandLyricsPreparation(lyricLayouts, report)
    private var measuredSnapshot: PlaybackSnapshot? = null
    private var measuredSettings: IslandSettings? = null
    private var measuredLayout: IslandLyricsLayout? = null
    private val infoFont = SystemUiFont.derive(Font.PLAIN, 12f)
    private var infoTrack: Track? = null
    private var infoLabel = IslandLyricsPreparation.trackLabel(null)
    private var infoShape: ShapedText? = null
    private var previousFrame: IslandHoverGeometry.Frame? = null
    private var controlsVisible = false
    internal var controlIsland: ControlIsland? = null
    private var rim = 0
    private var outlineInset = 0.0
    private val topRim get() = if (settings.notch) 0 else rim

    // Swing needs integer bounds for input. Leave the fractional part to the Skia contour.
    internal fun place(resting: Rectangle, pulse: Double) {
        rim = kotlin.math.ceil(pulse).toInt()
        outlineInset = rim - pulse
        setBounds(resting.x - rim, resting.y - topRim, resting.width + 2 * rim, resting.height + topRim + rim)
    }

    internal val mainBounds get() = controlIsland?.main ?: Rectangle(rim, topRim, width - 2 * rim, height - topRim - rim)
    private val lyricGeometry get() = IslandContentGeometry.from(mainBounds, animatedWidth, animatedHeight,
        anchor, settings.notch, settings.cornerRoundness)

    internal fun frame(pose: IslandHoverMotion.Pose = IslandHoverMotion.Pose.SHOWN,
                       cache: Boolean = true): IslandHoverGeometry.Frame {
        val main = controlIsland?.main
        val next = IslandHoverGeometry.frame(main?.width ?: width, main?.height ?: height, settings.notch,
            settings.cornerRoundness, pose, previousFrame, controlIsland, outlineInset)
        if (cache) previousFrame = next
        return next
    }

    override fun contains(x: Int, y: Int): Boolean {
        if (!super.contains(x, y)) return false
        val keepAnimated = previousFrame?.maskKey?.reveal?.let { it != 1.0 } == true
        return frame(IslandHoverMotion.Pose.SHOWN, cache = !keepAnimated).shape.contains(x.toDouble(), y.toDouble())
    }

    var settings = IslandSettings()
    var anchor = IslandAnchor.TOP_CENTER
    var snapshot = PlaybackSnapshot(null, null, 0, false, PlaybackStatus.IDLE)
    var expanded = false
        set(value) {
            if (field && !value) volumeFeedback.dismiss()
            field = value
        }
    internal var controlsAnimating = false
    internal var hoverSettled = true
    internal val progressAnimating get() = presentation.progressAnimating || volumeFeedback.animating
    var animatedWidth = 280.0
    var animatedHeight = 58.0
    val transition get() = presentation.transition
    val progress = PlaybackProgress(::seekPlayback, volumeFeedback).also { add(it) }
    private fun seekPlayback(positionMs: Long) {
        actions.seek(positionMs)
        // Publish the committed position before the gesture preview is removed.
        // Layout may run before the next timer tick, so update the panel snapshot too.
        snapshot = snapshot.copy(positionMs = positionMs)
        progress.update(snapshot)
    }
    fun updateSpectrum(levels: FloatArray, dt: Double) = presentation.smoothBands(levels, dt)
    private val previous = control("上一首", PlaybackIcon.PREVIOUS) { actions.previous() }
    private val play = control("播放或暂停", PlaybackIcon.PLAY) { actions.toggle() }
    private val next = control("下一首", PlaybackIcon.NEXT) { actions.next() }
    private val mode = control("播放模式", PlaybackIcon.SEQUENTIAL) { actions.cyclePlaybackMode() }
    internal val queue = QueuePanel(actions).also { add(it) }
    internal val draggingControl get() = progress.dragging || queue.dragging
    private val queueButton = control("播放队列", PlaybackIcon.QUEUE) { queue.toggle() }
    private val basicControls = listOf(previous, play, next, mode)
    private val queueControls = listOf(mode, previous, play, next, queueButton)
    private val playbackControls get() = if (settings.controlPlaybackQueue) queueControls else basicControls

    init {
        isOpaque = false; getAccessibleContext().accessibleName = ApplicationIdentity.NAME
        addMouseWheelListener { event ->
            val point = SwingUtilities.convertPoint(event.component, event.point, this)
            val list = controlIsland?.queue
            if (list != null && point.x >= list.left && list.bounds.contains(point)) {
                queue.scroll(event.preciseWheelRotation)
                event.consume()
            } else if (volumeInteractive() && !draggingControl && contains(point) &&
                volumeFeedback.scroll(event.preciseWheelRotation)) event.consume()
        }
    }

    private val controlsInteractive get() = expanded && hoverSettled && (controlIsland?.contentScale ?: 0.0) >= .96

    private fun volumeInteractive() = controlsInteractive && settings.enabled && settings.scrollVolume &&
        !settings.effectiveClickThrough

    private class PlaybackButton(var glyph: PlaybackIcon) : JButton()

    private fun control(label: String, glyph: PlaybackIcon, clicked: () -> Unit) = PlaybackButton(glyph).apply {
        toolTipText = label; accessibleContext.accessibleName = label
        isFocusable = false; isContentAreaFilled = false; isBorderPainted = false
        margin = Insets(0, 0, 0, 0)
        foreground = settings.islandTheme.button
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener { if (controlsInteractive) clicked() }
        this@IslandPanel.add(this)
    }
    fun desiredSize(availableWidth: Int): Dimension = lyricsLayout().size(minOf(settings.maxWidth, availableWidth))
    internal val reservedContentHeight: Int
        get() = maxOf(lyricsLayout().preferredHeight, lyricsPreparation.preparedHeight) +
            ControlIsland.extent(settings.controlPlaybackQueue)

    internal fun prepareLyrics(lines: List<LyricLine>) {
        measuredLayout = lyricLayouts.forSnapshot(snapshot, settings, lines)
        measuredSnapshot = snapshot; measuredSettings = settings
        lyricsPreparation.update(snapshot, settings)
    }

    internal fun cancelInteractions() {
        progress.cancelGesture()
        volumeFeedback.reset()
        queue.dismiss()
    }

    internal fun updateQueue(dt: Double, instant: Boolean): Double =
        queue.update(expanded && settings.controlPlaybackQueue, dt, instant || !settings.controlPlaybackQueue)

    internal val queueAnimating get() = queue.animating

    internal fun gpuFrame(nativeBlur: Boolean = false): IslandGpuFrame {
        val animation = if (settings.performance.animateLayout) transition else 1.0
        val controls = if ((controlIsland?.opacity ?: 0f) > 0f) playbackControls.map {
            IslandGpuFrame.Control(it.bounds, it.glyph, it.foreground.rgb,
                it.model.isPressed && it.model.isArmed)
        } else emptyList()
        val palette = IslandPalette.from(settings, snapshot.metadata.coverRgb)
        val info = if (controls.isNotEmpty()) trackInfo() else null
        return IslandGpuFrame(width, height, lyricGeometry, controlIsland, settings, snapshot,
            lyricsLayout(),
            presentation.bands, animation, presentation.progressMode, presentation.progressOpacity,
            info, if (info != null) infoLabel else null, controls,
            if (controls.isNotEmpty()) progress.presentation() else null,
            if (controls.isNotEmpty()) progress.bounds else null, queue.content(controlIsland?.queue, palette), nativeBlur)
    }

    private fun trackInfo(): ShapedText {
        if (infoTrack != snapshot.track) {
            infoTrack = snapshot.track; infoLabel = IslandLyricsPreparation.trackLabel(infoTrack); infoShape = null
        }
        return infoShape ?: LyricTypography.shape(infoLabel, infoFont).also { infoShape = it }
    }

    internal fun updateProgressTransition(dt: Double) {
        volumeFeedback.update(volumeInteractive(), dt, !settings.performance.animateLayout)
        presentation.updateProgress(snapshot, settings,
            eligible = hoverSettled && !controlsAnimating && !expanded && controlIsland == null,
            dtSeconds = dt, instant = !settings.performance.animateLayout)
    }

    private fun lyricsLayout(): IslandLyricsLayout {
        if (measuredSnapshot !== snapshot || measuredSettings != settings) {
            measuredLayout = lyricLayouts.forSnapshot(snapshot, settings)
            measuredSnapshot = snapshot; measuredSettings = settings
        }
        return measuredLayout!!
    }
    override fun doLayout() {
        val island = controlIsland
        val visible = island != null && island.opacity > 0f
        if (!visible && !controlsVisible && !progress.dragging && !volumeFeedback.animating) {
            if (progress.isVisible) progress.isVisible = false
            return
        }
        controlsVisible = visible
        progress.isVisible = visible
        basicControls.forEach { it.isVisible = visible }
        queueButton.isVisible = visible && settings.controlPlaybackQueue
        queue.layoutQueue(island?.queue)
        progress.presentationInteractive = controlsInteractive
        progress.update(snapshot)
        if (island == null || !visible) return
        val area = island.bounds
        progress.setBounds(island.progressX, island.progressTop, island.progressWidth, 28)
        val palette = IslandPalette.from(settings, snapshot.metadata.coverRgb)
        val theme = palette.theme
        progress.foreground = palette.accent
        val buttonWidth = minOf(44, (area.width - 12) / playbackControls.size).coerceAtLeast(1)
        val buttonGap = ((area.width - 12 - buttonWidth * playbackControls.size) /
            (playbackControls.size - 1)).coerceIn(0, 8)
        val controlsWidth = playbackControls.size * buttonWidth + (playbackControls.size - 1) * buttonGap
        val controlsLeft = area.x + (area.width - controlsWidth) / 2
        playbackControls.forEachIndexed { index, button ->
            button.foreground = when {
                button === queueButton && queue.open -> palette.accent
                button === mode && snapshot.playbackMode == null -> theme.disabledButton
                else -> theme.button
            }
            button.setBounds(controlsLeft + index * (buttonWidth + buttonGap),
                island.buttonTop, buttonWidth, ControlIsland.BUTTON_HEIGHT)
        }
        play.glyph = if (snapshot.playing) PlaybackIcon.PAUSE else PlaybackIcon.PLAY
        if (queueButton.isVisible) {
            val label = if (queue.open) "收起播放队列" else "播放队列"
            if (queueButton.toolTipText != label) {
                queueButton.toolTipText = label
                queueButton.accessibleContext.accessibleName = label
            }
        }
        val tooltip = if (snapshot.playing) "暂停" else "播放"
        if (play.toolTipText != tooltip) play.toolTipText = tooltip
        mode.glyph = PlaybackIcon.forMode(snapshot.playbackMode)
        mode.isEnabled = snapshot.playbackMode != null
        val modeTip = snapshot.playbackMode?.let { "${it.label}；点击切换为${it.next().label}" }
            ?: "当前来源不支持切换播放模式"
        if (mode.toolTipText != modeTip) {
            mode.toolTipText = modeTip
            mode.accessibleContext.accessibleName = modeTip
        }
    }

    override fun close() {
        cancelInteractions()
        lyricsPreparation.close()
    }
}
