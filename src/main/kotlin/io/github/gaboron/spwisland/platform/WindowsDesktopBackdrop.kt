// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.telemetry.TelemetryError
import io.github.gaboron.spwisland.telemetry.TelemetryFallback
import io.github.gaboron.spwisland.telemetry.TelemetryService
import io.github.gaboron.spwisland.diagnostics.DiagnosticLatency
import io.github.gaboron.spwisland.core.PerformanceProfile

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference
import io.github.gaboron.spwisland.core.GlassStatus
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import java.awt.Window
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/** The DLL delivers sRGB-encoded BGRA crops for both SDR and HDR desktops. */
internal class WindowsDesktopBackdrop(private val report: (Throwable) -> Unit,
                                      private val gpu: WindowsGpuTextureImport?,
                                      private val wakeRenderer: WindowsGpuTextureImport.BackdropWake? = null,
                                      private val filterUnchanged: Boolean = false,
                                      private val dispatch: (() -> Unit) -> Unit = { SwingUtilities.invokeLater(it) },
                                      private val redraw: () -> Unit) : AutoCloseable {
    data class Pixels(val serial: Long, val data: Data?, val texture: Image?, val x: Int, val y: Int,
                      val width: Int, val height: Int, val displayLeft: Int, val displayTop: Int,
                      val displayRight: Int, val displayBottom: Int, val hdrWhiteNits: Int? = null)
    data class Sample(val pixels: Pixels, val islandX: Float, val islandY: Float, val scaleX: Float, val scaleY: Float,
                      val freshSourceNs: Long? = null) {
        /** Optical padding is logical; crop/display bounds and the tolerance are physical pixels. */
        fun covers(left: Float, top: Float, right: Float, bottom: Float, padding: Float): Boolean {
            val x1 = islandX + left * scaleX
            val y1 = islandY + top * scaleY
            val x2 = islandX + right * scaleX
            val y2 = islandY + bottom * scaleY
            val cropRight = pixels.x + pixels.width
            val cropBottom = pixels.y + pixels.height
            // Keep the visible shape on one captured display. Only padding may extend off-screen.
            if (x1 < pixels.x - 1 || y1 < pixels.y - 1 || x2 > cropRight + 1 || y2 > cropBottom + 1)
                return false
            return maxOf(x1 - padding * scaleX, pixels.displayLeft.toFloat()) >= pixels.x - 1 &&
                maxOf(y1 - padding * scaleY, pixels.displayTop.toFloat()) >= pixels.y - 1 &&
                minOf(x2 + padding * scaleX, pixels.displayRight.toFloat()) <= cropRight + 1 &&
                minOf(y2 + padding * scaleY, pixels.displayBottom.toFloat()) <= cropBottom + 1
        }
    }

    private interface Api : Library {
        fun GlassCreate(): Pointer?
        fun GlassCreationError(): Int
        fun GlassCreateGpuWithPreference(adapter: WString, priority: Int): Pointer?
        fun GlassCreateDialogGpu(adapter: WString, priority: Int): Pointer?
        fun GlassUseCpu(capture: Pointer)
        fun GlassReleaseGpu(lease: Pointer)
        fun GlassRequest(capture: Pointer, owner: Pointer, input: Pointer?, x: Int, y: Int, width: Int, height: Int)
        fun GlassSample(capture: Pointer, previous: Long, pixels: Pointer?, capacity: Int,
                        metadata: LongArray, gpuLease: PointerByReference): Int
        fun GlassWait(capture: Pointer, timeout: Int): Int
        fun GlassError(capture: Pointer, message: ByteArray, capacity: Int)
        fun GlassGpuError(capture: Pointer, message: ByteArray, capacity: Int)
        fun GlassStop(capture: Pointer)
        fun GlassFinish(capture: Pointer)
        fun GlassDiagnostic(capture: Pointer, message: ByteArray, capacity: Int): Int
        fun GlassDestroy(capture: Pointer)
    }

    private var api: Api? = null
    @Volatile private var capture: Pointer? = null
    private val requests = DesktopCropRequests()
    private var image: Pixels? = null
    private var listener: Thread? = null
    private val redrawPending = AtomicBoolean(false)
    // Native metadata includes the display bounds belonging to this exact published crop.
    private val metadata = LongArray(17)
    private val gpuLease = PointerByReference()
    private var rateStarted = System.nanoTime()
    private var receivedFrames = 0
    private var updateRate = 0
    private var unavailable = false
    private var gpuFallback: String? = null
    private var nativeGpuReasonRead = false
    @Volatile private var directWakeAvailable = wakeRenderer != null
    private val readLatency = DiagnosticLatency("capture.sample") { captureContext() }
    private val transportLatency = DiagnosticLatency("capture.transport") { captureContext() }
    private val publicationLatency = DiagnosticLatency("capture.publish_to_sample") { captureContext() }
    private val sourceAge = DiagnosticLatency("capture.source_to_sample") { captureContext() }
    private fun captureContext() = mapOf("transport" to if (image?.texture != null) "gpu_shared" else "cpu",
        "hdrWhiteNits" to image?.hdrWhiteNits,
        "cropWidth" to image?.width, "cropHeight" to image?.height,
        "redrawWake" to if (directWakeAvailable) "skiko" else "edt")
    var status = GlassStatus("等待桌面图像")
        private set

    fun request(owner: Window, input: Window?, x: Int, y: Int, width: Int, height: Int,
                allowHidden: Boolean = false): Boolean {
        if (unavailable || !owner.isDisplayable || !allowHidden && !owner.isVisible) return false
        try {
            val native = api ?: load().also { api = it }
            val current = capture ?: run {
                val adapter = gpu?.adapter
                if (gpu != null && adapter == null && gpu.failure == null) {
                    status = GlassStatus("等待绘制初始化", "正在连接 Skiko Direct3D。")
                    return false
                }
                gpuFallback = gpu?.failure
                checkNotNull(adapter?.let {
                    if (filterUnchanged) native.GlassCreateDialogGpu(WString(it.name), it.priority)
                    else native.GlassCreateGpuWithPreference(WString(it.name), it.priority)
                }
                    ?: native.GlassCreate()) {
                    "无法启动桌面捕获线程：HRESULT 0x${native.GlassCreationError().toUInt().toString(16)}"
                }.also { capture = it; listen(native, it) }
            }
            val ownerId = Native.getWindowID(owner)
            val inputId = if (input?.isDisplayable == true) Native.getWindowID(input) else 0L
            val display = owner.graphicsConfiguration
            if (!requests.update(ownerId, inputId, display, display.defaultTransform,
                    owner.x, owner.y, x, y, width, height)) return false
            native.GlassRequest(current, Pointer(ownerId), if (inputId == 0L) null else Pointer(inputId),
                x, y, width, height)
            return true
        } catch (error: Throwable) {
            IslandLog.failure("WindowsDesktopBackdrop", "caught.error", error)
            fail(error)
            return false
        }
    }

    fun sample(islandX: Int, islandY: Int, scaleX: Float, scaleY: Float): Sample? {
        wakeRenderer?.sampleStarted()
        val native = api ?: return null
        val current = capture ?: return null
        if (unavailable) return null
        val started = System.nanoTime()
        val previousSerial = image?.serial
        return try {
            // A single native lock pairs the newest GPU texture with its crop and timestamps.
            var result = native.GlassSample(current, previousSerial ?: 0L, null, 0, metadata, gpuLease)
            var sampledNs = System.nanoTime()
            for (attempt in 0 until 2) {
                if (result != 2) break
                val size = Math.multiplyExact(Math.multiplyExact(metadata[3].toInt(), metadata[4].toInt()), 4)
                check(size in 1..64_000_000) { "桌面裁片尺寸无效" }
                val next = Data.makeUninitialized(size)
                try {
                    result = native.GlassSample(current, previousSerial ?: 0L, Pointer(next.writableData()),
                        size, metadata, gpuLease)
                    sampledNs = System.nanoTime()
                    if (result == 1) {
                        replaceImage(next, null)
                    }
                } finally { if (image?.data !== next) next.close() }
            }
            if (result == 4) {
                val lease = checkNotNull(gpuLease.value)
                try {
                    if (gpuFallback != null) return null
                    val texture = checkNotNull(gpu).image(metadata[8], metadata[3].toInt(),
                        metadata[4].toInt()) ?: return null
                    replaceImage(null, texture)
                } catch (error: Throwable) {
                    IslandLog.failure("WindowsDesktopBackdrop", "caught.error", error)
                    gpuFallback = error.message ?: error.javaClass.simpleName
                    native.GlassUseCpu(current)
                    return null
                } finally { native.GlassReleaseGpu(lease) }
            }
            if (result < 0) {
                val message = ByteArray(1024)
                native.GlassError(current, message, message.size)
                error(message.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)
                    .ifBlank { "桌面捕获已中断" })
            }
            // Session changed or CPU crop grew during both attempts. Never paint stale pixels.
            if (result == 3 || result == 2) {
                if (status.framesPerSecond != null) status = GlassStatus("等待桌面图像")
                return null
            }
            val now = System.nanoTime()
            if (now - rateStarted >= 1_000_000_000L) {
                updateRate = (receivedFrames * 1_000_000_000L / (now - rateStarted)).toInt()
                receivedFrames = 0; rateStarted = now
            }
            image?.let {
                if (gpu != null && it.texture == null && !nativeGpuReasonRead) {
                    val reason = ByteArray(1024)
                    native.GlassGpuError(current, reason, reason.size)
                    val message = reason.takeWhile { byte -> byte != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)
                    if (gpuFallback == null) gpuFallback = message.ifBlank { "未取得 GPU 共享通路，原生端未报告原因" }
                    nativeGpuReasonRead = true
                    IslandLog.warn("capture", "transport.cpu_fallback", mapOf("reason" to gpuFallback))
                    TelemetryService.shared.recordFallback(TelemetryFallback.GLASS_CPU)
                }
                val transport = if (it.texture != null) "GPU 共享纹理" else "CPU 中转"
                TelemetryService.shared.recordEnvironment(
                    hdr = it.hdrWhiteNits != null,
                    capturePathRaw = if (it.texture != null) "gpu_shared" else "cpu_readback"
                )
                status = GlassStatus(transport, gpuFallback.orEmpty(), gpuFallback != null || it.hdrWhiteNits == 0,
                    updateRate, (metadata[7] + 500) / 1000, it.hdrWhiteNits)
                // Anchor the native QPC delta to the matching call before GPU import.
                val sourceNs = if (it.serial != previousSerial && metadata[14] in 1..metadata[16])
                    sampledNs - (metadata[16] - metadata[14]) * 100 else null
                Sample(it, metadata[5] + islandX * scaleX, metadata[6] + islandY * scaleY, scaleX, scaleY, sourceNs)
            }
        } catch (error: Throwable) {
            IslandLog.failure("WindowsDesktopBackdrop", "caught.error", error)
            val msg = (error.message.orEmpty() + " " + error.cause?.message.orEmpty()).lowercase()
            val err = if (msg.contains("device_removed") || msg.contains("device_reset") ||
                msg.contains("device_hung") || msg.contains("0x887a0005") ||
                msg.contains("0x887a0006") || msg.contains("0x887a0007")
            ) TelemetryError.DEVICE_LOST else TelemetryError.CAPTURE_FAILED
            TelemetryService.shared.recordError(err)
            fail(error); null }
        finally {
            readLatency.record(System.nanoTime() - started, 0, PerformanceProfile.STANDARD)
            if (image != null && image?.serial != previousSerial) recordHandoff()
        }
    }

    private fun replaceImage(data: Data?, texture: Image?) {
        val previous = image
        // Native slot 9 is zero for SDR, -1 for HDR without a reading, or
        // the display's SDR white multiplier in thousandths (1.0 = 80 nits).
        val white = when (val level = metadata[9]) {
            0L -> null
            -1L -> 0
            else -> ((level * 80 + 500) / 1000).toInt()
        }
        image = Pixels(metadata[0], data, texture, metadata[1].toInt(), metadata[2].toInt(),
            metadata[3].toInt(), metadata[4].toInt(), metadata[10].toInt(), metadata[11].toInt(),
            metadata[12].toInt(), metadata[13].toInt(), white)
        if (previous == null || previous.hdrWhiteNits != white) {
            IslandLog.event("capture", "display.color", captureContext())
        }
        dispose(previous)
        receivedFrames++
    }

    private fun recordHandoff() {
        transportLatency.record(metadata[7] * 1_000, 0, PerformanceProfile.STANDARD)
        val sampledAt = metadata[16]
        publicationLatency.record((sampledAt - metadata[15]) * 100, 0, PerformanceProfile.STANDARD)
        val sourceAt = metadata[14]
        // WGC and the native sample both use QPC. Ignore unavailable or future source timestamps.
        if (sourceAt in 1..sampledAt)
            sourceAge.record((sampledAt - sourceAt) * 100, 0, PerformanceProfile.STANDARD)
    }

    private fun dispose(pixels: Pixels?) {
        pixels?.data?.close()
        pixels?.texture?.let { checkNotNull(gpu).release(it) }
    }

    private fun listen(native: Api, current: Pointer) {
        listener = Thread({
            try {
                var diagnosticsDue = System.nanoTime()
                while (capture === current) {
                    val result = native.GlassWait(current, 250)
                    if (capture !== current) break
                    if (result != 0) {
                        val direct = result > 0 && directWakeAvailable && wakeRenderer?.request() == true
                        if (result > 0 && !direct) directWakeAvailable = false
                        if (!direct && redrawPending.compareAndSet(false, true)) dispatch {
                            redrawPending.set(false)
                            if (capture === current) redraw()
                        }
                    }
                    val now = System.nanoTime()
                    if (result < 0 || now >= diagnosticsDue) {
                        drainDiagnostics(native, current)
                        diagnosticsDue = now + PerformanceProfile.STANDARD.diagnosticSampleIntervalNs
                    }
                    if (result < 0) break
                }
            } catch (error: Throwable) {
                IslandLog.failure("WindowsDesktopBackdrop", "caught.error", error);
                dispatch { if (capture === current) { fail(error); redraw() } }
            }
        }, "SPW Island backdrop frames").apply { isDaemon = true; uncaughtExceptionHandler = IslandLog.uncaught("WindowsDesktopBackdrop"); start() }
    }

    private fun fail(error: Throwable) {
        unavailable = true
        close()
        status = GlassStatus("使用经典背景", error.message ?: error.javaClass.simpleName, warning = true)
        report(IllegalStateException("液态玻璃：${status.summary}，${status.detail}", error))
    }

    private fun drainDiagnostics(native: Api, current: Pointer) {
        val buffer = ByteArray(2048)
        repeat(65) {
            if (native.GlassDiagnostic(current, buffer, buffer.size) == 0) return
            IslandLog.warn("capture.native", "native.exception", mapOf("message" to
                buffer.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)))
        }
    }

    override fun close() {
        readLatency.close(); transportLatency.close(); publicationLatency.close(); sourceAge.close()
        val previous = capture
        val native = api
        val previousListener = listener
        capture = null; listener = null
        requests.reset()
        nativeGpuReasonRead = false; gpuFallback = null
        dispose(image); image = null
        if (previous != null && native != null) {
            native.GlassStop(previous)
            // WinRT session shutdown and a pending system access request must never block the EDT.
            val release = IslandLog.operation("capture", "release")
            CompletableFuture.runAsync {
                release.runningHere()
                IslandLog.attempt("capture", "release.failed") {
                    previousListener?.join()
                    native.GlassFinish(previous)
                    drainDiagnostics(native, previous)
                    native.GlassDestroy(previous)
                }.fold({ release.close() }, { release.failed(it) })
            }
        }
    }

    private fun load(): Api {
        val library = WindowsNativeResources.extract("/native/spw-island-glass.dll")
        return Native.load(library.toString(), Api::class.java)
    }
}
