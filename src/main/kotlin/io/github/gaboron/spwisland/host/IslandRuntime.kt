// SPDX-License-Identifier: GPL-3.0-only
@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)
package io.github.gaboron.spwisland.host

import com.xuncorp.spw.workshop.api.WorkshopApi
import io.github.gaboron.spwisland.core.AuthoritativeTrackIdentity
import io.github.gaboron.spwisland.core.PlaybackTimeline
import io.github.gaboron.spwisland.core.performance
import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.diagnostics.DiagnosticLatency
import io.github.gaboron.spwisland.ui.*
import io.github.gaboron.spwisland.platform.ProcessSpectrum
import io.github.gaboron.spwisland.platform.WindowsApplicationData
import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import io.github.gaboron.spwisland.ui.WindowsFontPicker
import javax.swing.SwingUtilities
import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.telemetry.TelemetryService

class IslandRuntime(
    private val pluginVersion: String = "unknown",
    private val spwVersion: String = "unknown",
    private val spwChannel: String = "other"
) : AutoCloseable {
    val timeline = PlaybackTimeline()
    @Volatile private var diagnosticProfile = PerformanceProfile.STANDARD
    private val positionLatency = DiagnosticLatency("callback.position")
    private val lineLatency = DiagnosticLatency("callback.line")
    private fun needsPlayback() = settings.read().let { it.enabled || it.obsEnabled }
    private val metadata = TrackMetadataLoader(timeline, performance = { settings.read().performance },
        enabled = ::needsPlayback)
    private val lyricsResolver = LyricsTranslationResolver(timeline,
        performance = { settings.read().performance }, enabled = ::needsPlayback)
    private val trackLock = Any()
    private var currentMediaTrackId = -1L to ""
    private val external = ExternalPlaybackSession(timeline, { settings.read().performance }, ::needsPlayback) {
        metadata.recoverMissingTrack(allowIdle = true)
        metadata.observeCurrent(force = true)
    }
    fun trackChanged(track: io.github.gaboron.spwisland.core.Track,
                     item: com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem? = null) {
        IslandLog.event("playback", "track.changed")
        metadata.load(track, item)
        val generation = timeline.trackGeneration()
        synchronized(trackLock) { currentMediaTrackId = generation to item?.id.orEmpty() }
        lyricsResolver.cancel()
        playbackQueue.trackChanged()
    }
    fun stateChanged(value: io.github.gaboron.spwisland.core.PlaybackStatus) {
        timeline.stateChanged(value)
        metadata.recoverMissingTrack()
        metadata.observeCurrent()
    }
    fun playingChanged(value: Boolean) {
        timeline.playingChanged(value)
        metadata.recoverMissingTrack()
        metadata.observeCurrent()
    }
    fun positionChanged(value: Long) {
        val started = System.nanoTime()
        try {
            timeline.positionChanged(value)
            metadata.recoverMissingTrack()
            metadata.observeCurrent()
        } finally { positionLatency.record(System.nanoTime() - started, 0, diagnosticProfile) }
    }
    fun seekChanged(value: Long) {
        timeline.seek(value)
    }
    fun lineChanged(line: io.github.gaboron.spwisland.core.LyricLine?) {
        val started = System.nanoTime()
        try { timeline.lineChanged(line) }
        finally { lineLatency.record(System.nanoTime() - started, 0, diagnosticProfile) }
    }
    fun lyricsChanged(lines: List<io.github.gaboron.spwisland.core.LyricLine>) {
        IslandLog.event("playback", "lyrics.document_changed", mapOf("lines" to lines.size))
        val update = timeline.lyricsChanged(lines)
        if (update != null && update.rawLines.isNotEmpty() && needsPlayback()) {
            val mediaId = synchronized(trackLock) {
                currentMediaTrackId.takeIf { it.first == update.trackGeneration }?.second.orEmpty()
            }
            lyricsResolver.resolve(update) {
                val snapshot = timeline.snapshot()
                snapshot.track?.let { track ->
                    AuthoritativeTrackIdentity.host(
                        trackId = mediaId.ifBlank { track.playbackId },
                        path = track.path,
                        title = track.title,
                        artist = track.artist,
                        durationMs = snapshot.metadata.durationMs,
                    )
                }
            }
        } else {
            lyricsResolver.cancel()
        }
    }
    private val ui = IslandUiLifecycle(::createWindow, ::report)
    private val spectrum = ProcessSpectrum(::notifySpectrumFallback)
    private var desktopAudio = false
    private var obsAudio = false
    @Synchronized private fun requestSpectrum(desktop: Boolean, enabled: Boolean) {
        if (desktop) desktopAudio = enabled else obsAudio = enabled
        spectrum.setEnabled(desktopAudio || obsAudio)
    }
    private val obs = ObsOutput(external::snapshot, spectrum, { requestSpectrum(false, it) }, ::report)
    @Volatile private var closed = false
    @Volatile private var playerVisibility: HostPlayerVisibility? = null
    private val settings = IslandLog.timed("runtime.settings.construct") {
        HostSettings(WorkshopApi.manager.createConfigManager()) {
            applyRuntimeSettings()
            if (!closed) ui.reload()
        }
    }
    private val fontPicker = WindowsFontPicker({ family, weight ->
        safely {
            settings.setFont(family, weight)
        }
    }, ::report)
    private val shortcut = IslandShortcut(
        toggle = { safely { settings.set("enabled", !settings.read().enabled) } },
        raise = ::raiseIsland
    )
    private val volume = HostVolumeControl(::report)
    private val playbackQueue = HostPlaybackQueue({ settings.read() }, { external.current == null },
        timeline::playbackModeChanged, ::report)
    fun start() {
        playerVisibility = HostPlayerVisibility({ settings.read() }) { if (!closed) ui.reload() }
            .also { it.refresh() }
        IslandLog.timed("runtime.settings.apply") { applyRuntimeSettings() }
        IslandLog.timed("runtime.shortcut.register") { shortcut.start() }
        IslandLog.timed("runtime.metadata.enqueue") { metadata.start() }
        external.start()
        playbackQueue.refresh()
        IslandLog.timed("runtime.ui.enqueue") {
            ui.start()
        }
        if (TelemetryConsentPolicy.shouldPromptOnStartup(settings.read())) {
            ui.showPrivacyDialog()
        }
    }
    private fun createWindow(): IslandWindow = IslandWindow(external, settings, playbackActions(), ::report,
        spectrum::levels, spectrum::usesSyntheticFallback, { spectrum.status }, active = { !closed },
        hostPlayerForeground = { playerVisibility?.hidden == true },
        setSpectrumEnabled = { requestSpectrum(true, it) })

    private fun playbackActions(): PlaybackActions = object : PlaybackActions {
        override fun previous() = safely("playback.previous") {
            val track = external.current
            if (track != null) check(external.client.control(track, "previous")) {
                "外部来源未接受上一曲操作，请确认当前歌曲和来源能力。"
            } else WorkshopApi.playback.previous()
        }
        override fun toggle() = safely("playback.toggle") {
            val track = external.current
            if (track != null) check(external.client.control(track, if (external.snapshot().playing) "pause" else "play")) {
                "外部来源未接受播放操作，请确认当前歌曲和来源能力。"
            }
            else if (timeline.snapshot().playing) WorkshopApi.playback.pause() else WorkshopApi.playback.play()
        }
        override fun next() = safely("playback.next") {
            val track = external.current
            if (track != null) check(external.client.control(track, "next")) {
                "外部来源未接受下一曲操作，请确认当前歌曲和来源能力。"
            } else WorkshopApi.playback.next()
        }
        override fun seek(positionMs: Long) = safely("playback.seek") {
            val track = external.current
            if (track == null) {
                WorkshopApi.playback.seekTo(positionMs)
                timeline.seek(positionMs)
            } else {
                check(external.client.seek(track, positionMs)) { "外部来源未接受跳转，请确认当前歌曲和来源能力。" }
                external.seekPreview(track, positionMs)
            }
        }
        override fun cyclePlaybackMode() = safely("playback.mode") {
            val track = external.current
            if (track == null) playbackQueue.cycle()
            else track.playbackMode?.let { mode ->
                val value = externalModes.values.indexOf(mode.next()).toLong()
                check(external.client.control(track, "mode", value)) { "外部音源未接受播放模式切换。" }
            }
        }
        override fun showQueue(visible: Boolean) = playbackQueue.show(visible)
        override fun queueSnapshot() = playbackQueue.snapshot
        override fun playQueueEntry(id: String) = playbackQueue.play(id)
        override fun adjustVolume(delta: Double, completed: (Double?) -> Unit) {
            if (external.current == null) volume.adjust(delta, completed)
            else completed(external.changeVolume(delta, absolute = false))
        }
        override fun setVolume(value: Double, completed: (Double?) -> Unit) {
            if (external.current == null) volume.set(value, completed)
            else completed(external.changeVolume(value, absolute = true))
        }
    }
    private fun applyRuntimeSettings() {
        if (closed) return
        val current = settings.read()
        playerVisibility?.refresh()
        playbackQueue.refresh()
        obs.configure(current)
        diagnosticProfile = current.performance
        IslandLog.cadence(current.performance.diagnosticSampleIntervalNs, current.performance.performanceReportIntervalNs)
        val wasEnabled = TelemetryService.shared.isEnabled
        TelemetryService.shared.configure(
            optIn = current.telemetryEnabled,
            performance = current.performance,
            pluginVersion = pluginVersion,
            spwVersion = spwVersion,
            spwChannel = spwChannel
        )
        if (current.telemetryEnabled) {
            if (!wasEnabled) TelemetryService.shared.recordLaunch()
            TelemetryService.shared.recordSettings(current)
        }
    }
    private fun raiseIsland() = safely("shortcut.raise") {
        if (!settings.read().enabled) settings.set("enabled", true)
        ui.raise()
    }
    fun recover() = safely("window.recover") {
        settings.set("auto_hide_on_hover", false); settings.set("click_through", false)
        settings.set("hide_spw_player_foreground", false)
        settings.set("enabled", true); settings.resetPosition()
        IslandLog.event("window", "recovery.settings_applied", mapOf(
            "source" to "spw_settings", "presentationVerified" to false))
    }
    fun resetSettings() = safely { settings.resetAll() }
    fun about() {
        if (closed) return
        ui.about()
    }
    fun showPrivacyDialog() {
        if (closed) return
        ui.showPrivacyDialog()
    }
    fun chooseFont() {
        if (!closed) fontPicker.show(settings.read())
    }

    fun openObs() = safely("obs.script") {
        val directory = WindowsApplicationData.local()
            .resolve("SPW Island/OBS")
        Files.createDirectories(directory)
        checkNotNull(javaClass.getResourceAsStream("/spw-island.lua")).use {
            Files.copy(it, directory.resolve("spw-island.lua"), StandardCopyOption.REPLACE_EXISTING)
        }
        Desktop.getDesktop().open(directory.toFile())
    }

    fun openSource() = openProjectLink(ProjectLinks::openSource)
    fun openFeedback() = openProjectLink(ProjectLinks::openFeedback)
    fun openSponsor() = openProjectLink(ProjectLinks::openSponsor)

    private fun openProjectLink(open: () -> Unit) {
        SwingUtilities.invokeLater {
            IslandLog.guard("IslandRuntime", "invokeLater.callback_failed") {
                if (!closed) safely(block = open)
            }
        }
    }
    private fun safely(name: String = "operation", block: () -> Unit) {
        if (closed) return
        val operation = IslandLog.operation("runtime", name)
        try { block(); operation.close() }
        catch (error: Exception) { operation.failed(error); report(error) }
    }
    private fun report(error: Throwable) {
        IslandLog.failure("runtime", "operation.failed", error)
        if (closed) return
        IslandLog.attempt("IslandRuntime", "report.attempt1") { WorkshopApi.ui.toast(error.message ?: "词岛操作失败", WorkshopApi.Ui.ToastType.Error) }
    }
    private fun notifySpectrumFallback(message: String) {
        if (closed) return
        IslandLog.attempt("IslandRuntime", "notifySpectrumFallback.attempt2") { WorkshopApi.ui.toast(message, WorkshopApi.Ui.ToastType.Warning) }
    }
    override fun close() {
        if (closed) return
        closed = true
        positionLatency.close(); lineLatency.close()
        ui.close()
        listOfNotNull(obs, playbackQueue, external, playerVisibility, shortcut, volume, fontPicker, lyricsResolver, metadata, settings, spectrum).forEach { resource ->
            try { IslandLog.timed("runtime.close.${resource.javaClass.simpleName}") { resource.close() } } catch (error: Throwable) {
                IslandLog.failure("IslandRuntime", "caught.error", error); report(error) }
        }
        TelemetryService.shared.stop()
    }
}
