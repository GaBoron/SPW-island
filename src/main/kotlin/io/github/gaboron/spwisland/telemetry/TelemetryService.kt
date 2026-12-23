// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.telemetry

import io.github.gaboron.spwisland.core.IslandBackgroundStyle
import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.platform.ProbedDisplayEnv
import io.github.gaboron.spwisland.platform.WindowsEnvironmentProbe
import java.time.Instant
import java.time.ZoneOffset
import java.util.Properties
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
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
    private val clockEpochMs: () -> Long = System::currentTimeMillis,
    private val displayProbe: () -> ProbedDisplayEnv = { WindowsEnvironmentProbe.probeDisplay() }
) {
    private val endpoint = TelemetryNormalizer.sanitizeEndpoint(endpointRaw)
    @Volatile private var transport: TelemetryTransport? = null
    private val enabled = AtomicBoolean(false)
    private val lifecycle = Any()
    @Volatile private var generation = 0L
    private var purgeScheduled = false
    @Volatile private var requestedEnabled = false
    @Volatile private var purgeRequired = false
    private var periodic: ScheduledFuture<*>? = null
    private var sendingThread: Thread? = null
    private var pendingFault = false
    @Volatile private var profile: PerformanceProfile = PerformanceProfile.STANDARD

    private val lock = Any()
    private var identity: TelemetryIdentity? = null
    private var activeDayUtc: String = utcDayOf(clockEpochMs())
    private var seq: Int = 1
    private var env = TelemetryEnvironment()
    @Volatile private var gpuSource = TelemetryGpuSource.UNKNOWN
    @Volatile private var renderBackendUnknown = true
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
    private var faultSentDay: String? = null
    private val executor = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "spw-island-telemetry").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.apply {
        removeOnCancelPolicy = true
        setKeepAliveTime(30L, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }

    val isEnabled: Boolean get() = enabled.get()
    val hasEndpoint: Boolean get() = endpoint.isNotEmpty()
    val currentInstallId: String? get() = synchronized(lock) { identity?.id }
    val needsRenderBackend: Boolean get() = enabled.get() && renderBackendUnknown
    val needsRenderGpu: Boolean get() = enabled.get() && gpuSource != TelemetryGpuSource.RENDERER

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
                        System.getProperty("os.version"),
                        WindowsEnvironmentProbe.readWindowsBuild()
                    )
                )
            }
        }
        if (!optIn) {
            disableAndPurge()
            return
        }
        synchronized(lifecycle) {
            if (requestedEnabled) return
            requestedEnabled = true
            val session = ++generation
            purgeScheduled = false
            synchronized(lock) {
                clearCountersLocked(utcDayOf(clockEpochMs()))
                identity = null
                lastTickEpochMs = 0L
                lastFlushEpochMs = 0L
                faultSentDay = null
                pendingFault = false
                enabled.set(!purgeRequired)
            }
            executor.execute { safeRun { initializeEnabledSession(session) } }
            periodic = executor.scheduleWithFixedDelay({
                safeRun { maintenance(session, false, true) }
            }, 60L, 60L, TimeUnit.SECONDS)
        }
    }

    fun recordLaunch() {
        if (!enabled.get()) return
        synchronized(lock) { if (enabled.get()) launches.incrementAndGet() }
    }

    fun recordInitDurationMs(ms: Long) {
        if (!enabled.get() || ms < 0L) return
        val clamped = ms.coerceAtMost(600_000L)
        synchronized(lock) {
            if (enabled.get()) initMs.accumulateAndGet(clamped) { prev, next -> if (prev == 0L || next > prev) next else prev }
        }
    }

    fun recordFirstFrameMs(ms: Long) {
        if (!enabled.get() || ms < 0L) return
        val clamped = ms.coerceAtMost(600_000L)
        synchronized(lock) { if (enabled.get()) firstFrameMs.compareAndSet(0L, clamped) }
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
            if (!enabled.get()) return
            featuresEnabled = mask
            featuresUsed = featuresUsed or actuallyUsedMask
        }
    }

    fun markFeatureUsed(bit: Int) {
        if (!enabled.get()) return
        synchronized(lock) { if (enabled.get()) featuresUsed = featuresUsed or bit }
    }

    fun recordEnvironment(
        gpuRaw: String? = null,
        refreshHz: Int? = null,
        dpiPercent: Int? = null,
        hdr: Boolean? = null,
        renderBackendRaw: String? = null,
        capturePathRaw: String? = null,
        gpuSource: TelemetryGpuSource = TelemetryGpuSource.RENDERER
    ) {
        if (!enabled.get()) return
        synchronized(lock) {
            if (!enabled.get()) return
            val nextGpu = resolveGpuUpdateLocked(gpuRaw, gpuSource)
            val nextBackend = renderBackendRaw?.let(TelemetryNormalizer::normalizeRenderBackend)
                ?.takeIf { it != "unknown" }
            val nextHz = refreshHz?.takeIf { it in 24..1000 }
            val nextDpi = dpiPercent?.takeIf { it in 50..600 }
            val nextCapture = capturePathRaw?.let(TelemetryNormalizer::normalizeCapturePath)
            if (nextGpu == null &&
                nextBackend == null &&
                (nextHz == null || nextHz == env.refreshHz) &&
                (nextDpi == null || nextDpi == env.dpiPercent) &&
                (hdr == null || hdr == env.hdr) &&
                (nextCapture == null || nextCapture == env.capturePath)
            ) return
            env = env.copy(
                gpu = nextGpu ?: env.gpu,
                refreshHz = nextHz ?: env.refreshHz,
                dpiPercent = nextDpi ?: env.dpiPercent,
                hdr = hdr ?: env.hdr,
                renderBackend = nextBackend ?: env.renderBackend,
                capturePath = nextCapture ?: env.capturePath
            )
            if (nextGpu != null) this.gpuSource = gpuSource
            if (nextBackend != null) renderBackendUnknown = false
        }
    }

    /** Only let a display-output probe fill `env.gpu` when no rendering adapter has been confirmed. */
    private fun resolveGpuUpdateLocked(raw: String?, source: TelemetryGpuSource): String? {
        if (source == TelemetryGpuSource.UNKNOWN || raw == null) return null
        if (source == TelemetryGpuSource.DISPLAY_PROBE && gpuSource == TelemetryGpuSource.RENDERER) return null
        return TelemetryNormalizer.normalizeGpu(raw).takeIf { it != "unknown" }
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
        synchronized(lock) {
            if (!enabled.get()) return
            if (glassMode) glassHistogram.record(frameTimeNs, frameBudgetNs, activeIntervalNs)
            else normalHistogram.record(frameTimeNs, frameBudgetNs, activeIntervalNs)
        }
    }

    fun recordVisibilityTick(isVisible: Boolean) {
        if (!enabled.get()) return
        val now = clockEpochMs()
        synchronized(lock) {
            if (!enabled.get()) return
            val prev = lastTickEpochMs
            lastTickEpochMs = now
            val delta = if (prev == 0L) 0L else (now - prev).coerceIn(0L, 10_000L)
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
    }

    fun recordError(error: TelemetryError) {
        if (!enabled.get()) return
        synchronized(lock) {
            if (!enabled.get()) return
            errors[error.key] = ((errors[error.key] ?: 0) + 1).coerceAtMost(10_000)
        }
        if (error.severe && hasEndpoint) synchronized(lifecycle) {
            if (!enabled.get() || pendingFault) return
            val session = generation
            if (synchronized(lock) { faultSentDay == utcDayOf(clockEpochMs()) }) return
            pendingFault = true
            executor.execute {
                try { safeRun { maybeSendSevereFault(session, error) } }
                finally { synchronized(lifecycle) { if (generation == session) pendingFault = false } }
            }
        }
    }

    fun recordFallback(fallback: TelemetryFallback) {
        if (!enabled.get()) return
        synchronized(lock) {
            if (!enabled.get()) return
            fallbacks[fallback.key] = ((fallbacks[fallback.key] ?: 0) + 1).coerceAtMost(10_000)
        }
    }

    private fun active(session: Long): Boolean = enabled.get() && generation == session
    private fun wanted(session: Long): Boolean = requestedEnabled && generation == session

    /** Checkpoint current day locally and flush completed previous-day reports asynchronously. */
    fun flushAsync(forceCheckpoint: Boolean = false) {
        synchronized(lifecycle) {
            if (!enabled.get()) return
            val session = generation
            executor.execute { safeRun { maintenance(session, forceCheckpoint, true) } }
        }
    }

    /** Keep storage work serialized, including shutdown checkpoints and subsequent opt-out. */
    fun stop() {
        synchronized(lifecycle) {
            if (!requestedEnabled) return
            requestedEnabled = false
            val report = synchronized(lock) {
                val collecting = enabled.getAndSet(false)
                if (collecting) snapshotLocked(identity ?: TelemetryIdentity("", activeDayUtc)) else null
            }
            generation++
            periodic?.cancel(false)
            periodic = null
            sendingThread?.interrupt()
            val session = generation
            executor.execute { safeRun {
                if (purgeRequired || store.requiresPurge()) {
                    purgeRequired = true
                    purgeDisabledSession(session)
                } else report?.let(::saveStoppedReport)
            } }
        }
    }

    /** Stop collection immediately; serialize purge after all previous storage work. */
    fun disableAndPurge() {
        synchronized(lifecycle) {
            if (!requestedEnabled && purgeScheduled) return
            requestedEnabled = false
            purgeRequired = true
            synchronized(lock) {
                enabled.set(false)
                identity = null
                clearCountersLocked(utcDayOf(clockEpochMs()))
                lastTickEpochMs = 0L
                faultSentDay = null
            }
            val session = ++generation
            purgeScheduled = true
            periodic?.cancel(false)
            periodic = null
            sendingThread?.interrupt()
            executor.execute { safeRun { purgeDisabledSession(session) } }
        }
    }

    /** Deterministic barrier for tests; production callers use flushAsync. */
    internal fun awaitIdle() {
        executor.submit {}.get(10L, TimeUnit.SECONDS)
    }

    internal fun performMaintenance(forceCheckpoint: Boolean = false, sendNetwork: Boolean = true) {
        val session = generation
        executor.submit { maintenance(session, forceCheckpoint, sendNetwork) }.get(10L, TimeUnit.SECONDS)
    }

    private fun maintenance(session: Long, forceCheckpoint: Boolean, sendNetwork: Boolean) {
        if (!active(session)) return
        // A failed initializer must not permanently disable this session.
        if (synchronized(lock) { identity == null }) {
            initializeEnabledSession(session)
            return
        }
        val now = clockEpochMs()
        val today = utcDayOf(now)
        var sealed: TelemetryDailyReport? = null
        val current = synchronized(lock) {
            if (!active(session)) return
            val id = identity ?: return
            var shouldSave = forceCheckpoint || (now - lastFlushEpochMs >= profile.telemetryFlushIntervalMs)
            if (activeDayUtc < today) {
                val previous = snapshotLocked(id)
                if (previous.launches > 0 || previous.uptimeSec > 0 || previous.visibleSec > 0 ||
                    !previous.normalPerf.isEmpty || !previous.glassPerf.isEmpty ||
                    previous.errors.isNotEmpty() || previous.fallbacks.isNotEmpty()
                ) sealed = previous
                clearCountersLocked(today)
                shouldSave = true
            }
            if (shouldSave) {
                lastFlushEpochMs = now
                snapshotLocked(id)
            } else null
        }
        if (!active(session)) return
        sealed?.let { store.enqueue(it.dayUtc, it.seq, it.toCompactJson()) }
        current?.let(store::saveCurrent)
        if (sendNetwork && hasEndpoint && active(session)) drainQueue(session, now, today)
    }

    /**
     * A stop can precede identity initialization. The frozen snapshot belongs to that
     * session and is merged with the saved checkpoint on the serialized worker.
     */
    private fun saveStoppedReport(report: TelemetryDailyReport) {
        if (report.installId.isNotEmpty()) {
            store.saveCurrent(report)
            return
        }
        val id = store.loadOrCreateIdentity(report.dayUtc)
        val previous = store.loadCurrent()?.takeIf { it.installId == id.id }
        var checkpoint = report.copy(installId = id.id, isNew = report.dayUtc == id.firstDayUtc)
        if (previous != null) {
            if (previous.dayUtc < report.dayUtc) {
                store.enqueue(previous.dayUtc, previous.seq, previous.toCompactJson())
            } else if (previous.dayUtc == report.dayUtc) {
                fun mergeHistogram(
                    a: TelemetryHistogram.Snapshot, b: TelemetryHistogram.Snapshot
                ): TelemetryHistogram.Snapshot = TelemetryHistogram().apply {
                    mergeFrom(a)
                    mergeFrom(b)
                }.snapshot()
                fun mergeCounts(a: Map<String, Int>, b: Map<String, Int>): Map<String, Int> =
                    a.toMutableMap().apply {
                        b.forEach { (key, count) -> this[key] = ((this[key] ?: 0) + count).coerceAtMost(10_000) }
                    }
                checkpoint = checkpoint.copy(
                    seq = (previous.seq + 1).coerceAtMost(1000),
                    launches = report.launches + previous.launches,
                    uptimeSec = report.uptimeSec + previous.uptimeSec,
                    visibleSec = report.visibleSec + previous.visibleSec,
                    featuresEnabled = report.featuresEnabled or previous.featuresEnabled,
                    featuresUsed = report.featuresUsed or previous.featuresUsed,
                    initMs = report.initMs.takeIf { it != 0L } ?: previous.initMs,
                    firstFrameMs = report.firstFrameMs.takeIf { it != 0L } ?: previous.firstFrameMs,
                    normalPerf = mergeHistogram(report.normalPerf, previous.normalPerf),
                    glassPerf = mergeHistogram(report.glassPerf, previous.glassPerf),
                    errors = mergeCounts(report.errors, previous.errors),
                    fallbacks = mergeCounts(report.fallbacks, previous.fallbacks)
                )
            }
        }
        store.saveCurrent(checkpoint)
    }

    private fun purgeDisabledSession(session: Long) {
        if (generation != session || requestedEnabled) return
        val cleared = runCatching { store.purgeAll() }.getOrDefault(false)
        synchronized(lifecycle) {
            if (generation != session || requestedEnabled) return
            purgeRequired = !cleared
            if (!cleared) executor.schedule({ safeRun { purgeDisabledSession(session) } }, 5L, TimeUnit.SECONDS)
        }
    }

    private fun initializeEnabledSession(session: Long) {
        if (!wanted(session)) return
        if (purgeRequired || store.requiresPurge()) {
            synchronized(lifecycle) {
                if (!wanted(session)) return
                purgeRequired = true
                synchronized(lock) {
                    enabled.set(false)
                    identity = null
                    clearCountersLocked(utcDayOf(clockEpochMs()))
                }
            }
            val cleared = runCatching { store.purgeAll() }.getOrDefault(false)
            synchronized(lifecycle) {
                if (!wanted(session)) return
                purgeRequired = !cleared
                if (!cleared) {
                    executor.schedule({ safeRun { initializeEnabledSession(session) } }, 5L, TimeUnit.SECONDS)
                    return
                }
                synchronized(lock) {
                    // The runtime's initial launch event was suppressed while purge was pending.
                    activeDayUtc = utcDayOf(clockEpochMs())
                    lastFlushEpochMs = 0L
                    lastTickEpochMs = 0L
                    launches.set(1)
                    enabled.set(true)
                }
            }
        }
        if (!active(session)) return
        val today = utcDayOf(clockEpochMs())
        val loadedId = store.loadOrCreateIdentity(today)
        val saved = store.loadCurrent()
        val faultSent = store.wasFaultSent(today)
        val probed = runCatching { displayProbe() }.getOrNull()
        val osBuild = runCatching { WindowsEnvironmentProbe.readWindowsBuild() }.getOrNull()
        synchronized(lock) {
            if (!active(session)) return
            identity = loadedId
            faultSentDay = today.takeIf { faultSent }
            val probedGpu = resolveGpuUpdateLocked(probed?.gpu, TelemetryGpuSource.DISPLAY_PROBE)
            env = env.copy(
                os = TelemetryNormalizer.normalizeOs(
                    System.getProperty("os.name"),
                    System.getProperty("os.version"),
                    osBuild
                ),
                gpu = probedGpu ?: env.gpu,
                refreshHz = probed?.refreshHz?.takeIf { it in 24..1000 } ?: env.refreshHz,
                dpiPercent = probed?.dpiPercent?.takeIf { it in 50..600 } ?: env.dpiPercent,
                hdr = probed?.hdr ?: env.hdr
            )
            if (probedGpu != null) gpuSource = TelemetryGpuSource.DISPLAY_PROBE
            if (saved != null && saved.installId == loadedId.id && saved.dayUtc == activeDayUtc) {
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
        }
        if (!active(session)) return
        if (saved != null && saved.installId == loadedId.id && saved.dayUtc < activeDayUtc) {
            store.enqueue(saved.dayUtc, saved.seq, saved.toCompactJson())
        }
        maintenance(session, true, hasEndpoint)
    }

    private fun maybeSendSevereFault(session: Long, error: TelemetryError) {
        if (!active(session) || !hasEndpoint) return
        val now = clockEpochMs()
        val today = utcDayOf(now)
        if (now < store.readBackoffUntilMs() || store.wasFaultSent(today)) return
        val payload = synchronized(lock) {
            if (!active(session) || faultSentDay == today) return
            val id = identity ?: return
            faultSentDay = today
            TelemetryFaultReport(
                installId = id.id, dayUtc = today, errorCode = error.key, env = env
            )
        }.toCompactJson()
        if (!active(session)) return
        // At most one immediate attempt per installation/day, even on network failure.
        store.markFaultSent(today)
        when (val result = send(session, "/v1/fault", payload)) {
            is TelemetrySendResult.RateLimited -> store.writeBackoffUntilMs(now + result.retryAfterSeconds * 1000L)
            is TelemetrySendResult.BudgetStopped -> store.writeBackoffUntilMs(now + result.retryAfterSeconds * 1000L)
            else -> Unit
        }
    }

    private fun send(session: Long, path: String, payload: String): TelemetrySendResult? {
        if (!active(session)) return null
        val sender = getTransport()
        synchronized(lifecycle) {
            if (!active(session)) return null
            sendingThread = Thread.currentThread()
        }
        return try {
            if (!active(session)) null else sender.send(path, payload).takeIf { active(session) }
        } finally {
            synchronized(lifecycle) { sendingThread = null }
            Thread.interrupted() // Clear opt-out interrupt before the queued purge.
        }
    }

    private fun drainQueue(session: Long, nowMs: Long, todayUtc: String) {
        if (!active(session) || nowMs < store.readBackoffUntilMs()) return
        for (item in store.listQueue()) {
            if (!active(session)) return
            if (item.dayUtc >= todayUtc || item.nextRetryEpochMs > nowMs) continue
            when (val result = send(session, "/v1/report", item.payloadJson)) {
                null -> return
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

    private inline fun safeRun(block: () -> Unit) {
        try { block() } catch (_: Throwable) { /* Telemetry failures must never affect the host or plugin. */ }
    }

    companion object {
        val shared: TelemetryService by lazy { TelemetryService() }

        internal fun utcDayOf(epochMs: Long): String =
            Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC).toLocalDate().toString()

        private fun loadConfiguredEndpoint(): String = runCatching {
            val props = Properties()
            TelemetryService::class.java.classLoader.getResourceAsStream("project.properties")?.use(props::load)
            props.getProperty("telemetry.endpoint", "")
        }.getOrDefault("")
    }
}
