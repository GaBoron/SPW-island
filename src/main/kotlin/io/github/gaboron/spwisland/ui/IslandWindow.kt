// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.diagnostics.DiagnosticExecutors
import io.github.gaboron.spwisland.diagnostics.DiagnosticLatency

import com.sun.jna.Platform
import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.platform.WindowsOverlay
import io.github.gaboron.spwisland.platform.WindowsSystemUi
import io.github.gaboron.spwisland.platform.X11InputRegion
import io.github.gaboron.spwisland.platform.LinuxGlobalPointer
import io.github.gaboron.spwisland.platform.LinuxCompositorGlass
import java.awt.*
import java.awt.event.*
import javax.swing.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import io.github.gaboron.spwisland.ui.gpu.IslandGpuRenderer

private fun overlayGraphicsConfiguration(): GraphicsConfiguration {
    val device = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice
    return if (Platform.isLinux()) {
        device.configurations.firstOrNull(GraphicsConfiguration::isTranslucencyCapable)
            ?: device.defaultConfiguration
    } else device.defaultConfiguration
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
    private val window = BufferedIslandWindow(overlayGraphicsConfiguration()).apply {
        isUndecorated = true
        defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        name = ApplicationIdentity.NAME
        title = ApplicationIdentity.NAME
        iconImage = ApplicationIdentity.icon
        // GNOME/Mutter can throttle an application's utility surfaces together with its
        // obscured main window. Keep the Linux overlay an independent normal top-level.
        type = if (Platform.isLinux()) Window.Type.NORMAL else Window.Type.UTILITY
        isAlwaysOnTop = true
        focusableWindowState = false; isAutoRequestFocus = false
        background = Color(0, 0, 0, 0)
        rootPane.isOpaque = false
        rootPane.isDoubleBuffered = false
        layeredPane.isOpaque = false
    }
    private val panel = IslandPanel(actions, report)
    private val surface = IslandSurface(panel, constructedAtNs)
    private val renderer = IslandGpuRenderer(window, surface, report)
    private val hoverVisibility = IslandHoverVisibility()
    private val spectrumCapture = setSpectrumEnabled?.let(::WindowSpectrumCapture)
    private val expandedMotion = IslandExpandedMotion()
    private val native = WindowsOverlay()
    private val inputRegion = if (Platform.isLinux() && Toolkit.getDefaultToolkit().javaClass.name.contains("XToolkit"))
        IslandLog.attempt("IslandWindow", "overlayGraphicsConfiguration.attempt1") { X11InputRegion() }.onFailure(report).getOrNull() else null
    private val pointerPresence = if (Platform.isLinux()) IslandPointerPresence(window) else null
    private val globalPointer = if (Platform.isLinux()) LinuxGlobalPointer() else null
    private val compositorGlass = if (Platform.isLinux()) LinuxCompositorGlass() else null
    private val stableTranslucentCanvas = Platform.isWindows() || window.graphicsConfiguration.isTranslucencyCapable
    private val menu = IslandMenu(store, report, window) {
        IslandRuntimeStatus.describe(store.read(), timeline.snapshot(), window.isVisible,
            surface.hoverPose.reveal < .01, fullscreen, inputRegion != null || native.supportsClickThrough && nativeAvailable,
            if (globalPointer != null) globalPointer.location() != null else
                IslandLog.attempt("IslandWindow", "overlayGraphicsConfiguration.attempt2") { MouseInfo.getPointerInfo() != null }.getOrDefault(false),
            globalPointer?.status.orEmpty(), spectrumFallback(), spectrumStatus(),
            renderer.active, renderer.fallbackRendering, compositorGlass?.status ?: renderer.glassStatus)
    }
    private var settings = store.read()
    private var nativeAvailable = true
    private var clickThroughApplied: Boolean? = null
    @Volatile private var closed = false
    private var fullscreen = false
    private var nextScreenCheck = 0L
    private var nextTopmostCheck = 0L
    private var topmostAvailable = true
    private var lastFrame = System.nanoTime()
    private val activeLyrics = ActiveLyrics()
    private var lastLines: List<LyricLine> = emptyList()
    private var previousSnapshot: PlaybackSnapshot? = null
    private var width = 280.0
    private var height = 58.0
    private var lyricWidth = 280.0
    private var lyricHeight = 58.0
    private var controlsWidth = 0.0
    private var hoverActive = false
    private var frameFailed = false
    private val systemUi = if (Platform.isWindows()) {
        IslandLog.attempt("IslandWindow", "system_ui.initialize_failed") {
            WindowsSystemUi {
                SwingUtilities.invokeLater {
                    IslandLog.guard("IslandWindow", "system_ui.changed") { if (!closed && active()) tick() }
                }
            }
        }.onFailure(report).getOrNull()
    } else null

    private var canvasWidth = 0
    private var canvasHeight = 0
    private var buffersReleased = false
    private var dragTopLeft: Point? = null
    private var dragAnchor: IslandAnchor? = null
    private var press: Point? = null
    private var dragOrigin: Point? = null
    private var dragging = false
    private var placementAnchor = settings.positionAnchor ?: IslandAnchor.TOP_CENTER
    private val frameClock = IslandFrameClock()
    private val diagnostics = WindowDiagnostics()
    @Volatile private var frameInterval = 16_666_666L
    private val tickLatency = DiagnosticLatency("frame.tick")
    private val queueLatency = DiagnosticLatency("frame.edt.queue")
    private val frameScheduler = DiagnosticExecutors.scheduled { task ->
        Thread(task, "SPW Island frame scheduler").apply { isDaemon = true; uncaughtExceptionHandler = IslandLog.uncaught("IslandWindow") }
    }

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
        panel.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                IslandLog.guard("IslandWindow", "mousePressed.callback_failed") {
                    if (!Platform.isLinux() && e.isPopupTrigger) menu.popup(panel, e.x, e.y)
                    if (panel.hoverSettled && SwingUtilities.isLeftMouseButton(e) && !settings.clickThrough && !settings.autoHideOnHover) {
                        press = e.locationOnScreen
                        dragOrigin = Point(window.x + panel.x, window.y + panel.y)
                        dragAnchor = placementAnchor
                        frameInterval = displayFrameInterval(window.graphicsConfiguration.device, settings.performance)
                    }
                }
            }
            override fun mouseReleased(e: MouseEvent) {
                IslandLog.guard("IslandWindow", "mouseReleased.callback_failed") {
                    if (!Platform.isLinux() && e.isPopupTrigger) menu.popup(panel, e.x, e.y)
                    if (dragging && panel.hoverSettled) {
                        val topLeft = dragTopLeft ?: Point(window.x + panel.x, window.y + panel.y)
                        val current = Rectangle(topLeft.x, topLeft.y, panel.width, panel.height)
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
                    val candidate = Rectangle(origin.x + current.x - start.x, origin.y + current.y - start.y,
                        panel.width, panel.height)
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
        IslandLog.timed("window.renderer.install") { if (settings.enabled) renderer.install() }
        window.gpuRendering = renderer.active
        try { IslandLog.timed("window.tray.install") { if (active()) menu.installTray() } } catch (error: Exception) {
            IslandLog.failure("IslandWindow", "caught.error", error); report(error) }
        IslandLog.timed("window.first_tick") { tick() }
        scheduleNextFrame()
    }
    fun reload() {
        if (closed) return
        settings = store.read()
        // Settings notifications may arrive repeatedly while the mouse button is held.
        // Keep the in-progress gesture until release commits its position.
        if (!dragging) { dragTopLeft = null; dragAnchor = null }
        nextScreenCheck = 0
        tick()
    }
    fun about() = menu.about()
    internal val presentedFrames: Long get() = renderer.frames + surface.presentedFrames

    private fun tick() {
        if (closed || !active()) return
        val started = System.nanoTime()
        try { tickFrame() }
        finally { tickLatency.record(System.nanoTime() - started, frameInterval, settings.performance) }
    }

    private fun tickFrame() {
        // Local optimistic edits must take effect even before the next host notification.
        settings = store.read()
        val now = System.nanoTime()
        frameClock.frameStarted(now)
        val controlsBlocked = menu.aboutVisible
        pointerPresence?.setSuppressed(controlsBlocked)
        val dt = ((now - lastFrame) / 1_000_000_000.0).coerceIn(0.0, .1)
        lastFrame = now
        val performance = settings.performance
        systemUi?.update(settings.enabled, performance)
        diagnostics.tick(performance)
        val clickThrough = (settings.clickThrough || settings.autoHideOnHover) &&
            (native.supportsClickThrough || inputRegion != null)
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
        if (!showContent) {
            panel.cancelInteractions()
            dragging = false; press = null; dragOrigin = null; dragTopLeft = null; dragAnchor = null
            hoverActive = false
        }
        renderer.suppressInput(!showContent)
        val hoverEnabled = clickThrough && settings.autoHideOnHover
        globalPointer?.setEnabled(hoverEnabled && visible && showContent)
        if (!visible) {
            surface.pauseFrameDiagnostics()
            compositorGlass?.deactivate()
            panel.compositorGlass = false
            panel.expanded = false
            panel.hoverSettled = false
            panel.cancelInteractions()
            // Avoid changing the native bounds or painting while the transparent peer is hidden.
            if (window.isVisible) window.isVisible = false
            if (!settings.enabled && !buffersReleased) {
                panel.releaseBuffers(); window.releaseFrame()
                renderer.release(); window.gpuRendering = false
                canvasWidth = 0; canvasHeight = 0
                buffersReleased = true
            }
            surface.hoverPose = IslandHoverMotion.Pose.HIDDEN
            spectrumCapture?.update(settings, snap.playing, surface.hoverPose, now)
            // Scene suppression shares the same reversible motion as pause and hover hiding.
            hoverVisibility.update(false, null, Rectangle(), dt, true, settings.notch, show = showContent)
            hoverActive = false
            pointerPresence?.reset()
            nextTopmostCheck = 0
            frameInterval = 200_000_000L
            sampleWindow(snap, when {
                !settings.enabled -> "disabled"
                systemHidden != null -> systemHidden
                playerHidden -> "host_player_foreground"
                settings.hidePaused && !snap.playing -> "paused"
                else -> "fullscreen"
            })
            return
        }
        val mouse = if (globalPointer != null) {
            if (hoverEnabled) globalPointer.location() else null
        } else IslandLog.attempt("IslandWindow", "tick.attempt3") { MouseInfo.getPointerInfo()?.location }.getOrNull()
        // The collapse already submitted a transparent frame. Keep the peer, buffers and
        // global pointer alive without preparing another scene until the pointer leaves.
        if (!frameFailed && window.isVisible && settings == panel.settings &&
            hoverVisibility.canIdle(hoverEnabled, mouse)) {
            surface.pauseFrameDiagnostics()
            spectrumCapture?.update(settings, snap.playing, surface.hoverPose, now)
            frameInterval = performance.hiddenPointerIntervalNs
            sampleWindow(snap, "hover_hidden", pointerValid = true)
            return
        }
        val waking = hoverVisibility.hoverHidden
        buffersReleased = false
        panel.settings = settings; panel.snapshot = snap
        renderer.install(); window.gpuRendering = renderer.active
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
        val overIsland = mouse != null && IslandGeometry.silhouette(panel.width, panel.height, settings.notch,
            settings.cornerRoundness)
            .contains((mouse.x - window.x - panel.x).toDouble(), (mouse.y - window.y - panel.y).toDouble())
        val hoverRetention = mouse != null && Rectangle(
            window.x + panel.x - HOVER_MARGIN, window.y + panel.y - HOVER_MARGIN,
            panel.width + HOVER_MARGIN * 2, panel.height + HOVER_MARGIN * 2).contains(mouse)
        hoverActive = when {
            !showContent || controlsBlocked || !window.isVisible || clickThrough -> { pointerPresence?.reset(); false }
            pointerPresence != null -> pointerPresence.active(now)
            hoverActive -> hoverRetention
            else -> overIsland
        }
        panel.expanded = showContent && surface.hoverPose.fullyShown && !controlsBlocked && !clickThrough &&
            (dragging || panel.progress.dragging || hoverActive)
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
        val collapsed = panel.desiredSize(screen.width, false)
        val opened = panel.desiredSize(screen.width, true)
        val desired = if (panel.expanded) opened else collapsed
        val instantLayout = waking || !performance.animateLayout
        val factor = if (instantLayout) 1.0 else 1 - kotlin.math.exp(-dt * 15)
        val expansion = expandedMotion.update(panel.expanded, dt, instantLayout, settings.notch)
        panel.expansion = expansion
        panel.controlsAnimating = expandedMotion.animating
        lyricWidth += (collapsed.width - lyricWidth) * factor
        lyricHeight += (collapsed.height - lyricHeight) * factor
        val controlsWidthTarget = (opened.width - collapsed.width).toDouble()
        controlsWidth += (controlsWidthTarget - controlsWidth) * factor
        if (abs(lyricWidth - collapsed.width) < .01) lyricWidth = collapsed.width.toDouble()
        if (abs(lyricHeight - collapsed.height) < .01) lyricHeight = collapsed.height.toDouble()
        if (abs(controlsWidth - controlsWidthTarget) < .01) controlsWidth = controlsWidthTarget
        width = lyricWidth + controlsWidth * expansion
        height = lyricHeight + IslandTextBlock.EXPANDED_HEIGHT * expansion
        panel.animatedWidth = width
        panel.animatedHeight = height
        val currentWidth = width.roundToInt()
        val currentHeight = height.roundToInt()
        val position = anchoredPosition(screen, device.iDstring, currentWidth, currentHeight)
        placementAnchor = position.second
        panel.anchor = placementAnchor
        val islandBounds = IslandPlacement.bounds(screen, position.first,
            currentWidth, currentHeight, placementAnchor)
        val hoverPadding = IslandHoverGeometry.padding(currentWidth, currentHeight, settings.notch)
        val presentationBounds = Rectangle(islandBounds.x - hoverPadding.left, islandBounds.y - hoverPadding.top,
            islandBounds.width + hoverPadding.left + hoverPadding.right,
            islandBounds.height + hoverPadding.top + hoverPadding.bottom).intersection(screen)
        val targetCanvasHeight = maxOf(currentHeight, desired.height, panel.reservedContentHeight,
            settings.fontSize * 4 + IslandTextBlock.EXPANDED_HEIGHT + 60)
        val canvasPadding = IslandHoverGeometry.padding(maxOf(settings.maxWidth, currentWidth), targetCanvasHeight, settings.notch)
        canvasWidth = maxOf(canvasWidth, settings.maxWidth + canvasPadding.left + canvasPadding.right, presentationBounds.width)
        canvasHeight = maxOf(canvasHeight, targetCanvasHeight + canvasPadding.top + canvasPadding.bottom, presentationBounds.height)
        surface.renderCapacity.setSize(canvasWidth, canvasHeight)
        val preferredCanvas = IslandPlacement.bounds(screen, IslandPlacement.anchorPoint(presentationBounds, placementAnchor),
            canvasWidth, canvasHeight, placementAnchor)
        val bounds = if (stableTranslucentCanvas) {
            IslandPlacement.stableCanvasBounds(screen, presentationBounds, preferredCanvas, window.bounds)
        } else presentationBounds
        val resized = window.width != bounds.width || window.height != bounds.height
        if (window.bounds != bounds) window.bounds = bounds
        if (resized) window.validate()
        surface.setSize(bounds.width, bounds.height)
        panel.setBounds(islandBounds.x - bounds.x, islandBounds.y - bounds.y, islandBounds.width, islandBounds.height)
        panel.prepareBuffers(window.graphicsConfiguration.defaultTransform)
        val hoverRegion = java.awt.geom.AffineTransform.getTranslateInstance(
            islandBounds.x.toDouble(), islandBounds.y.toDouble()
        ).createTransformedShape(IslandGeometry.silhouette(panel.width, panel.height, settings.notch,
            settings.cornerRoundness))
        surface.hoverPose = hoverVisibility.update(
            hoverEnabled, mouse, hoverRegion, dt,
            !performance.animateLayout, settings.notch, show = showContent)
        panel.hoverSettled = surface.hoverPose.fullyShown
        compositorGlass?.let { glass ->
            if (!surface.hoverPose.fullyHidden && glass.supported && performance.renderLiquidGlass &&
                settings.backgroundStyle == IslandBackgroundStyle.LIQUID_GLASS) {
                val frame = surface.hoverFrame()
                val shape = java.awt.geom.AffineTransform.getTranslateInstance(panel.x.toDouble(), panel.y.toDouble())
                    .createTransformedShape(frame.shape)
                glass.update(window, settings, shape, listOf(panel.bounds, frame.maskKey), frame.opacity)
            } else glass.deactivate()
            panel.compositorGlass = glass.active
        }
        panel.updateProgressTransition(dt)
        panel.doLayout()
        val inputClickThrough = !showContent || clickThrough || !surface.hoverPose.fullyShown
        inputRegion?.let { input ->
            val scale = window.graphicsConfiguration.defaultTransform
            val shape = if (inputClickThrough) Rectangle() else scale.createTransformedShape(surface.inputRegion())
            input.update(window, shape, listOf(panel.bounds, settings.notch, settings.cornerRoundness,
                placementAnchor, scale.scaleX, scale.scaleY, inputClickThrough))
        }
        if (!window.isVisible) {
            window.isVisible = true
            nextTopmostCheck = 0
        }
        spectrumCapture?.update(settings, snap.playing, surface.hoverPose, now)
        if (showContent && now >= nextTopmostCheck) {
            val wasAvailable = topmostAvailable
            try { topmostAvailable = native.reinforceTopmost(window) }
            catch (error: Exception) {
                IslandLog.failure("IslandWindow", "topmost.failed", error)
                topmostAvailable = false
                if (wasAvailable) report(error)
            }
            if (!wasAvailable && topmostAvailable) IslandLog.event("window", "topmost.recovered")
            nextTopmostCheck = now + if (topmostAvailable) performance.topmostCheckIntervalNs
                else performance.topmostRetryIntervalNs
        }
        if (nativeAvailable && clickThroughApplied != inputClickThrough) {
            try { native.clickThrough(window, inputClickThrough); clickThroughApplied = inputClickThrough }
            catch (error: Exception) {
                IslandLog.failure("IslandWindow", "caught.error", error); nativeAvailable = false; report(error) }
        }
        if (renderer.active) renderer.draw()
        else if (Platform.isLinux()) {
            // The isolated Linux JVM uses XRender, and publishes one complete buffered frame.
            // Never clear the on-screen drawable or reshape it during layout animation.
            window.graphics?.let { graphics ->
                try { window.paint(graphics) } finally { graphics.dispose() }
            }
        } else surface.repaint()
        sampleWindow(snap, when {
            systemHidden != null -> systemHidden
            playerHidden -> "host_player_foreground"
            paused -> "pausing"
            hoverVisibility.hoverHidden -> "hover_hidden"
            else -> "visible"
        }, if (hoverEnabled) mouse != null else null)
        val displayInterval = displayFrameInterval(device, performance)
        frameInterval = when {
            hoverVisibility.hoverHidden -> performance.hiddenPointerIntervalNs
            press != null || !performance.animateLayout -> displayInterval
            hoverVisibility.animating || expandedMotion.animating || panel.progressAnimating -> displayInterval
            !snap.playing && panel.transition >= 1 && width == desired.width.toDouble() && height == desired.height.toDouble() ->
                maxOf(displayInterval, 50_000_000L)
            else -> displayInterval
        }
        surface.frameBudgetNs = frameInterval
    }

    private fun displayFrameInterval(device: GraphicsDevice, profile: PerformanceProfile): Long =
        frameClock.interval(device, profile, liquidGlass = Platform.isWindows() && renderer.active &&
            settings.backgroundStyle == IslandBackgroundStyle.LIQUID_GLASS)

    private fun sampleWindow(snapshot: PlaybackSnapshot, reason: String, pointerValid: Boolean? = null) {
        diagnostics.sample(window, reason, settings.performance, presentedFrames, renderer.cropRequests,
            renderer::diagnosticState, nativeAvailable && native.supportsClickThrough || inputRegion != null,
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
        if (closed || !active()) return
        frameScheduler.schedule({
            if (closed || !active()) return@schedule
            val submitted = System.nanoTime()
            SwingUtilities.invokeLater {
                IslandLog.guard("IslandWindow", "invokeLater.callback_failed") {
                    if (closed || !active()) return@invokeLater
                    queueLatency.record(System.nanoTime() - submitted, frameInterval, settings.performance)
                    try {
                        tick()
                        if (frameFailed) {
                            frameFailed = false
                            IslandLog.event("window", "frame_tick.recovered")
                        }
                    }
                    catch (error: Throwable) {
                        IslandLog.failure("IslandWindow", "frame_tick.failed", error)
                        frameFailed = true
                        frameInterval = settings.performance.diagnosticSampleIntervalNs
                        report(error)
                    }
                    finally { scheduleNextFrame() }
                }
            }
        }, frameClock.delay(frameInterval), TimeUnit.NANOSECONDS)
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
        release("scheduler") { frameScheduler.shutdownNow() }
        release("spectrum") { spectrumCapture?.stop() }
        release("systemUi") { systemUi?.close() }
        release("metrics") { tickLatency.close(); queueLatency.close(); surface.closeDiagnostics(); diagnostics.close() }
        release("renderer") { renderer.close() }
        release("panel") { panel.close() }
        release("menu") { menu.close() }
        release("glass") { compositorGlass?.close() }
        release("pointerPresence") { pointerPresence?.close() }
        release("globalPointer") { globalPointer?.close() }
        release("inputRegion") { inputRegion?.close() }
        release("frame") { window.releaseFrame() }
        release("peer") { window.dispose() }
    }
}
