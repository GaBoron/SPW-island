// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.telemetry

import io.github.gaboron.spwisland.core.IslandBackgroundStyle
import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.PerformanceProfile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Privacy-first, opt-in telemetry collector and daily UTC aggregator.
 * - Default OFF; turning OFF stops collection immediately and deletes install ID and queued reports.
 * - Never blocks render, playback, or plugin startup threads.
 * - Never sends network requests when no endpoint is configured.
 * - Any internal failure is silently dropped so it can never affect SPW or the island UI.
 */
internal class TelemetryService(
    private val store: TelemetryStore = TelemetryStore(),
    endpointRaw: String = loadConfiguredEndpoint(),
    private val transportFactory: (String) -> TelemetryTransport = ::HttpTelemetryTransport,
    private val clockEpochMs: () -> Long = System::currentTimeMillis
) {
    private val endpoint = TelemetryNormalizer.sanitizeEndpoint(endpointRaw)
    @Volatile private var transport: TelemetryTransport? = null
    private val enabled = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    @Volatile private var profile: PerformanceProfile = PerformanceProfile.STANDARD

    private val lock = Any()
    private var identity: TelemetryIdentity? = null
    private var activeDayUtc: String = todayUtc()
    private var seq: Int = 1
    private var env = TelemetryEnvironment()
    private val launches = AtomicInteger(0)
    private val uptimeRemainderMs = AtomicLong(0L)
    private val uptimeSec = AtomicLong(0L)
    private val visibleRemainderMs = AtomicLong(0L)
    private val visibleSec = AtomicLong(0L)
    private var featuresEnabled = 0
    private var featuresUsed = 0
    private val initMs = AtomicLong(0L)
    private val firstFrameMs = AtomicLong(0L)
    private val normalHistogram = TelemetryHistogram()
    private val glassHistogram = TelemetryHistogram()
    private val errors = linkedMapOf<String, Int>()
    private val fallbacks = linkedMapOf<String, Int>()
    private var lastTickEpochMs = 0L
    private var lastFlushEpochMs = 0L
    private var faultSentToday = false

    @Volatile private var executor: ScheduledExecutorService? = null

    val isEnabled: Boolean get() = enabled.get()
    val hasEndpoint: Boolean get() = endpoint.isNotEmpty()
    val currentInstallId: String? get() = synchronized(lock) { identity?.id }

    /** Start or reconfigure telemetry on plugin start or settings reload. Never blocks caller on I/O. */
    fun configure(
        optIn: Boolean,
        performance: PerformanceProfile,
        pluginVersion: String? = null,
        spwVersion: String? = null,
        spwChannel: String? = null
    ) {
        profile = performance
        if (pluginVersion != null || spwVersion != null || spwChannel != null) {
            synchronized(lock) {
                env = env.copy(
                    pluginVersion = pluginVersion?.let(TelemetryNormalizer::normalizeVersion) ?: env.pluginVersion,
                    spwVersion = spwVersion?.let(TelemetryNormalizer::normalizeVersion) ?: env.spwVersion,
                    channel = spwChannel?.let(TelemetryNormalizer::normalizeChannel) ?: env.channel,
                    os = TelemetryNormalizer.normalizeOs(
                        System.getProperty("os.name"),
                        System.getProperty("os.version")
                    )
                )
            }
        }
        if (!optIn) {
            disableAndPurge()
            return
        }
        if (enabled.compareAndSet(false, true)) {
            ensureExecutor().execute { safeRun { initializeEnabledSession() } }
        } else if (started.compareAndSet(false, true)) {
            ensureExecutor().execute { safeRun { initializeEnabledSession() } }
        }
    }

    fun recordLaunch() {
        if (!enabled.get()) return
        launches.incrementAndGet()
    }

    fun recordInitDurationMs(ms: Long) {
        if (!enabled.get() || ms < 0L) return
        val clamped = ms.coerceAtMost(600_000L)
        initMs.accumulateAndGet(clamped) { prev, next -> if (prev == 0L || next > prev) next else prev }
    }

    fun recordFirstFrameMs(ms: Long) {
        if (!enabled.get() || ms < 0L) return
        val clamped = ms.coerceAtMost(600_000L)
        firstFrameMs.compareAndSet(0L, clamped)
    }

    fun recordSettings(settings: IslandSettings, actuallyUsedMask: Int = 0) {
        if (!enabled.get()) return
        var mask = 0
        if (settings.backgroundStyle == IslandBackgroundStyle.LIQUID_GLASS) mask = mask or TelemetryFeatures.LIQUID_GLASS
        if (settings.backgroundStyle == IslandBackgroundStyle.GAUSSIAN_BLUR) mask = mask or TelemetryFeatures.GAUSSIAN_BLUR
        if (settings.backgroundStyle == IslandBackgroundStyle.ARTWORK_FLOW) mask = mask or TelemetryFeatures.ARTWORK_FLOW
        if (settings.sideContent.showsSpectrum) mask = mask or TelemetryFeatures.SPECTRUM
        if (settings.karaoke) mask = mask or TelemetryFeatures.KARAOKE
        if (settings.forceKaraoke) mask = mask or TelemetryFeatures.FORCE_KARAOKE
        if (settings.experimentalMultiLine) mask = mask or TelemetryFeatures.MULTI_LINE
        if (settings.autoHideOnHover) mask = mask or TelemetryFeatures.AUTO_HIDE_HOVER
        if (settings.controlPlaybackQueue) mask = mask or TelemetryFeatures.PLAYBACK_QUEUE
        if (settings.lowPerformance) mask = mask or TelemetryFeatures.LOW_PERFORMANCE
        synchronized(lock) {
            featuresEnabled = mask
            featuresUsed = featuresUsed or actuallyUsedMask
        }
    }

    fun markFeatureUsed(bit: Int) {
        if (!enabled.get()) return
        synchronized(lock) { featuresUsed = featuresUsed or bit }
    }

    fun recordEnvironment(
        gpuRaw: String? = null,
        refreshHz: Int? = null,
        dpiPercent: Int? = null,
        hdr: Boolean? = null,
        renderBackendRaw: String? = null,
        capturePathRaw: String? = null
    ) {
        if (!enabled.get()) return
        synchronized(lock) {
            env = env.copy(
                gpu = gpuRaw?.let(TelemetryNormalizer::normalizeGpu)?.takeIf { it != "unknown" } ?: env.gpu,
                refreshHz = refreshHz?.takeIf { it in 24..1000 } ?: env.refreshHz,
                dpiPercent = dpiPercent?.takeIf { it in 50..600 } ?: env.dpiPercent,
                hdr = hdr ?: env.hdr,
                renderBackend = renderBackendRaw?.let(TelemetryNormalizer::normalizeRenderBackend)
                    ?.takeIf { it != "unknown" } ?: env.renderBackend,
                capturePath = capturePathRaw?.let(TelemetryNormalizer::normalizeCapturePath) ?: env.capturePath
            )
        }
    }

    /** Zero-allocation hot-path frame recording; skips active sampling under LOW performance profile. */
    fun recordFrame(
        frameTimeNs: Long,
        frameBudgetNs: Long,
        activeIntervalNs: Long,
        glassMode: Boolean,
        sampleEligible: Boolean
    ) {
        if (!enabled.get() || !sampleEligible || !profile.collectTelemetryFrameHistograms) return
        if (glassMode) {
            glassHistogram.record(frameTimeNs, frameBudgetNs, activeIntervalNs)
        } else {
            normalHistogram.record(frameTimeNs, frameBudgetNs, activeIntervalNs)
        }
    }

    fun recordVisibilityTick(isVisible: Boolean) {
        if (!enabled.get()) return
        val now = clockEpochMs()
        val delta = synchronized(lock) {
            val prev = lastTickEpochMs
            lastTickEpochMs = now
            if (prev == 0L) 0L else (now - prev).coerceIn(0L, 10_000L)
        }
        if (delta <= 0L) return
        val upTotal = uptimeRemainderMs.addAndGet(delta)
        if (upTotal >= 1000L) {
            uptimeSec.addAndGet(upTotal / 1000L)
            uptimeRemainderMs.addAndGet(-(upTotal / 1000L) * 1000L)
        }
        if (isVisible) {
            val visTotal = visibleRemainderMs.addAndGet(delta)
            if (visTotal >= 1000L) {
                visibleSec.addAndGet(visTotal / 1000L)
                visibleRemainderMs.addAndGet(-(visTotal / 1000L) * 1000L)
            }
        }
    }

    fun recordError(error: TelemetryError) {
        if (!enabled.get()) return
        synchronized(lock) {
            errors[error.key] = ((errors[error.key] ?: 0) + 1).coerceAtMost(10_000)
        }
        if (error.severe) {
            ensureExecutor().execute { safeRun { maybeSendSevereFault(error) } }
        }
    }

    fun recordFallback(fallback: TelemetryFallback) {
        if (!enabled.get()) return
        synchronized(lock) {
            fallbacks[fallback.key] = ((fallbacks[fallback.key] ?: 0) + 1).coerceAtMost(10_000)
        }
    }

    /** Checkpoint current day locally and flush completed previous-day reports asynchronously. */
    fun flushAsync(forceCheckpoint: Boolean = false) {
        if (!enabled.get()) return
        ensureExecutor().execute { safeRun { performMaintenance(forceCheckpoint) } }
    }

    /** Shut down background executor cleanly when the plugin stops. Never blocks host shutdown. */
    fun stop() {
        val currentExec = executor
        if (enabled.get() && currentExec != null) {
            safeRun {
                currentExec.execute { safeRun { performMaintenance(forceCheckpoint = true, sendNetwork = false) } }
            }
        }
        synchronized(this) {
            executor?.shutdown()
            executor = null
            started.set(false)
        }
    }

    /** Opt-out handler: immediately stop collecting, cancel background work, wipe ID and queued data. */
    fun disableAndPurge() {
        enabled.set(false)
        started.set(false)
        synchronized(lock) {
            identity = null
            clearCountersLocked(todayUtc())
            lastTickEpochMs = 0L
            faultSentToday = false
        }
        val old = synchronized(this) {
            executor.also { executor = null }
        }
        old?.shutdownNow()
        safeRun { store.purgeAll() }
    }

    /** Visible for deterministic unit tests. */
    internal fun performMaintenance(forceCheckpoint: Boolean = false, sendNetwork: Boolean = true) {
        if (!enabled.get()) return
        val now = clockEpochMs()
        val today = utcDayOf(now)
        val id = synchronized(lock) {
            identity ?: store.loadOrCreateIdentity(today).also { identity = it }
        }
        var shouldSave = forceCheckpoint || (now - lastFlushEpochMs >= profile.telemetryFlushIntervalMs)
        synchronized(lock) {
            if (activeDayUtc < today) {
                val sealed = snapshotLocked(id)
                if (sealed.launches > 0 || sealed.uptimeSec > 0 || sealed.visibleSec > 0 ||
                    !sealed.normalPerf.isEmpty || !sealed.glassPerf.isEmpty ||
                    sealed.errors.isNotEmpty() || sealed.fallbacks.isNotEmpty()
                ) {
                    store.enqueue(sealed.dayUtc, sealed.seq, sealed.toCompactJson())
                }
                clearCountersLocked(today)
                faultSentToday = store.wasFaultSent(today)
                shouldSave = true
            }
            if (shouldSave) {
                store.saveCurrent(snapshotLocked(id))
                lastFlushEpochMs = now
            }
        }
        if (sendNetwork && endpoint.isNotEmpty()) {
            drainQueue(now, today)
        }
    }

    private fun initializeEnabledSession() {
        val now = clockEpochMs()
        val today = utcDayOf(now)
        val loadedId = store.loadOrCreateIdentity(today)
        val saved = store.loadCurrent()
        synchronized(lock) {
            identity = loadedId
            faultSentToday = store.wasFaultSent(today)
            if (saved != null && saved.installId == loadedId.id) {
                if (saved.dayUtc < today) {
                    store.enqueue(saved.dayUtc, saved.seq, saved.toCompactJson())
                    clearCountersLocked(today)
                } else if (saved.dayUtc == today) {
                    activeDayUtc = today
                    seq = (saved.seq + 1).coerceAtMost(1000)
                    launches.addAndGet(saved.launches)
                    uptimeSec.addAndGet(saved.uptimeSec)
                    visibleSec.addAndGet(saved.visibleSec)
                    featuresEnabled = featuresEnabled or saved.featuresEnabled
                    featuresUsed = featuresUsed or saved.featuresUsed
                    if (initMs.get() == 0L) initMs.set(saved.initMs)
                    if (firstFrameMs.get() == 0L) firstFrameMs.set(saved.firstFrameMs)
                    normalHistogram.mergeFrom(saved.normalPerf)
                    glassHistogram.mergeFrom(saved.glassPerf)
                    saved.errors.forEach { (k, v) -> errors[k] = ((errors[k] ?: 0) + v).coerceAtMost(10_000) }
                    saved.fallbacks.forEach { (k, v) -> fallbacks[k] = ((fallbacks[k] ?: 0) + v).coerceAtMost(10_000) }
                }
            } else {
                activeDayUtc = today
            }
        }
        performMaintenance(forceCheckpoint = true, sendNetwork = endpoint.isNotEmpty())
    }

    private fun maybeSendSevereFault(error: TelemetryError) {
        if (!enabled.get() || endpoint.isEmpty()) return
        val now = clockEpochMs()
        val today = utcDayOf(now)
        if (now < store.readBackoffUntilMs()) return
        val shouldSend = synchronized(lock) {
            if (faultSentToday || store.wasFaultSent(today)) false
            else {
                faultSentToday = true
                true
            }
        }
        if (!shouldSend) return
        val id = synchronized(lock) { identity ?: store.loadOrCreateIdentity(today).also { identity = it } }
        val payload = TelemetryFaultReport(
            installId = id.id,
            dayUtc = today,
            errorCode = error.key,
            env = synchronized(lock) { env }
        ).toCompactJson()
        val result = getTransport().send("/v1/fault", payload)
        when (result) {
            is TelemetrySendResult.Accepted,
            is TelemetrySendResult.ClientRejected -> store.markFaultSent(today)
            is TelemetrySendResult.RateLimited -> {
                synchronized(lock) { faultSentToday = false }
                store.writeBackoffUntilMs(now + result.retryAfterSeconds * 1000L)
            }
            is TelemetrySendResult.BudgetStopped -> {
                synchronized(lock) { faultSentToday = false }
                store.writeBackoffUntilMs(now + result.retryAfterSeconds * 1000L)
            }
            is TelemetrySendResult.TransientFailure -> {
                synchronized(lock) { faultSentToday = false }
            }
        }
    }

    private fun drainQueue(nowMs: Long, todayUtc: String) {
        if (nowMs < store.readBackoffUntilMs()) return
        val sender = getTransport()
        val pending = store.listQueue()
        for (item in pending) {
            if (!enabled.get()) return
            // Normal reports are sent once the UTC day has completed.
            if (item.dayUtc >= todayUtc) continue
            if (item.nextRetryEpochMs > nowMs) continue
            when (val result = sender.send("/v1/report", item.payloadJson)) {
                is TelemetrySendResult.Accepted,
                is TelemetrySendResult.ClientRejected -> store.removeQueued(item.dayUtc)
                is TelemetrySendResult.RateLimited -> {
                    store.writeBackoffUntilMs(nowMs + result.retryAfterSeconds * 1000L)
                    return
                }
                is TelemetrySendResult.BudgetStopped -> {
                    store.writeBackoffUntilMs(nowMs + result.retryAfterSeconds * 1000L)
                    return
                }
                is TelemetrySendResult.TransientFailure -> {
                    val nextAttempt = item.attempts + 1
                    val backoffMs = (15L * 60L * 1000L) shl (nextAttempt - 1).coerceAtMost(4)
                    store.updateQueueRetry(item.dayUtc, nextAttempt, nowMs + backoffMs)
                }
            }
        }
    }

    private fun snapshotLocked(id: TelemetryIdentity): TelemetryDailyReport = TelemetryDailyReport(
        installId = id.id,
        dayUtc = activeDayUtc,
        seq = seq,
        isNew = activeDayUtc == id.firstDayUtc,
        env = env,
        launches = launches.get(),
        uptimeSec = uptimeSec.get(),
        visibleSec = visibleSec.get(),
        featuresEnabled = featuresEnabled,
        featuresUsed = featuresUsed,
        initMs = initMs.get(),
        firstFrameMs = firstFrameMs.get(),
        normalPerf = normalHistogram.snapshot(),
        glassPerf = glassHistogram.snapshot(),
        errors = errors.toMap(),
        fallbacks = fallbacks.toMap()
    )

    private fun clearCountersLocked(newDayUtc: String) {
        activeDayUtc = newDayUtc
        seq = 1
        launches.set(0)
        uptimeRemainderMs.set(0L)
        uptimeSec.set(0L)
        visibleRemainderMs.set(0L)
        visibleSec.set(0L)
        featuresUsed = 0
        initMs.set(0L)
        firstFrameMs.set(0L)
        normalHistogram.clear()
        glassHistogram.clear()
        errors.clear()
        fallbacks.clear()
    }

    private fun getTransport(): TelemetryTransport =
        transport ?: synchronized(this) {
            transport ?: transportFactory(endpoint).also { transport = it }
        }

    private fun ensureExecutor(): ScheduledExecutorService =
        executor ?: synchronized(this) {
            executor ?: Executors.newSingleThreadScheduledExecutor { task ->
                Thread(task, "spw-island-telemetry").apply {
                    isDaemon = true
                    priority = Thread.MIN_PRIORITY
                    uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, _ -> }
                }
            }.also { exec ->
                exec.scheduleWithFixedDelay(
                    { safeRun { performMaintenance() } },
                    60L, 60L, TimeUnit.SECONDS
                )
                executor = exec
            }
        }

    private inline fun safeRun(block: () -> Unit) {
        try { block() } catch (_: Throwable) { /* Telemetry failures must never affect the host or plugin. */ }
    }

    companion object {
        val shared: TelemetryService by lazy { TelemetryService() }

        internal fun utcDayOf(epochMs: Long): String =
            Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC).toLocalDate().toString()

        private fun todayUtc(): String = LocalDate.now(ZoneOffset.UTC).toString()

        private fun loadConfiguredEndpoint(): String = runCatching {
            val props = Properties()
            TelemetryService::class.java.classLoader.getResourceAsStream("project.properties")?.use(props::load)
            props.getProperty("telemetry.endpoint", "")
        }.getOrDefault("")
    }
}
