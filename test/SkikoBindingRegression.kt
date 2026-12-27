// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.platform.ObsChannel
import io.github.gaboron.spwisland.platform.SpectrumSource
import io.github.gaboron.spwisland.platform.WindowsGpuTextureImport
import io.github.gaboron.spwisland.ui.ObsOutput
import org.jetbrains.skiko.SkiaLayerProperties
import java.net.URLClassLoader
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

internal fun checkSkikoBindings() {
    // 1. Required binding verification: classloader mismatch, missing anchor symbol, binder error.
    val foreignLoader = URLClassLoader(emptyArray(), null)
    val ownLoader = NativeDraw::class.java.classLoader

    fun expectBindingFailure(block: () -> Unit) {
        val caught = runCatching(block).exceptionOrNull()
        check(caught is SkikoBindingException) { "Expected SkikoBindingException, got $caught" }
    }

    expectBindingFailure {
        NativeDraw.verifyRequiredBindings(foreignLoader, ownLoader, { 1234L }, {})
    }
    expectBindingFailure {
        NativeDraw.verifyRequiredBindings(ownLoader, ownLoader, { null }, {})
    }
    expectBindingFailure {
        NativeDraw.verifyRequiredBindings(ownLoader, ownLoader, { 1234L }) {
            throw IllegalStateException("Missing export")
        }
    }
    var boundAddress = 0L
    NativeDraw.verifyRequiredBindings(ownLoader, ownLoader, { 42L }) { boundAddress = it }
    check(boundAddress == 42L)

    // 2. OBS fatal binding failure reports once and stops cleanly without retrying.
    val name = "Local\\IslandBindTest${UUID.randomUUID()}"
    val kernel = Kernel32.INSTANCE
    val reported = AtomicInteger()
    val attempts = AtomicInteger()
    val spectrum = object : SpectrumSource {
        override val status = ""
        override fun setEnabled(value: Boolean) = Unit
        override fun levels() = FloatArray(4)
        override fun usesSyntheticFallback() = false
        override fun close() = Unit
    }
    val snap = PlaybackSnapshot(Track("Bind", "", ""), null, 0, true, PlaybackStatus.READY)
    val options = IslandSettings(enabled = false, obsEnabled = true)

    val mapping = checkNotNull(ObsChannel(name))
    val handle = checkNotNull(kernel.OpenFileMapping(WinNT.FILE_MAP_WRITE, false, name))
    val reader = checkNotNull(kernel.MapViewOfFile(handle, WinNT.FILE_MAP_WRITE, 0, 0, 0))
    try {
        mapping.use {
            reader.setInt(0, kernel.GetTickCount())
            ObsOutput(
                snapshot = { snap },
                spectrum = spectrum,
                requestAudio = {},
                report = { reported.incrementAndGet() },
                openChannel = { ObsChannel(name) },
                prepareRuntime = {
                    attempts.incrementAndGet()
                    throw SkikoBindingException("Simulated missing Skiko symbol")
                }
            ).use { output ->
                output.configure(options)
                val deadline = System.nanoTime() + 3_000_000_000L
                while (reported.get() == 0 && System.nanoTime() < deadline) Thread.sleep(10)
                check(reported.get() == 1) { "Expected binding failure to be reported once" }
                Thread.sleep(250)
                // Re-configuring after fatal binding failure must not spawn a retry storm.
                output.configure(options.copy(obsScale = 120))
                Thread.sleep(150)
                check(attempts.get() == 1 && reported.get() == 1) {
                    "OBS retried after fatal SkikoBindingException: attempts=${attempts.get()}"
                }
            }
        }
    } finally {
        kernel.UnmapViewOfFile(reader)
        kernel.CloseHandle(handle)
    }

    // 3. WindowsGpuTextureImport optional probes: non-D3D degradation, null first-frame context,
    // missing fast wake without breaking shared import, and redrawer rebuild invalidation.
    class FakeHandler(var context: Any? = null)
    class FakeRedrawer(
        private val adapterName: String,
        val contextHandler: FakeHandler = FakeHandler(),
        val drawLock: Any = Any(),
        val properties: SkiaLayerProperties = SkiaLayerProperties()
    ) {
        @Suppress("unused") fun getAdapterName(): String = adapterName
    }

    var currentRedrawer: Any? = Any() // Wrong backend class
    val bridge = WindowsGpuTextureImport({ currentRedrawer }, FakeRedrawer::class.java.name)
    check(bridge.adapter == null && bridge.failure != null)
    check(bridge.diagnosticState()["sharedImportAvailable"] == false)

    // Switch to matching redrawer with null first-frame context and no frameDispatcher (fast wake unavailable).
    val firstRedrawer = FakeRedrawer("Adapter-A")
    currentRedrawer = firstRedrawer
    check(bridge.adapter?.name == "Adapter-A")
    check(bridge.failure == null)
    check(bridge.backdropWake() == null) // Fast wake absent, degrades cleanly
    check(bridge.diagnosticState()["sharedImportAvailable"] == true)
    check(bridge.diagnosticState()["fastWakeAvailable"] == false)
    // First-frame null context returns null without latching incompatible.
    check(bridge.context == null)
    check(bridge.image(0L, 16, 16) == null)
    check(bridge.diagnosticState()["incompatible"] == false)

    // Redrawer rebuild / adapter switch refreshes cached Access automatically.
    val secondRedrawer = FakeRedrawer("Adapter-B")
    currentRedrawer = secondRedrawer
    check(bridge.adapter?.name == "Adapter-B")

    println("Skiko required binding latch, OBS no-retry-storm, and optional texture import probes passed")
}
