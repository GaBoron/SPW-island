// SPDX-License-Identifier: GPL-3.0-only
// Visual adaptation of Dynamic Lyrics Island by Lyricify / WXRIW. See THIRD_PARTY_NOTICES.md.
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import java.awt.*
import javax.swing.*
import io.github.gaboron.spwisland.longtone.LongToneAnalysis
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
    private val alphaMask = IslandAlphaMask()
    private val expandedContent = IslandExpandedContentTransition()
    private val backgroundProgress = IslandProgressTransition()
    private val volumeFeedback = IslandVolumeFeedback(actions::adjustVolume, actions::setVolume)
    private val lyricLayouts = IslandLyricsLayout.Cache()
    private val longTones = LongToneAnalysis()
    private val lyricsPreparation = IslandLyricsPreparation(lyricLayouts, longTones, report)
    private var measuredSnapshot: PlaybackSnapshot? = null
    private var measuredSettings: IslandSettings? = null
    private var measuredLayout: IslandLyricsLayout? = null
    private val infoFont = SystemUiFont.derive(Font.PLAIN, 12f)
    private var infoTrack: Track? = null
    private var infoLabel = IslandLyricsPreparation.trackLabel(null)
    private var infoShape: ShapedText? = null
    private var previousFrame: IslandHoverGeometry.Frame? = null
    internal var controlIsland: ControlIsland? = null
    internal val mainBounds get() = controlIsland?.main ?: Rectangle(0, 0, width, height)
    private val lyricGeometry get() = IslandContentGeometry.from(mainBounds, animatedWidth, animatedHeight,
        anchor, settings.notch, settings.cornerRoundness)

    internal fun frame(pose: IslandHoverMotion.Pose = IslandHoverMotion.Pose.SHOWN): IslandHoverGeometry.Frame {
        val main = mainBounds
        return IslandHoverGeometry.frame(main.width, main.height, settings.notch, settings.cornerRoundness,
            pose, previousFrame, controlIsland).also { previousFrame = it }
    }

    override fun contains(x: Int, y: Int) = super.contains(x, y) && frame().shape.contains(x.toDouble(), y.toDouble())

    override fun paint(graphics: Graphics) = paintPresentation(graphics as Graphics2D, frame())

    internal fun paintPresentation(target: Graphics2D, frame: IslandHoverGeometry.Frame) {
        alphaMask.paint(target, this, frame,
            drawBackground = { paintBackground(it, frame) },
            drawContent = { paintContent(it, frame.lyrics) }
        )
    }
    internal var gpuDrawing = false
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
    internal val progressAnimating get() = backgroundProgress.animating || volumeFeedback.animating
    var animatedWidth = 280.0
    var animatedHeight = 58.0
    var transition = 1.0
    var outgoing: PlaybackSnapshot? = null
    val progress = PlaybackProgress(::seekPlayback, volumeFeedback).also { add(it) }
    private fun seekPlayback(positionMs: Long) {
        actions.seek(positionMs)
        // Publish the committed position before the gesture preview is removed.
        // Layout may run before the next timer tick, so update the panel snapshot too.
        snapshot = snapshot.copy(positionMs = positionMs)
        progress.update(snapshot)
    }
    private val bands = FloatArray(4)
    fun updateSpectrum(levels: FloatArray, dt: Double) {
        for (i in bands.indices) {
            val target = levels.getOrElse(i) { 0f }.coerceIn(0f, 1f)
            val speed = if (target > bands[i]) 28 else 9
            bands[i] += (target - bands[i]) * (1 - kotlin.math.exp(-dt * speed)).toFloat()
        }
    }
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
        !settings.clickThrough && !settings.autoHideOnHover

    private fun control(label: String, glyph: Icon, clicked: () -> Unit) = JButton(glyph).apply {
        toolTipText = label; accessibleContext.accessibleName = label
        isFocusable = false; isContentAreaFilled = false; isBorderPainted = false
        margin = Insets(0, 0, 0, 0)
        foreground = settings.islandTheme.button
        font = SystemUiFont.derive(Font.PLAIN, 16f)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener { if (controlsInteractive) clicked() }
        this@IslandPanel.add(this)
    }
    fun desiredSize(availableWidth: Int): Dimension = lyricsLayout().size(minOf(settings.maxWidth, availableWidth))
    internal val reservedContentHeight: Int
        get() = maxOf(lyricsLayout().preferredHeight, lyricsPreparation.preparedHeight) +
            ControlIsland.EXTENT

    internal fun prepareLyrics(lines: List<LyricLine>) {
        measuredLayout = lyricLayouts.forSnapshot(snapshot, settings, lines)
        measuredSnapshot = snapshot; measuredSettings = settings
        lyricsPreparation.update(snapshot, settings)
    }

    internal fun prepareBuffers(scale: java.awt.geom.AffineTransform) {
        if (gpuDrawing) return
        alphaMask.prepare(this, scale)
        if (settings.performance.animateLayout) expandedContent.prepare(scale)
    }

    internal fun releaseBuffers() { alphaMask.release(); expandedContent.release() }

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
            IslandGpuFrame.Control(it.bounds, it.icon as PlaybackIcon, it.foreground.rgb,
                it.model.isPressed && it.model.isArmed)
        } else emptyList()
        val info = if (controls.isNotEmpty()) trackInfo() else null
        return IslandGpuFrame(width, height, lyricGeometry, controlIsland, settings, snapshot,
            outgoing, lyricsLayout(), outgoing?.takeIf { animation < 1.0 }?.let { lyricLayouts.forSnapshot(it, settings) },
            longTones, bands, animation, backgroundProgress.mode, backgroundProgress.opacity,
            info, if (info != null) infoLabel else null, controls,
            if (controls.isNotEmpty()) progress.presentation() else null,
            if (controls.isNotEmpty()) progress.bounds else null, queue.content(controlIsland?.queue, settings.islandTheme), nativeBlur)
    }

    private fun trackInfo(): ShapedText {
        if (infoTrack != snapshot.track) {
            infoTrack = snapshot.track; infoLabel = IslandLyricsPreparation.trackLabel(infoTrack); infoShape = null
        }
        return infoShape ?: LyricTypography.shape(infoLabel, infoFont).also { infoShape = it }
    }

    internal fun updateProgressTransition(dt: Double) {
        volumeFeedback.update(volumeInteractive(), dt, !settings.performance.animateLayout)
        val valid = settings.performance.renderBackgroundProgress && snapshot.track != null &&
            snapshot.metadata.durationMs > 0 && snapshot.status != PlaybackStatus.IDLE
        backgroundProgress.update(valid && hoverSettled && !controlsAnimating && !expanded && controlIsland == null,
            settings.backgroundProgress, dt, !settings.performance.animateLayout)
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
        progress.foreground = palette.lyric
        progress.background = theme.track
        val buttonWidth = minOf(44, (area.width - 12) / playbackControls.size).coerceAtLeast(1)
        val buttonGap = ((area.width - 12 - buttonWidth * playbackControls.size) /
            (playbackControls.size - 1)).coerceIn(0, 8)
        val controlsWidth = playbackControls.size * buttonWidth + (playbackControls.size - 1) * buttonGap
        val controlsLeft = area.x + (area.width - controlsWidth) / 2
        playbackControls.forEachIndexed { index, button ->
            button.foreground = when {
                button === queueButton && queue.open -> theme.activeButton
                button === mode && snapshot.playbackMode == null -> theme.disabledButton
                else -> theme.button
            }
            button.setBounds(controlsLeft + index * (buttonWidth + buttonGap),
                island.buttonTop, buttonWidth, ControlIsland.BUTTON_HEIGHT)
        }
        play.icon = if (snapshot.playing) PlaybackIcon.PAUSE else PlaybackIcon.PLAY
        if (queueButton.isVisible) {
            val label = if (queue.open) "收起播放队列" else "播放队列"
            if (queueButton.toolTipText != label) {
                queueButton.toolTipText = label
                queueButton.accessibleContext.accessibleName = label
            }
        }
        val tooltip = if (snapshot.playing) "暂停" else "播放"
        if (play.toolTipText != tooltip) play.toolTipText = tooltip
        mode.icon = PlaybackIcon.forMode(snapshot.playbackMode)
        mode.isEnabled = snapshot.playbackMode != null
        val modeTip = snapshot.playbackMode?.let { "${it.label}；点击切换为${it.next().label}" }
            ?: "当前来源不支持切换播放模式"
        if (mode.toolTipText != modeTip) {
            mode.toolTipText = modeTip
            mode.accessibleContext.accessibleName = modeTip
        }
    }
    private fun paintBackground(g: Graphics2D, frame: IslandHoverGeometry.Frame) {
        val palette = IslandPalette.from(settings, snapshot.metadata.coverRgb)
        val background = palette.background
        g.color = Color(background.red, background.green, background.blue, settings.opacity * 255 / 100)
        g.fill(frame.shape)
        if (backgroundProgress.opacity > 0) {
            val main = mainBounds
            g.translate(main.x, main.y)
            IslandBackgroundProgress.draw(g, IslandGeometry.silhouette(main.width, main.height, settings.notch,
                settings.cornerRoundness), main.width, main.height, snapshot, settings, palette,
                backgroundProgress.mode, backgroundProgress.opacity)
            g.translate(-main.x, -main.y)
        }
        g.color = palette.theme.border
        g.draw(frame.shape)
    }

    private fun paintContent(graphics: Graphics2D, lyricsShape: Shape) {
        val g = graphics.create() as Graphics2D
        try {
            val palette = IslandPalette.from(settings, snapshot.metadata.coverRgb)
            val (contentX, contentY, contentWidth, lyricAreaHeight) = lyricGeometry
            g.clip(lyricsShape)
            g.translate(contentX.toDouble(), contentY.toDouble())
            val lyricLayout = lyricsLayout()
            val lyricAreaTop = 0f
            val animation = if (settings.performance.animateLayout) transition else 1.0
            val layout = IslandContentLayout.from(
                lyricLayout.blocks.first().mainLineHeight, settings.sideContent.showsSides
            )
            IslandLeadingContent.draw(g, settings.sideContent, snapshot.metadata.cover,
                bands, layout.leadingCenterX, lyricAreaTop + lyricAreaHeight / 2f,
                layout.leadingSize, palette.spectrum)
            val lyrics = g.create() as Graphics2D
            try {
                lyrics.translate(0.0, lyricAreaTop.toDouble())
                val previousLayout = outgoing?.takeIf { animation < 1.0 }
                    ?.let { lyricLayouts.forSnapshot(it, settings) }
                IslandLyricsPainter.draw(lyrics, snapshot, outgoing, settings, contentWidth,
                    lyricAreaHeight, animation, layout.textInset, lyricLayout, previousLayout, longTones)
            } finally { lyrics.dispose() }
            IslandTrailingContent.draw(g, settings.sideContent, snapshot, bands,
                layout.statusCenterX(contentWidth), lyricAreaTop + lyricAreaHeight / 2f,
                layout.leadingSize, palette, settings.performance.animateLayout)
        } finally { g.dispose() }
        val controls = controlIsland ?: return
        expandedContent.paint(graphics, controls) { layer ->
            val shaped = trackInfo()
            LyricPainter.draw(layer, infoLabel, emptyList(), 0, controls.infoX, controls.infoBaseline,
                controls.infoWidth, infoFont, false, settings.islandTheme.info, fallbackFont = infoFont, shapedText = shaped)
            super.paintChildren(layer)
        }
        controls.queue?.let { queue.content(it, settings.islandTheme)?.paint(graphics, it) }
    }

    override fun close() { cancelInteractions(); lyricsPreparation.close(); longTones.clear(); releaseBuffers() }
}
