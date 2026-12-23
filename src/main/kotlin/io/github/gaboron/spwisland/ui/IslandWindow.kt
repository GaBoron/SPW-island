// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.diagnostics.DiagnosticLatency
import io.github.gaboron.spwisland.telemetry.TelemetryError
import io.github.gaboron.spwisland.telemetry.TelemetryFeatures
import io.github.gaboron.spwisland.telemetry.TelemetryService

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.platform.WindowsOverlay
import io.github.gaboron.spwisland.platform.WindowsSystemUi
import java.awt.*
import java.awt.event.*
import javax.swing.*
import kotlin.math.abs
import kotlin.math.roundToInt
import io.github.gaboron.spwisland.ui.gpu.IslandGpuRenderer

private fun overlayGraphicsConfiguration(): GraphicsConfiguration {
    val device = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice
    return device.defaultConfiguration
}

/** Owns only window lifecycle, placement and presentation animation. Must live on the EDT. */
class IslandWindow(private val timeline: PlaybackSource, private val store: SettingsStore,
                   actions: PlaybackActions, private val report: (Throwable) -> Unit,
                   private val spectrum: () -> FloatArray = { FloatArray(4) },
                   private val spectrumFallback: () -> Boolean = { false },
                   private val spectrumStatus: () -> String = { "" },
                   private val active: () -> Boolean = { true },
                   private val hostPlayerForeground: () -> Boolean = { false },
                   setSpectrumEnabled: ((Boolean) -> Unit)? = null) : AutoCloseable {
    companion object {
        private const val HOVER_MARGIN = 18
    }
    // A persistent overlay is a frame, not an AWT popup (SunAwtWindow).
    // Give it a distinct native role from tray menus and tooltips.
    private val constructedAtNs = System.nanoTime()
    private val window = JFrame(overlayGraphicsConfiguration()).apply {
        isUndecorated = true
        defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        name = ApplicationIdentity.NAME
        title = ApplicationIdentity.NAME
        iconImage = ApplicationIdentity.icon
        type = Window.Type.UTILITY
        isAlwaysOnTop = true
        focusableWindowState = false; isAutoRequestFocus = false
        background = Color(0, 0, 0, 0)
        rootPane.isOpaque = false
        rootPane.isDoubleBuffered = false
        layeredPane.isOpaque = false
    }
    private val panel = IslandPanel(actions, report)
    private val surface = IslandSurface(panel, constructedAtNs)
    private val renderer = IslandGpuRenderer(window, surface, report, ::stopRendering)
    private val hoverVisibility = IslandHoverVisibility()
    private val spectrumCapture = setSpectrumEnabled?.let(::WindowSpectrumCapture)
    private val expandedMotion = IslandExpandedMotion()
    private val native = WindowsOverlay()
    private val menu = IslandMenu(store, report, window) {
        IslandRuntimeStatus.describe(store.read(), timeline.snapshot(), window.isVisible,
            surface.hoverPose.reveal < .01, fullscreen, nativeAvailable,
            IslandLog.attempt("IslandWindow", "overlayGraphicsConfiguration.attempt2") { MouseInfo.getPointerInfo() != null }.getOrDefault(false),
            spectrumFallback(), spectrumStatus(),
            renderer.active, renderingStopped, renderer.glassStatus, renderer.flowFailure)
    }
    private val privacyDialog = TelemetryConsentDialog(
        owner = null,
        onDecision = { enable ->
            TelemetryConsentPolicy.applyDialogDecision(store, enable)
        },
        onOpenFullPolicy = ProjectLinks::openPrivacy,
        report = report
    )
    private var settings = store.read()
    private var nativeAvailable = true
    private var clickThroughApplied: Boolean? = null
    @Volatile private var closed = false
    private var fullscreen = false
    private var nextScreenCheck = 0L
    private var nextTopmostCheck = 0L
    private var forceTopmostPending = false
    private var topmostAvailable = true
    private var lastFrame = System.nanoTime()
    private var lastTelemetryDisplaySample = Long.MIN_VALUE
    private val activeLyrics = ActiveLyrics()
    private var lastLines: List<LyricLine> = emptyList()
    private var previousSnapshot: PlaybackSnapshot? = null
    private var width = 280.0
    private var height = 58.0
    private var hoverActive = false
    private var frameFailed = false
    private val systemUi = IslandLog.attempt("IslandWindow", "system_ui.initialize_failed") {
        WindowsSystemUi {
            SwingUtilities.invokeLater {
                IslandLog.guard("IslandWindow", "system_ui.changed") { if (!closed && active()) refreshFrame() }
            }
        }
    }.onFailure(report).getOrNull()

    private var canvasWidth = 0
    private var canvasHeight = 0
    private var buffersReleased = false
    private var dragTopLeft: Point? = null
    private var dragAnchor: IslandAnchor? = null
    private var press: Point? = null
    private var dragOrigin: Point? = null
    private var dragging = false
    private var placementAnchor = settings.positionAnchor ?: IslandAnchor.TOP_CENTER
    private var renderingStopped = false
    private val diagnostics = WindowDiagnostics()
    private var frameInterval by surface::frameBudgetNs
    private val tickLatency = DiagnosticLatency("frame.tick")
    private val queueLatency = DiagnosticLatency("frame.edt.queue")
    private lateinit var frameScheduler: IslandFrameScheduler

    init {
        check(SwingUtilities.isEventDispatchThread())
        try { initialize(actions) }
        catch (error: Throwable) {
            close()
            throw error
        }
    }

    private fun initialize(actions: PlaybackActions) {
        window.contentPane = surface
        window.setSize(width.toInt(), height.toInt())
        val interaction = object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) = wakeForInput()
            override fun mouseExited(e: MouseEvent) = wakeForInput()
            override fun mousePressed(e: MouseEvent) = wakeForInput()
            override fun mouseWheelMoved(e: MouseWheelEvent) = wakeForInput()
        }
        panel.addMouseListener(interaction)
        panel.progress.addMouseListener(interaction)
        panel.queue.addMouseListener(interaction)
        panel.addMouseWheelListener(interaction)
        panel.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                IslandLog.guard("IslandWindow", "mousePressed.callback_failed") {
                    if (e.isPopupTrigger) menu.popup(panel, e.x, e.y)
                    if (panel.hoverSettled && SwingUtilities.isLeftMouseButton(e) && !settings.clickThrough && !settings.autoHideOnHover) {
                        press = e.locationOnScreen
                        dragOrigin = mainOnScreen().location
                        dragAnchor = placementAnchor
                    }
                }
            }
            override fun mouseReleased(e: MouseEvent) {
                IslandLog.guard("IslandWindow", "mouseReleased.callback_failed") {
                    if (e.isPopupTrigger) menu.popup(panel, e.x, e.y)
                    if (dragging && panel.hoverSettled) {
                        val current = mainOnScreen()
                        dragTopLeft?.let { current.location = it }
                        val devices = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
                        val device = devices.find { it.defaultConfiguration.bounds.contains(current.centerPoint()) }
                            ?: window.graphicsConfiguration.device
                        val workArea = IslandPlacement.workArea(device.defaultConfiguration)
                        if (settings.notch) current.y = workArea.y
                        val automatic = IslandPlacement.automaticAnchor(workArea, current, settings.notch)
                        val point = IslandPlacement.anchorPoint(current, automatic)
                        try {
                            store.savePosition(device.iDstring, point.x, point.y, automatic)
                            settings = store.read()
                        }
                        catch (error: Exception) {
                            IslandLog.failure("IslandWindow", "caught.error", error); report(error) }
                    }
                    dragging = false; press = null; dragOrigin = null; dragTopLeft = null; dragAnchor = null
                }
            }
            override fun mouseClicked(e: MouseEvent) {
                IslandLog.guard("IslandWindow", "mouseClicked.callback_failed") { if (panel.hoverSettled && e.clickCount == 2 && SwingUtilities.isLeftMouseButton(e)) actions.toggle() }
            }
        })
        panel.addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                IslandLog.guard("IslandWindow", "mouseDragged.callback_failed") {
                    if (!panel.hoverSettled) return
                    val start = press ?: return
                    val origin = dragOrigin ?: return
                    val current = e.locationOnScreen
                    if (start.distance(current) < 4 && !dragging) return
                    dragging = true
                    val candidate = Rectangle(Point(origin.x + current.x - start.x, origin.y + current.y - start.y),
                        panel.mainBounds.size)
                    val devices = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
                    val device = devices.find { it.defaultConfiguration.bounds.contains(current) }
                        ?: window.graphicsConfiguration.device
                    val snapped = IslandPlacement.snapDrag(
                        IslandPlacement.workArea(device.defaultConfiguration), candidate, notch = settings.notch)
                    dragTopLeft = snapped.topLeft
                    dragAnchor = snapped.anchor
                }
            }
        })
        // Allocate a native peer while hidden, so full-screen checks also work before first show.
        IslandLog.timed("window.peer.create") { window.addNotify() }
        try { IslandLog.timed("window.tray.install") { if (active()) menu.installTray() } } catch (error: Exception) {
            IslandLog.failure("IslandWindow", "caught.error", error); report(error) }
        try {
            frameScheduler = IslandFrameScheduler(::stopRendering, ::dispatchFrame)
            IslandLog.timed("window.renderer.install") { if (settings.enabled) renderer.install() }
            IslandLog.timed("window.first_tick") { refreshFrame() }
        } catch (error: Throwable) {
            stopRendering(error)
        }
    }
    fun reload() {
        if (closed) return
        settings = store.read()
        // Settings notifications may arrive repeatedly while the mouse button is held.
        // Keep the in-progress gesture until release commits its position.
        if (!dragging) { dragTopLeft = null; dragAnchor = null }
        nextScreenCheck = 0
        refreshFrame()
    }
    fun raiseToTop() {
        if (closed) return
        forceTopmostPending = true
        nextTopmostCheck = 0
        refreshFrame()
    }
    fun about() = menu.about()
    fun showPrivacyDialog() {
        if (!closed) privacyDialog.show(store.read().telemetryEnabled)
    }
    private fun stopRendering(error: Throwable) {
        if (closed || renderingStopped) return
        renderingStopped = true
        IslandLog.failure("window", "rendering.stopped", error)
        val message = (error.message.orEmpty() + " " + error.cause?.message.orEmpty()).lowercase()
        val telemetryError = if (message.contains("device_removed") || message.contains("device_reset") ||
            message.contains("device_hung") || message.contains("0x887a0005") ||
            message.contains("0x887a0006") || message.contains("0x887a0007")
        ) TelemetryError.DEVICE_LOST else TelemetryError.RENDER_STOPPED
        TelemetryService.shared.recordError(telemetryError)
        if (::frameScheduler.isInitialized) frameScheduler.close()
        window.isVisible = false
        IslandLog.attempt("window", "rendering.system_ui_stop_failed") { systemUi?.close() }
        IslandLog.attempt("window", "rendering.spectrum_stop_failed") { spectrumCapture?.stop() }
        IslandLog.attempt("window", "rendering.input_stop_failed") { panel.cancelInteractions() }
        IslandLog.attempt("window", "rendering.release_failed") { renderer.release() }
        surface.pauseFrameDiagnostics()
        diagnostics.close()
        report(IllegalStateException("词岛绘制已停止，请检查原生引擎和 Direct3D 后重启插件", error))
    }

    private fun refreshFrame() {
        if (renderingStopped) return
        tick()
        scheduleNextFrame()
    }

    private fun wakeForInput() {
        if (closed || renderingStopped || !active() || !settings.performance.preciseFrameTiming ||
            frameInterval != IslandFrameScheduler.PAUSED_INTERVAL_NS) return
        // Replace the outstanding idle wait. Dispatch after this event has updated the gesture.
        frameInterval = displayFrameInterval(window.graphicsConfiguration.device, settings.performance)
        frameScheduler.schedule(lastFrame, 0L, precise = false)
    }

    private fun tick() {
        if (closed || !active()) return
        val started = System.nanoTime()
        try {
            if (window.isVisible) surface.duringFrame { tickFrame() } else tickFrame()
        } finally { tickLatency.record(System.nanoTime() - started, frameInterval, settings.performance) }
    }

    private fun tickFrame() {
        // Local optimistic edits must take effect even before the next host notification.
        settings = store.read()
        val now = System.nanoTime()
        val controlsBlocked = menu.aboutVisible
        val dt = ((now - lastFrame) / 1_000_000_000.0).coerceIn(0.0, .1)
        lastFrame = now
        val performance = settings.performance
        systemUi?.update(settings.enabled, performance)
        diagnostics.tick(performance)
        val clickThrough = settings.clickThrough || settings.autoHideOnHover
        val snap = timeline.snapshot()
        val systemHidden = systemUi?.hiddenReason
        val playerHidden = settings.hideSpwPlayerForeground && hostPlayerForeground()
        val sceneHidden = systemHidden != null || playerHidden
        if (settings.enabled && nativeAvailable && now >= nextScreenCheck) {
            try { fullscreen = settings.hideFullscreen && native.foregroundIsFullscreen(window) }
            catch (error: Exception) {
                IslandLog.failure("IslandWindow", "caught.error", error); nativeAvailable = false; fullscreen = false; report(error) }
            nextScreenCheck = now + performance.screenCheckIntervalNs
        }
        val paused = settings.hidePaused && !snap.playing
        val showContent = !paused && !sceneHidden
        val visible = settings.enabled && (!settings.hideFullscreen || !fullscreen || sceneHidden) &&
            hoverVisibility.shouldRender(showContent, window.isVisible, performance.animateLayout)
        surface.playbackActive = snap.playing
        TelemetryService.shared.recordVisibilityTick(isVisible = visible && !hoverVisibility.hoverHidden && window.isVisible)
        if (!showContent) {
            panel.cancelInteractions()
            dragging = false; press = null; dragOrigin = null; dragTopLeft = null; dragAnchor = null
            hoverActive = false
        }
        renderer.suppressInput(!showContent)
        val hoverEnabled = clickThrough && settings.autoHideOnHover
        if (!visible) {
            surface.pauseFrameDiagnostics()
            panel.expanded = false
            panel.hoverSettled = false
            panel.cancelInteractions()
            // Avoid changing the native bounds or painting while the transparent peer is hidden.
            if (window.isVisible) window.isVisible = false
            if (!settings.enabled && !buffersReleased) {
                renderer.release()
                canvasWidth = 0; canvasHeight = 0
                buffersReleased = true
            }
            surface.hoverPose = IslandHoverMotion.Pose.HIDDEN
            spectrumCapture?.update(settings, snap.playing, surface.hoverPose, now)
            // Scene suppression shares the same reversible motion as pause and hover hiding.
            hoverVisibility.update(false, null, Rectangle(), dt, true, settings.notch, show = showContent)
            hoverActive = false
            nextTopmostCheck = 0
            frameInterval = 200_000_000L
            val hiddenReason = when {
                !settings.enabled -> "disabled"
                systemHidden != null -> systemHidden
                playerHidden -> "host_player_foreground"
                settings.hidePaused && !snap.playing -> "paused"
                else -> "fullscreen"
            }
            if (forceTopmostPending) {
                forceTopmostPending = false
                IslandLog.event("window", "topmost.force_skipped", mapOf("reason" to hiddenReason))
            }
            sampleWindow(snap, hiddenReason)
            if (TelemetryService.shared.needsRenderBackend || TelemetryService.shared.needsRenderGpu) {
                renderer.reportTelemetryEnvironment()
            }
            return
        }
        val mouse = IslandLog.attempt("IslandWindow", "tick.attempt3") { MouseInfo.getPointerInfo()?.location }.getOrNull()
        // The collapse already submitted a transparent frame. Keep the peer, buffers and
        // global pointer alive without preparing another scene until the pointer leaves.
        if (!frameFailed && window.isVisible && settings == panel.settings &&
            hoverVisibility.canIdle(hoverEnabled, mouse)) {
            surface.pauseFrameDiagnostics()
            spectrumCapture?.update(settings, snap.playing, surface.hoverPose, now)
            frameInterval = performance.hiddenPointerIntervalNs
            if (forceTopmostPending) {
                forceTopmostPending = false
                IslandLog.event("window", "topmost.force_skipped", mapOf("reason" to "hover_hidden"))
            }
            sampleWindow(snap, "hover_hidden", pointerValid = true)
            return
        }
        val waking = hoverVisibility.hoverHidden
        buffersReleased = false
        panel.settings = settings; panel.snapshot = snap
        renderer.install()
        if (renderingStopped) return
        val levels = if (!snap.playing || !settings.sideContent.showsSpectrum) FloatArray(4)
            else when (performance.spectrumMode) {
                SpectrumMode.LIVE -> if (spectrumFallback()) SyntheticSpectrum.levels(snap.positionMs) else spectrum()
                SpectrumMode.SYNTHETIC -> SyntheticSpectrum.levels(snap.positionMs)
            }
        panel.updateSpectrum(levels, dt)

        val devices = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        val draggedScreen = dragTopLeft?.let { point ->
            val center = Point(point.x + width.roundToInt() / 2, point.y + height.roundToInt() / 2)
            devices.find { it.defaultConfiguration.bounds.contains(center) }
        }
        val device = draggedScreen ?: devices.find { it.iDstring == settings.screen } ?:
            GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice
        val screen = IslandPlacement.workArea(device.defaultConfiguration)
        hoverActive = when {
            mouse == null || !showContent || controlsBlocked || !window.isVisible || clickThrough -> false
            else -> {
                val x = mouse.x - window.x - panel.x
                val y = mouse.y - window.y - panel.y
                if (hoverActive) panel.controlIsland?.retainsHover(x, y, HOVER_MARGIN)
                    ?: panel.mainBounds.apply { grow(HOVER_MARGIN, HOVER_MARGIN) }.contains(x, y)
                else panel.contains(x, y)
            }
        }
        panel.expanded = showContent && surface.hoverPose.fullyShown && !controlsBlocked && !clickThrough &&
            (dragging || panel.draggingControl || hoverActive)
        val visibleLines = activeLyrics.select(snap, settings.experimentalMultiLine)
        if (waking) {
            // Lyrics and size may have changed while idle. Never replay the pre-hide line.
            panel.outgoing = null
            panel.transition = 1.0
            lastLines = visibleLines
        } else if (visibleLines != lastLines || snap.track != previousSnapshot?.track) {
            panel.outgoing = previousSnapshot?.takeIf { it.track == snap.track }
            panel.transition = 0.0; lastLines = visibleLines
        }
        previousSnapshot = snap
        panel.transition = if (performance.animateLayout) {
            (panel.transition + dt / .65).coerceAtMost(1.0)
        } else 1.0
        panel.prepareLyrics(visibleLines)
        val desired = panel.desiredSize(screen.width)
        val instantLayout = waking || !performance.animateLayout
        val factor = if (instantLayout) 1.0 else 1 - kotlin.math.exp(-dt * 15)
        val queueReveal = panel.updateQueue(dt, instantLayout)
        // Rejoin the list to the control edge before retracting the controls into the lyrics.
        val expansion = expandedMotion.update(panel.expanded || queueReveal > 0, dt, instantLayout, settings.notch)
        panel.controlsAnimating = expandedMotion.animating || panel.queueAnimating
        width += (desired.width - width) * factor
        height += (desired.height - height) * factor
        if (abs(width - desired.width) < .01) width = desired.width.toDouble()
        if (abs(height - desired.height) < .01) height = desired.height.toDouble()
        panel.animatedWidth = width
        panel.animatedHeight = height
        val currentWidth = width.roundToInt()
        val currentHeight = height.roundToInt()
        val position = anchoredPosition(screen, device.iDstring, currentWidth, currentHeight)
        placementAnchor = position.second
        panel.anchor = placementAnchor
        val main = IslandPlacement.bounds(screen, position.first,
            currentWidth, currentHeight, placementAnchor)
        val hoverRegion = java.awt.geom.AffineTransform.getTranslateInstance(
            main.x.toDouble(), main.y.toDouble()
        ).createTransformedShape(IslandGeometry.silhouette(main.width, main.height, settings.notch,
            settings.cornerRoundness))
        surface.hoverPose = hoverVisibility.update(
            hoverEnabled, mouse, hoverRegion, dt,
            !performance.animateLayout, settings.notch, show = showContent)
        val controls = ControlIsland.place(screen, main, placementAnchor.vertical, settings.maxWidth,
            expansion * surface.hoverPose.reveal.coerceIn(0.0, 1.0), queueReveal)
        panel.controlIsland = controls
        val islandBounds = if (controls == null) main else Rectangle(
            main.x - controls.main.x, main.y - controls.main.y, controls.panelWidth, controls.panelHeight)
        val hoverPadding = IslandHoverGeometry.padding(currentWidth, currentHeight, settings.notch)
        val presentationBounds = Rectangle(islandBounds.x - hoverPadding.left, islandBounds.y - hoverPadding.top,
            islandBounds.width + hoverPadding.left + hoverPadding.right,
            islandBounds.height + hoverPadding.top + hoverPadding.bottom).intersection(screen)
        val controlExtent = ControlIsland.extent(settings.controlPlaybackQueue)
        val placementBounds = ControlIsland.canvasBounds(screen, main, placementAnchor.vertical,
            settings.maxWidth, hoverPadding, settings.controlPlaybackQueue, presentationBounds)
        val targetCanvasHeight = maxOf(maxOf(currentHeight, desired.height) + controlExtent,
            panel.reservedContentHeight, settings.fontSize * 4 + ControlIsland.EXTENT + 60)
        val reservedWidth = ControlIsland.reservedWidth(settings.maxWidth, settings.controlPlaybackQueue)
        val canvasPadding = IslandHoverGeometry.padding(maxOf(reservedWidth, currentWidth), targetCanvasHeight, settings.notch)
        // Only the native window needs to keep its historical size for stable placement.
        canvasWidth = maxOf(canvasWidth, reservedWidth + canvasPadding.left + canvasPadding.right, placementBounds.width)
        canvasHeight = maxOf(canvasHeight, targetCanvasHeight + canvasPadding.top + canvasPadding.bottom, placementBounds.height)
        val preferredCanvas = IslandPlacement.bounds(screen, IslandPlacement.anchorPoint(placementBounds, placementAnchor),
            canvasWidth, canvasHeight, placementAnchor)
        val bounds = IslandPlacement.stableCanvasBounds(screen, placementBounds, preferredCanvas, window.bounds)
        val resized = window.width != bounds.width || window.height != bounds.height
        if (window.bounds != bounds) window.bounds = bounds
        if (resized) window.validate()
        surface.setSize(bounds.width, bounds.height)
        panel.setBounds(islandBounds.x - bounds.x, islandBounds.y - bounds.y, islandBounds.width, islandBounds.height)
        panel.hoverSettled = surface.hoverPose.fullyShown
        panel.updateProgressTransition(dt)
        panel.doLayout()
        val inputClickThrough = !showContent || clickThrough || !surface.hoverPose.fullyShown
        if (!window.isVisible) {
            window.isVisible = true
            nextTopmostCheck = 0
        }
        spectrumCapture?.update(settings, snap.playing, surface.hoverPose, now)
        val forcedTopmost = forceTopmostPending && showContent
        if (forcedTopmost) {
            forceTopmostPending = false
            nextTopmostCheck = 0
        }
        if (showContent && (forcedTopmost || now >= nextTopmostCheck)) {
            val wasAvailable = topmostAvailable
            try { topmostAvailable = native.reinforceTopmost(window, force = forcedTopmost) }
            catch (error: Exception) {
                IslandLog.failure("IslandWindow", "topmost.failed", error)
                topmostAvailable = false
                if (wasAvailable || forcedTopmost) report(error)
            }
            if (!wasAvailable && topmostAvailable) IslandLog.event("window", "topmost.recovered")
            if (forcedTopmost && topmostAvailable) IslandLog.event("window", "topmost.forced")
            nextTopmostCheck = now + if (topmostAvailable) performance.topmostCheckIntervalNs
                else performance.topmostRetryIntervalNs
        }
        if (nativeAvailable && clickThroughApplied != inputClickThrough) {
            try { native.clickThrough(window, inputClickThrough); clickThroughApplied = inputClickThrough }
            catch (error: Exception) {
                IslandLog.failure("IslandWindow", "caught.error", error); nativeAvailable = false; report(error) }
        }
        renderer.draw()
        if (renderingStopped) return
        if (forcedTopmost && topmostAvailable) {
            try { renderer.raiseInputPeer() }
            catch (error: Exception) {
                IslandLog.failure("IslandWindow", "topmost.input_failed", error)
                topmostAvailable = false
                report(error)
            }
        }
        sampleWindow(snap, when {
            systemHidden != null -> systemHidden
            playerHidden -> "host_player_foreground"
            paused -> "pausing"
            hoverVisibility.hoverHidden -> "hover_hidden"
            else -> "visible"
        }, if (hoverEnabled) mouse != null else null)
        val displayInterval = displayFrameInterval(device, performance)
        if (TelemetryService.shared.isEnabled && hoverVisibility.hoverHidden && settings.autoHideOnHover) {
            TelemetryService.shared.markFeatureUsed(TelemetryFeatures.AUTO_HIDE_HOVER)
        }
        if (TelemetryService.shared.isEnabled && !hoverVisibility.hoverHidden && window.isVisible) {
            if (lastTelemetryDisplaySample == Long.MIN_VALUE || now - lastTelemetryDisplaySample >= 1_000_000_000L) {
                lastTelemetryDisplaySample = now
                val scale = window.graphicsConfiguration.defaultTransform
                val hz = runCatching { device.displayMode.refreshRate }.getOrDefault(0).takeIf { it > 0 }
                val dpiPct = (scale.scaleX * 100.0).roundToInt().takeIf { it in 50..600 }
                TelemetryService.shared.recordEnvironment(refreshHz = hz, dpiPercent = dpiPct)
            }
            if (settings.desktopBackdrop == IslandBackgroundStyle.LIQUID_GLASS && renderer.glassStatus.framesPerSecond != null) {
                TelemetryService.shared.markFeatureUsed(TelemetryFeatures.LIQUID_GLASS)
            } else if (settings.desktopBackdrop == IslandBackgroundStyle.GAUSSIAN_BLUR) {
                TelemetryService.shared.markFeatureUsed(TelemetryFeatures.GAUSSIAN_BLUR)
            } else if (settings.backgroundStyle == IslandBackgroundStyle.ARTWORK_FLOW) {
                TelemetryService.shared.markFeatureUsed(TelemetryFeatures.ARTWORK_FLOW)
            }
            if (settings.sideContent.showsSpectrum && snap.playing) TelemetryService.shared.markFeatureUsed(TelemetryFeatures.SPECTRUM)
            if (settings.karaoke && snap.usesWordTiming) TelemetryService.shared.markFeatureUsed(TelemetryFeatures.KARAOKE)
            if (settings.karaoke && settings.forceKaraoke && !snap.usesWordTiming && snap.line != null) {
                TelemetryService.shared.markFeatureUsed(TelemetryFeatures.FORCE_KARAOKE)
            }
            if (settings.experimentalMultiLine && visibleLines.size > 1) TelemetryService.shared.markFeatureUsed(TelemetryFeatures.MULTI_LINE)
            if (settings.controlPlaybackQueue && panel.queueAnimating) TelemetryService.shared.markFeatureUsed(TelemetryFeatures.PLAYBACK_QUEUE)
            if (settings.lowPerformance) TelemetryService.shared.markFeatureUsed(TelemetryFeatures.LOW_PERFORMANCE)
        }
        frameInterval = when {
            hoverVisibility.hoverHidden -> performance.hiddenPointerIntervalNs
            press != null || panel.draggingControl || !performance.animateLayout -> displayInterval
            hoverVisibility.animating || panel.controlsAnimating || panel.progressAnimating -> displayInterval
            !snap.playing && panel.transition >= 1 && width == desired.width.toDouble() && height == desired.height.toDouble() ->
                maxOf(displayInterval, IslandFrameScheduler.PAUSED_INTERVAL_NS)
            else -> displayInterval
        }
    }

    private fun displayFrameInterval(device: GraphicsDevice, profile: PerformanceProfile): Long =
        frameScheduler.interval(device, profile, desktopBackdrop = renderer.active && settings.desktopBackdrop != null)

    private fun sampleWindow(snapshot: PlaybackSnapshot, reason: String, pointerValid: Boolean? = null) {
        diagnostics.sample(window, reason, settings.performance, renderer.frames, renderer.cropRequests,
            renderer::diagnosticState, nativeAvailable,
            topmostAvailable, pointerValid, details = { diagnosticState(snapshot) })
    }

    /** Sample only display inputs and geometry; never include lyrics or track metadata. */
    private fun diagnosticState(snapshot: PlaybackSnapshot): Map<String, Any?> {
        val scale = window.graphicsConfiguration.defaultTransform
        return mapOf(
            "policy" to mapOf("enabled" to settings.enabled, "playing" to snapshot.playing,
                "hidePaused" to settings.hidePaused, "hideFullscreen" to settings.hideFullscreen,
                "hideSpwPlayerForeground" to settings.hideSpwPlayerForeground,
                "hostPlayerForeground" to hostPlayerForeground(),
                "fullscreenDetected" to fullscreen, "clickThrough" to settings.clickThrough,
                "autoHideOnHover" to settings.autoHideOnHover, "lowPerformance" to settings.lowPerformance),
            "contentBounds" to listOf(panel.x, panel.y, panel.width, panel.height),
            "hoverReveal" to surface.hoverPose.reveal,
            "screen" to window.graphicsConfiguration.device.iDstring,
            "screenScale" to listOf(scale.scaleX, scale.scaleY)
        )
    }

    /** Keep one outstanding frame and avoid adding rendering time to the target interval. */
    private fun scheduleNextFrame() {
        if (closed || renderingStopped || !active()) return
        frameScheduler.schedule(lastFrame, frameInterval, surface.preciseFrameTiming)
    }

    private fun dispatchFrame(submitted: Long) {
        if (closed || !active()) return
        queueLatency.record(System.nanoTime() - submitted, frameInterval, settings.performance)
        try {
            tick()
            if (frameFailed) {
                frameFailed = false
                IslandLog.event("window", "frame_tick.recovered")
            }
        } catch (error: LinkageError) {
            stopRendering(error)
        } catch (error: Throwable) {
            IslandLog.failure("IslandWindow", "frame_tick.failed", error)
            TelemetryService.shared.recordError(TelemetryError.FRAME_TICK_FAILED)
            frameFailed = true
            frameInterval = settings.performance.diagnosticSampleIntervalNs
            report(error)
        } finally { scheduleNextFrame() }
    }

    private fun anchoredPosition(screen: Rectangle, deviceId: String, width: Int, height: Int): Pair<Point, IslandAnchor> {
        val savedAnchor = settings.positionAnchor
        val savedX = settings.positionX
        val savedY = settings.positionY
        val topLeft = dragTopLeft
        val position = when {
            topLeft != null -> {
                val bounds = Rectangle(topLeft.x, topLeft.y, width, height)
                val locked = dragAnchor ?: placementAnchor
                IslandPlacement.anchorPoint(bounds, locked) to locked
            }
            settings.screen == deviceId && savedAnchor != null && savedX != null && savedY != null ->
                Point(savedX, savedY) to savedAnchor
            else -> {
                val centerX = settings.legacyCenterX?.takeIf { settings.screen == deviceId }
                    ?: (screen.x + screen.width / 2)
                val top = settings.legacyTop?.takeIf { settings.screen == deviceId } ?: screen.y
                val legacyBounds = Rectangle(centerX - width / 2, top, width, height)
                val automatic = IslandPlacement.automaticAnchor(screen, legacyBounds)
                IslandPlacement.anchorPoint(legacyBounds, automatic) to automatic
            }
        }
        return if (settings.notch) IslandPlacement.attachToTop(screen, position.first, position.second) else position
    }

    private fun mainOnScreen() = Rectangle(panel.mainBounds).apply { translate(window.x + panel.x, window.y + panel.y) }

    private fun Rectangle.centerPoint() = Point(x + width / 2, y + height / 2)

    override fun close() {
        if (closed) return
        closed = true
        fun release(name: String, action: () -> Unit) {
            try { IslandLog.timed("window.close.$name", action) }
            catch (error: Throwable) {
                IslandLog.failure("window", "release.$name.failed", error)
                IslandLog.attempt("window", "release.report_failed") { report(error) }
            }
        }
        if (::frameScheduler.isInitialized) release("scheduler") { frameScheduler.close() }
        release("spectrum") { spectrumCapture?.stop() }
        if (!renderingStopped) release("systemUi") { systemUi?.close() }
        release("metrics") {
            tickLatency.close()
            queueLatency.close()
            surface.closeDiagnostics()
            if (!renderingStopped) diagnostics.close()
        }
        release("renderer") { renderer.close() }
        release("panel") { panel.close() }
        release("privacyDialog") { privacyDialog.close() }
        release("menu") { menu.close() }
        release("peer") { window.dispose() }
    }
}
