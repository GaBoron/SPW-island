// SPDX-License-Identifier: GPL-3.0-only
// Visual adaptation of Dynamic Lyrics Island by Lyricify / WXRIW. See THIRD_PARTY_NOTICES.md.
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import java.awt.*
import javax.swing.*
import kotlin.math.roundToInt
import io.github.gaboron.spwisland.longtone.LongToneAnalysis
import io.github.gaboron.spwisland.ui.gpu.IslandGpuFrame

interface PlaybackActions {
    fun previous(); fun toggle(); fun next(); fun seek(positionMs: Long) {}
    fun cyclePlaybackMode() {}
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
    override fun paint(graphics: Graphics) = paintPresentation(graphics as Graphics2D,
        IslandHoverGeometry.frame(width, height, settings.notch, settings.cornerRoundness,
            IslandHoverMotion.Pose.SHOWN))

    internal fun paintPresentation(target: Graphics2D, frame: IslandHoverGeometry.Frame) {
        alphaMask.paint(target, this, frame,
            drawBackground = { paintBackground(it, frame.shape) },
            drawContent = ::paintContent
        )
    }
    internal var gpuDrawing = false
    internal var compositorGlass = false
    var settings = IslandSettings()
    var anchor = IslandAnchor.TOP_CENTER
    var snapshot = PlaybackSnapshot(null, null, 0, false, PlaybackStatus.IDLE)
    var expanded = false
        set(value) {
            if (field && !value) volumeFeedback.dismiss()
            field = value
        }
    var expansion: Double? = null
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
    private val playbackControls = listOf(previous, play, next, mode)

    init {
        isOpaque = false; getAccessibleContext().accessibleName = ApplicationIdentity.NAME
        addMouseWheelListener { event ->
            val point = SwingUtilities.convertPoint(event.component, event.point, this)
            if (volumeInteractive() && !progress.dragging &&
                IslandGeometry.silhouette(width, height, settings.notch, settings.cornerRoundness).contains(point) &&
                volumeFeedback.scroll(event.preciseWheelRotation)) event.consume()
        }
    }

    private fun volumeInteractive(): Boolean {
        val reveal = expansion ?: if (expanded) 1.0 else 0.0
        return settings.enabled && settings.scrollVolume && !settings.clickThrough && !settings.autoHideOnHover &&
            expanded && hoverSettled && IslandExpandedContentTransition.visible(reveal)
    }
    private fun control(label: String, glyph: Icon, clicked: () -> Unit) = JButton(glyph).apply {
        toolTipText = label; accessibleContext.accessibleName = label
        isFocusable = false; isContentAreaFilled = false; isBorderPainted = false
        margin = Insets(0, 0, 0, 0)
        foreground = Color(223, 228, 237); font = SystemUiFont.derive(Font.PLAIN, 16f)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener {
            val reveal = expansion ?: if (expanded) 1.0 else 0.0
            if (hoverSettled && IslandExpandedContentTransition.visible(reveal)) clicked()
        }
        this@IslandPanel.add(this)
    }
    fun desiredSize(availableWidth: Int, expanded: Boolean = this.expanded): Dimension {
        return lyricsLayout().size(
            minOf(settings.maxWidth, availableWidth), expanded)
    }
    fun collapsedHeight(availableWidth: Int): Int =
        lyricsLayout().size(
            minOf(settings.maxWidth, availableWidth), false).height
    internal val reservedContentHeight: Int
        get() = maxOf(lyricsLayout().preferredHeight, lyricsPreparation.preparedHeight) +
            kotlin.math.ceil(IslandTextBlock.EXPANDED_HEIGHT * (1.0 + IslandExpandedMotion.OPEN_OVERSHOOT)).toInt() + 2

    internal fun prepareLyrics(lines: List<LyricLine>) {
        measuredLayout = lyricLayouts.forSnapshot(snapshot, settings, lines)
        measuredSnapshot = snapshot; measuredSettings = settings
        lyricsPreparation.update(snapshot, settings)
    }

    internal fun prepareBuffers(scale: java.awt.geom.AffineTransform) {
        if (gpuDrawing) return
        alphaMask.prepare(this, scale)
        expandedContent.prepare(maxOf(width, (parent as? IslandSurface)?.renderCapacity?.width ?: 0), scale)
    }

    internal fun releaseBuffers() { alphaMask.release(); expandedContent.release() }

    internal fun cancelInteractions() { progress.cancelGesture(); volumeFeedback.reset() }

    internal fun gpuFrame(): IslandGpuFrame {
        val reveal = expansion ?: if (expanded) 1.0 else 0.0
        val animation = if (settings.performance.animateLayout) transition else 1.0
        val controls = if (reveal > .08) playbackControls.map {
            IslandGpuFrame.Control(it.bounds, it.icon as PlaybackIcon, it.foreground.rgb,
                it.model.isPressed && it.model.isArmed)
        } else emptyList()
        val info = if (controls.isNotEmpty()) trackInfo() else null
        return IslandGpuFrame(width, height, animatedWidth, animatedHeight, anchor, settings, snapshot,
            outgoing, lyricsLayout(), outgoing?.takeIf { animation < 1.0 }?.let { lyricLayouts.forSnapshot(it, settings) },
            longTones, bands, reveal, animation, backgroundProgress.mode, backgroundProgress.opacity,
            info, if (info != null) infoLabel else null, controls,
            if (controls.isNotEmpty()) progress.presentation() else null,
            if (controls.isNotEmpty()) progress.bounds else null, compositorGlass)
    }

    private fun trackInfo(): ShapedText {
        if (infoTrack != snapshot.track) {
            infoTrack = snapshot.track; infoLabel = IslandLyricsPreparation.trackLabel(infoTrack); infoShape = null
        }
        return infoShape ?: LyricTypography.shape(infoLabel, infoFont).also { infoShape = it }
    }

    internal fun updateProgressTransition(dt: Double) {
        volumeFeedback.update(volumeInteractive(), dt, !settings.performance.animateLayout)
        val reveal = expansion ?: if (expanded) 1.0 else 0.0
        val valid = settings.performance.renderBackgroundProgress && snapshot.track != null &&
            snapshot.metadata.durationMs > 0 && snapshot.status != PlaybackStatus.IDLE
        backgroundProgress.update(valid && hoverSettled && !controlsAnimating && !expanded && reveal == 0.0,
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
        val reveal = expansion ?: if (expanded) 1.0 else 0.0
        progress.presentationInteractive = hoverSettled && IslandExpandedContentTransition.visible(reveal)
        progress.update(snapshot)
        val lyricAreaBottom = (height - reveal * IslandTextBlock.EXPANDED_HEIGHT).roundToInt()
        progress.setBounds((width - PlaybackProgress.FIXED_WIDTH) / 2,
            lyricAreaBottom + 60, PlaybackProgress.FIXED_WIDTH, 28)
        progress.foreground = IslandPalette.from(settings, snapshot.metadata.coverRgb).lyric
        val buttonWidth = 50
        val buttonGap = 6
        val controlsWidth = playbackControls.size * buttonWidth + (playbackControls.size - 1) * buttonGap
        val controlsLeft = (width - controlsWidth) / 2
        playbackControls.forEachIndexed { index, button ->
            button.setBounds(controlsLeft + index * (buttonWidth + buttonGap),
                lyricAreaBottom + 26, buttonWidth, 30)
        }
        play.icon = if (snapshot.playing) PlaybackIcon.PAUSE else PlaybackIcon.PLAY
        val tooltip = if (snapshot.playing) "暂停" else "播放"
        if (play.toolTipText != tooltip) play.toolTipText = tooltip
        mode.icon = PlaybackIcon.forMode(snapshot.playbackMode)
        mode.isEnabled = snapshot.playbackMode != null
        mode.foreground = if (mode.isEnabled) Color(223, 228, 237) else Color(110, 118, 132)
        val modeTip = snapshot.playbackMode?.let { "${it.label}；点击切换为${it.next().label}" }
            ?: "当前来源不支持切换播放模式"
        if (mode.toolTipText != modeTip) {
            mode.toolTipText = modeTip
            mode.accessibleContext.accessibleName = modeTip
        }
    }
    private fun paintBackground(g: Graphics2D, shape: Shape) {
        val materialSettings = if (compositorGlass) settings.copy(opacity = maxOf(1, settings.opacity / 2)) else settings
        val palette = IslandPalette.from(materialSettings, snapshot.metadata.coverRgb).let {
            if (compositorGlass) it.copy(background = Color.BLACK) else it
        }
        val background = palette.background
        g.color = Color(background.red, background.green, background.blue, materialSettings.opacity * 255 / 100)
        g.fill(shape)
        IslandBackgroundProgress.draw(g, shape, width, height, snapshot, materialSettings, palette,
            backgroundProgress.mode, backgroundProgress.opacity)
        g.color = Color(255, 255, 255, 19); g.draw(shape)
    }

    private fun paintContent(graphics: Graphics2D) {
        val g = graphics.create() as Graphics2D
        try {
            val shape = IslandGeometry.silhouette(width, height, settings.notch, settings.cornerRoundness)
            val palette = IslandPalette.from(settings, snapshot.metadata.coverRgb).let {
                if (compositorGlass) it.copy(lyricOutline = true) else it
            }
            val reveal = expansion ?: if (expanded) 1.0 else 0.0
            val (contentX, contentY, contentWidth, lyricAreaHeight) = IslandContentGeometry.from(
                width, height, animatedWidth, animatedHeight, anchor, settings.notch, settings.cornerRoundness, reveal)
            g.clip(shape)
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
                layout.leadingSize, palette.spectrum, settings.performance.animateLayout)
            expandedContent.paint(graphics, width, contentY + lyricAreaHeight - 2.0, reveal) { layer ->
                val info = layer.create() as Graphics2D
                try {
                    info.translate(contentX.toDouble(), contentY.toDouble())
                    val shaped = trackInfo()
                    LyricPainter.draw(info, infoLabel, emptyList(), 0, layout.infoInset,
                        lyricAreaHeight + 17f,
                        contentWidth - layout.infoInset * 2,
                        infoFont, false, Color(147, 156, 174), fallbackFont = infoFont, shapedText = shaped)
                } finally { info.dispose() }
                super.paintChildren(layer)
            }
        } finally { g.dispose() }
    }

    override fun close() { volumeFeedback.reset(); lyricsPreparation.close(); longTones.clear(); releaseBuffers() }
}
