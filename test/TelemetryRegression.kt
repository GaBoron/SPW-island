// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.telemetry

import io.github.gaboron.spwisland.core.IslandAnchor
import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.core.SettingsStore
import io.github.gaboron.spwisland.platform.ProbedDisplayEnv
import io.github.gaboron.spwisland.ui.TelemetryConsentPolicy
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal fun checkTelemetry() {
    checkNormalization()
    checkHistogram()
    checkLifecycleAndPurge()
    checkFailedPurgeBlocksReenable()
    checkInitializationRetry()
    checkShortSessionShutdown()
    checkRolloverFaultAndBackoff()
    checkQueueBounds()
    checkLowPerformanceProfile()
    checkHybridGpuPrecedence()
    checkConsentPolicy()
}

private fun checkNormalization() {
    check(TelemetryNormalizer.normalizeChannel("Steam") == "steam")
    check(TelemetryNormalizer.normalizeChannel("Microsoft Store") == "ms_store")
    check(TelemetryNormalizer.normalizeChannel("MSIX") == "ms_store")
    check(TelemetryNormalizer.normalizeChannel("portable") == "other")
    check(TelemetryNormalizer.normalizeChannel(null) == "other")

    check(TelemetryNormalizer.normalizeOs("Windows 11", "10.0.26100") == "win11-26100")
    check(TelemetryNormalizer.normalizeOs("Windows 10", "10.0.19045") == "win10-19045")
    check(TelemetryNormalizer.normalizeOs("Linux", "6.8.0") == "linux")

    val desktop = TelemetryNormalizer.normalizeGpu("NVIDIA(R) GeForce(TM) RTX 4070 PCI\\VEN_10DE&DEV_2786 12GB GDDR6X")
    val laptop = TelemetryNormalizer.normalizeGpu("NVIDIA GeForce RTX 4070 Laptop GPU (WDDM 3.2) LUID=0x00012345")
    check(desktop == "NVIDIA GeForce RTX 4070") { "Unexpected desktop GPU: $desktop" }
    check(laptop == "NVIDIA GeForce RTX 4070 Laptop GPU") { "Unexpected laptop GPU: $laptop" }
    check(desktop != laptop)
    check(TelemetryNormalizer.normalizeGpu("AMD Radeon(TM) RX 7800 XT 16GB") == "AMD Radeon RX 7800 XT")
    check(TelemetryNormalizer.normalizeGpu("C:\\secret\\path") == "unknown")

    check(TelemetryNormalizer.sanitizeEndpoint("") == "")
    check(TelemetryNormalizer.sanitizeEndpoint("http://insecure.example.com") == "")
    check(TelemetryNormalizer.sanitizeEndpoint("https://user:pass@example.com") == "")
    check(TelemetryNormalizer.sanitizeEndpoint("https://example.com?a=1") == "")
    check(TelemetryNormalizer.sanitizeEndpoint("https://telemetry.example.workers.dev/") == "https://telemetry.example.workers.dev")
}

private fun checkHistogram() {
    val h = TelemetryHistogram()
    h.record(1_500_000L, 16_666_666L, 16_666_666L)
    h.record(15_000_000L, 16_666_666L, 16_666_666L)
    h.record(30_000_000L, 16_666_666L, 16_666_666L) // > 1.5x 16.67ms => dropped
    h.record(150_000_000L, 16_666_666L, 16_666_666L) // overflow bin + dropped
    val snap = h.snapshot()
    check(snap.frames == 4L)
    check(snap.droppedFrames == 2L)
    check(snap.buckets.size == TelemetryHistogram.BUCKET_COUNT)
    check(snap.buckets[0] == 1L)
    check(snap.buckets[TelemetryHistogram.BUCKET_COUNT - 1] == 1L)
    check(snap.buckets.sum() == 4L)

    val h2 = TelemetryHistogram()
    h2.mergeFrom(snap)
    check(h2.snapshot() == snap)

    val report = TelemetryDailyReport(
        installId = "550e8400-e29b-41d4-a716-446655440000",
        dayUtc = "2026-12-22",
        seq = 1,
        isNew = true,
        env = TelemetryEnvironment("3.0.0", "1.19.0", "steam", "win11-26100",
            "NVIDIA GeForce RTX 4070 Laptop GPU", 165, 125, true, "d3d", "gpu_shared"),
        launches = 2, uptimeSec = 5400, visibleSec = 4200,
        featuresEnabled = 0x1FF, featuresUsed = 0x0FF,
        initMs = 180, firstFrameMs = 95,
        normalPerf = snap, glassPerf = snap,
        errors = mapOf("cap_fail" to 2), fallbacks = mapOf("glass_cpu" to 1)
    )
    val bytes = report.toCompactJson().toByteArray(Charsets.UTF_8).size
    check(bytes < 1200) { "Compact daily report exceeded 1200 bytes: $bytes" }
}

private fun checkLifecycleAndPurge() {
    val temp = Files.createTempDirectory("spw-island-telemetry-test")
    try {
        var calls = 0
        val service = TelemetryService(
            store = TelemetryStore(temp),
            endpointRaw = "",
            transportFactory = {
                calls++
                TelemetryTransport { _, _ -> TelemetrySendResult.Accepted }
            },
            clockEpochMs = { Instant.parse("2026-12-22T02:00:00Z").toEpochMilli() }
        )
        // Default OFF + empty endpoint => zero network calls and no ID generated.
        service.recordLaunch()
        service.recordError(TelemetryError.RENDER_INIT_FAILED)
        check(!service.isEnabled)
        check(service.currentInstallId == null)
        check(calls == 0)
        check(!Files.exists(temp.resolve("install.id")))

        // Enable => creates install ID; still no network because endpoint is blank.
        service.configure(optIn = true, performance = PerformanceProfile.STANDARD)
        service.performMaintenance(forceCheckpoint = true)
        val firstId = service.currentInstallId ?: error("Expected install ID when enabled")
        check(Files.exists(temp.resolve("install.id")))
        check(calls == 0)

        // Reapplying enabled settings must not reload and double count the checkpoint.
        service.recordLaunch()
        service.performMaintenance(forceCheckpoint = true)
        repeat(3) { service.configure(optIn = true, performance = PerformanceProfile.STANDARD) }
        service.performMaintenance(forceCheckpoint = true)
        check(TelemetryStore(temp).loadCurrent()?.launches == 1)

        // Opt-out stops in-memory collection immediately; storage purge finishes on the worker.
        service.disableAndPurge()
        service.awaitIdle()
        check(!service.isEnabled)
        check(service.currentInstallId == null)
        check(!Files.exists(temp.resolve("install.id")))
        check(!Files.exists(temp.resolve("current.json")))

        // Re-enable => generates a brand new install ID.
        service.configure(optIn = true, performance = PerformanceProfile.STANDARD)
        service.performMaintenance(forceCheckpoint = true)
        val secondId = service.currentInstallId ?: error("Expected new install ID after re-enable")
        check(secondId != firstId) { "Re-enabling telemetry must generate a new install ID" }
        service.disableAndPurge()
        service.awaitIdle()
    } finally {
        deleteTree(temp)
    }
}

private fun checkFailedPurgeBlocksReenable() {
    val temp = Files.createTempDirectory("spw-island-telemetry-purge-failure")
    try {
        val store = TelemetryStore(temp)
        var sends = 0
        val service = TelemetryService(
            store = store, endpointRaw = "https://telemetry.example.workers.dev",
            transportFactory = { TelemetryTransport { _, _ -> sends++; TelemetrySendResult.Accepted } }
        )
        service.configure(true, PerformanceProfile.STANDARD)
        service.performMaintenance(true)
        val firstId = service.currentInstallId ?: error("Expected first identity")
        val identity = temp.resolve("install.id")
        Files.delete(identity)
        // A nonempty directory at the identity path simulates a deletion failure on any OS.
        Files.createDirectory(identity)
        val obstacle = identity.resolve("locked")
        Files.writeString(obstacle, "test")
        service.disableAndPurge()
        service.awaitIdle()
        check(store.requiresPurge())
        service.configure(true, PerformanceProfile.STANDARD)
        service.awaitIdle()
        check(!service.isEnabled)
        check(service.currentInstallId == null)
        service.recordError(TelemetryError.DEVICE_LOST)
        service.awaitIdle()
        check(sends == 0)

        Files.delete(obstacle)
        // Retry waits rather than enabling old identity/network after the failed purge.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!service.isEnabled && System.nanoTime() < deadline) Thread.sleep(25)
        service.awaitIdle()
        check(service.isEnabled)
        check(service.currentInstallId != null && service.currentInstallId != firstId)
        check(!store.requiresPurge())
        service.disableAndPurge()
        service.awaitIdle()
    } finally {
        deleteTree(temp)
    }
}

private fun checkInitializationRetry() {
    val temp = Files.createTempDirectory("spw-island-telemetry-init-retry")
    try {
        val identity = temp.resolve("install.id")
        Files.createDirectory(identity)
        val obstacle = identity.resolve("locked")
        Files.writeString(obstacle, "test")
        val store = TelemetryStore(temp)
        val service = TelemetryService(store = store, endpointRaw = "")
        service.configure(true, PerformanceProfile.STANDARD)
        service.recordLaunch()
        service.awaitIdle()
        check(service.currentInstallId == null)
        Files.delete(obstacle)
        Files.delete(identity)
        service.performMaintenance(forceCheckpoint = true)
        check(service.currentInstallId != null)
        check(store.loadCurrent()?.launches == 1)
        service.disableAndPurge()
        service.awaitIdle()
    } finally {
        deleteTree(temp)
    }
}

private fun checkShortSessionShutdown() {
    val temp = Files.createTempDirectory("spw-island-telemetry-short-session")
    val initializerEntered = CountDownLatch(1)
    val allowInitializer = CountDownLatch(1)
    try {
        val now = Instant.parse("2026-12-22T02:00:00Z").toEpochMilli()
        val store = TelemetryStore(temp)
        val previous = TelemetryService(store = store, endpointRaw = "", clockEpochMs = { now })
        previous.configure(true, PerformanceProfile.STANDARD)
        previous.recordLaunch()
        previous.recordFrame(10_000_000L, 16_666_666L, 16_666_666L, false, true)
        previous.performMaintenance(true)
        val firstId = previous.currentInstallId ?: error("Missing previous identity")
        previous.stop()
        previous.awaitIdle()

        val blockOnce = AtomicBoolean(true)
        val service = TelemetryService(store = store, endpointRaw = "", clockEpochMs = {
            if (Thread.currentThread().name == "spw-island-telemetry" && blockOnce.compareAndSet(true, false)) {
                initializerEntered.countDown()
                check(allowInitializer.await(10L, TimeUnit.SECONDS))
            }
            now
        })
        service.configure(true, PerformanceProfile.STANDARD)
        check(initializerEntered.await(10L, TimeUnit.SECONDS))
        check(service.currentInstallId == null)
        service.recordLaunch()
        service.recordFrame(10_000_000L, 16_666_666L, 16_666_666L, false, true)
        service.recordError(TelemetryError.CAPTURE_FAILED)
        service.stop()
        allowInitializer.countDown()
        service.awaitIdle()
        val saved = store.loadCurrent() ?: error("Short session checkpoint lost")
        check(saved.installId == firstId)
        check(saved.launches == 2)
        check(saved.normalPerf.frames == 2L)
        check(saved.errors["cap_fail"] == 1)
        service.disableAndPurge()
        service.awaitIdle()
    } finally {
        allowInitializer.countDown()
        deleteTree(temp)
    }
}

private fun checkRolloverFaultAndBackoff() {
    val temp = Files.createTempDirectory("spw-island-telemetry-rollover")
    try {
        val sent = mutableListOf<Pair<String, String>>()
        var nextResult: TelemetrySendResult = TelemetrySendResult.Accepted
        var nowMs = Instant.parse("2026-12-22T23:50:00Z").toEpochMilli()
        val store = TelemetryStore(temp)
        val service = TelemetryService(
            store = store,
            endpointRaw = "https://telemetry.example.workers.dev",
            transportFactory = {
                TelemetryTransport { path, body ->
                    sent.add(path to body)
                    nextResult
                }
            },
            clockEpochMs = { nowMs }
        )
        service.configure(optIn = true, performance = PerformanceProfile.STANDARD, "3.0.0", "1.19.0", "Steam")
        service.recordLaunch()
        service.recordFrame(10_000_000L, 16_666_666L, 16_666_666L, glassMode = false, sampleEligible = true)
        service.recordError(TelemetryError.CAPTURE_FAILED) // non-severe => daily report only
        service.performMaintenance(forceCheckpoint = true)
        check(sent.isEmpty()) { "Normal daily report must not be sent before UTC day rollover" }

        // Severe fault => sent immediately, max once per UTC day.
        service.recordError(TelemetryError.DEVICE_LOST)
        service.recordError(TelemetryError.RENDER_STOPPED)
        // Wait for the serialized worker to flush fault.
        service.awaitIdle()
        val faultCalls = sent.count { it.first == "/v1/fault" }
        check(faultCalls == 1) { "Expected exactly 1 severe fault per UTC day, got $faultCalls" }

        // Rollover to next UTC day => seals 2026-12-22 and sends once.
        nowMs = Instant.parse("2026-12-23T00:05:00Z").toEpochMilli()
        service.performMaintenance(forceCheckpoint = true)
        val reportCalls = sent.filter { it.first == "/v1/report" }
        check(reportCalls.size == 1) { "Expected 1 daily report on rollover, got ${reportCalls.size}" }
        check(reportCalls.first().second.contains("\"d\":\"2026-12-22\""))
        check(reportCalls.first().second.contains("\"new\":1"))
        check(reportCalls.first().second.contains("\"cap_fail\":1"))
        check(reportCalls.first().second.contains("\"device_lost\":1"))

        // Calling maintenance again does not re-send.
        service.performMaintenance(forceCheckpoint = true)
        check(sent.count { it.first == "/v1/report" } == 1)

        // 503 budget stopped triggers persisted backoff.
        nextResult = TelemetrySendResult.BudgetStopped(3600L)
        nowMs = Instant.parse("2026-12-24T00:05:00Z").toEpochMilli()
        service.recordLaunch()
        service.performMaintenance(forceCheckpoint = true)
        check(store.readBackoffUntilMs() > nowMs)

        service.disableAndPurge()
        service.awaitIdle()
    } finally {
        deleteTree(temp)
    }
}

private fun checkQueueBounds() {
    val temp = Files.createTempDirectory("spw-island-telemetry-queue")
    try {
        val store = TelemetryStore(temp)
        for (day in 1..20) {
            val d = "2026-11-${day.toString().padStart(2, '0')}"
            store.enqueue(d, 1, "{\"d\":\"$d\"}")
        }
        val items = store.listQueue()
        check(items.size == TelemetryStore.MAX_QUEUE_REPORTS) { "Queue should cap at 14, got ${items.size}" }
        check(items.first().dayUtc == "2026-11-07") { "Oldest reports should be dropped first" }
        store.purgeAll()
        check(store.listQueue().isEmpty())
    } finally {
        deleteTree(temp)
    }
}

private fun checkLowPerformanceProfile() {
    check(PerformanceProfile.STANDARD.collectTelemetryFrameHistograms)
    check(!PerformanceProfile.LOW.collectTelemetryFrameHistograms)
    check(PerformanceProfile.LOW.telemetryFlushIntervalMs > PerformanceProfile.STANDARD.telemetryFlushIntervalMs)
}

private fun checkHybridGpuPrecedence() {
    // 1) Renderer confirms dGPU BEFORE background display probe finishes reporting iGPU.
    val rendererFirstDir = Files.createTempDirectory("spw-island-telemetry-gpu-renderer-first")
    val probeEntered = CountDownLatch(1)
    val allowProbe = CountDownLatch(1)
    try {
        val store = TelemetryStore(rendererFirstDir)
        val service = TelemetryService(
            store = store,
            endpointRaw = "",
            displayProbe = {
                probeEntered.countDown()
                check(allowProbe.await(10L, TimeUnit.SECONDS))
                ProbedDisplayEnv(
                    gpu = "Intel(R) Iris(R) Xe Graphics LUID=0x00001234",
                    refreshHz = 165,
                    dpiPercent = 125,
                    hdr = true
                )
            }
        )
        service.configure(true, PerformanceProfile.STANDARD)
        check(probeEntered.await(10L, TimeUnit.SECONDS))
        service.recordEnvironment(
            gpuRaw = "NVIDIA(R) GeForce(TM) RTX 4070 Laptop GPU PCI\\VEN_10DE&DEV_2820",
            renderBackendRaw = "DIRECT3D",
            gpuSource = TelemetryGpuSource.RENDERER
        )
        check(!service.needsRenderGpu)
        check(!service.needsRenderBackend)
        allowProbe.countDown()
        service.performMaintenance(forceCheckpoint = true)
        val saved = store.loadCurrent() ?: error("Expected saved report for renderer-first hybrid GPU")
        check(saved.env.gpu == "NVIDIA GeForce RTX 4070 Laptop GPU") { "Unexpected GPU: ${saved.env.gpu}" }
        check(saved.env.renderBackend == "d3d")
        // Display probe metadata still updates even when its GPU is ignored.
        check(saved.env.refreshHz == 165)
        check(saved.env.dpiPercent == 125)
        check(saved.env.hdr)

        // Late display-output probe record must not overwrite confirmed rendering GPU.
        service.recordEnvironment(
            gpuRaw = "Intel(R) Iris(R) Xe Graphics",
            gpuSource = TelemetryGpuSource.DISPLAY_PROBE
        )
        service.performMaintenance(forceCheckpoint = true)
        check(store.loadCurrent()?.env?.gpu == "NVIDIA GeForce RTX 4070 Laptop GPU")
        service.disableAndPurge()
        service.awaitIdle()
    } finally {
        allowProbe.countDown()
        deleteTree(rendererFirstDir)
    }

    // 2) Background display probe completes FIRST with iGPU, then renderer confirms dGPU.
    val probeFirstDir = Files.createTempDirectory("spw-island-telemetry-gpu-probe-first")
    try {
        val store = TelemetryStore(probeFirstDir)
        val service = TelemetryService(
            store = store,
            endpointRaw = "",
            displayProbe = {
                ProbedDisplayEnv(
                    gpu = "Intel(R) Iris(R) Xe Graphics PCI\\VEN_8086&DEV_A7A0",
                    refreshHz = 144,
                    dpiPercent = 150,
                    hdr = false
                )
            }
        )
        service.configure(true, PerformanceProfile.STANDARD)
        service.performMaintenance(forceCheckpoint = true)
        check(service.needsRenderGpu)
        check(store.loadCurrent()?.env?.gpu == "Intel Iris Xe Graphics")

        service.recordEnvironment(
            gpuRaw = "NVIDIA GeForce RTX 4070 Laptop GPU (WDDM 3.2)",
            renderBackendRaw = "DIRECT3D",
            gpuSource = TelemetryGpuSource.RENDERER
        )
        check(!service.needsRenderGpu)
        service.performMaintenance(forceCheckpoint = true)
        val updated = store.loadCurrent() ?: error("Expected saved report for probe-first hybrid GPU")
        check(updated.env.gpu == "NVIDIA GeForce RTX 4070 Laptop GPU") { "Unexpected GPU: ${updated.env.gpu}" }
        check(updated.env.renderBackend == "d3d")
        check(updated.env.refreshHz == 144)
        check(updated.env.dpiPercent == 150)
        service.disableAndPurge()
        service.awaitIdle()
    } finally {
        deleteTree(probeFirstDir)
    }

    // 3) Invalid/empty renderer GPU does not block display-probe fallback, and missing both reports unknown.
    val fallbackDir = Files.createTempDirectory("spw-island-telemetry-gpu-fallback")
    try {
        val store = TelemetryStore(fallbackDir)
        var probeGpu: String? = null
        val service = TelemetryService(
            store = store,
            endpointRaw = "",
            displayProbe = { ProbedDisplayEnv(gpu = probeGpu) }
        )
        service.configure(true, PerformanceProfile.STANDARD)
        service.recordEnvironment(gpuRaw = "   ", gpuSource = TelemetryGpuSource.RENDERER)
        service.recordEnvironment(gpuRaw = "C:\\secret\\path", gpuSource = TelemetryGpuSource.RENDERER)
        check(service.needsRenderGpu)
        service.performMaintenance(forceCheckpoint = true)
        check(store.loadCurrent()?.env?.gpu == "unknown")

        service.recordEnvironment(
            gpuRaw = "AMD Radeon(TM) RX 7800 XT 16GB",
            gpuSource = TelemetryGpuSource.DISPLAY_PROBE
        )
        check(service.needsRenderGpu)
        service.performMaintenance(forceCheckpoint = true)
        check(store.loadCurrent()?.env?.gpu == "AMD Radeon RX 7800 XT")
        service.disableAndPurge()
        service.awaitIdle()
    } finally {
        deleteTree(fallbackDir)
    }
}

private fun checkConsentPolicy() {
    check(TelemetryConsentPolicy.shouldPromptOnStartup(IslandSettings()))
    check(!TelemetryConsentPolicy.shouldPromptOnStartup(IslandSettings(telemetryPrompted = true)))
    check(!TelemetryConsentPolicy.shouldPromptOnStartup(IslandSettings(telemetryEnabled = true)))
    check(!TelemetryConsentPolicy.shouldPromptOnStartup(IslandSettings(telemetryEnabled = true, telemetryPrompted = true)))
    check(TelemetryConsentPolicy.SECTIONS.isNotEmpty())

    // First-run dismissal marks prompted while preserving default OFF without writing telemetry_enabled.
    val firstRun = FakeSettingsStore(IslandSettings(telemetryEnabled = false, telemetryPrompted = false))
    TelemetryConsentPolicy.applyDialogDecision(firstRun, null)
    check(firstRun.read().telemetryPrompted)
    check(!firstRun.read().telemetryEnabled)
    check(firstRun.writes == listOf("telemetry_prompted" to true))

    // External opt-out while dialog is open must not be overwritten on dismiss.
    val revokedWhileOpen = FakeSettingsStore(IslandSettings(telemetryEnabled = true, telemetryPrompted = true))
    revokedWhileOpen.set("telemetry_enabled", false)
    revokedWhileOpen.writes.clear()
    TelemetryConsentPolicy.applyDialogDecision(revokedWhileOpen, null)
    check(!revokedWhileOpen.read().telemetryEnabled)
    check(revokedWhileOpen.writes.isEmpty())

    // External opt-in while dialog is open must not be overwritten on dismiss.
    val enabledWhileOpen = FakeSettingsStore(IslandSettings(telemetryEnabled = false, telemetryPrompted = true))
    enabledWhileOpen.set("telemetry_enabled", true)
    enabledWhileOpen.writes.clear()
    TelemetryConsentPolicy.applyDialogDecision(enabledWhileOpen, null)
    check(enabledWhileOpen.read().telemetryEnabled)
    check(enabledWhileOpen.writes.isEmpty())

    // Explicit accept and decline update telemetry_enabled and record prompted state.
    val accepted = FakeSettingsStore(IslandSettings(telemetryEnabled = false, telemetryPrompted = false))
    TelemetryConsentPolicy.applyDialogDecision(accepted, true)
    check(accepted.read().telemetryPrompted)
    check(accepted.read().telemetryEnabled)

    val declined = FakeSettingsStore(IslandSettings(telemetryEnabled = true, telemetryPrompted = true))
    TelemetryConsentPolicy.applyDialogDecision(declined, false)
    check(declined.read().telemetryPrompted)
    check(!declined.read().telemetryEnabled)
}

private class FakeSettingsStore(private var value: IslandSettings) : SettingsStore {
    val writes = mutableListOf<Pair<String, Any>>()

    override fun read(): IslandSettings = value

    override fun set(key: String, value: Any) {
        writes.add(key to value)
        this.value = when (key) {
            "telemetry_prompted" -> this.value.copy(telemetryPrompted = value as Boolean)
            "telemetry_enabled" -> this.value.copy(telemetryEnabled = value as Boolean)
            else -> error("Unexpected setting key: $key")
        }
    }

    override fun savePosition(screen: String, x: Int, y: Int, anchor: IslandAnchor) = error("unused")
    override fun resetPosition() = error("unused")
    override fun resetAll() = error("unused")
}

private fun deleteTree(path: Path) {
    if (!Files.exists(path)) return
    Files.walk(path).use { stream ->
        stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }
}
