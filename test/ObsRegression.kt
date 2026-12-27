// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.platform.ObsChannel
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import io.github.gaboron.spwisland.platform.SpectrumSource

internal fun checkObs() {
    val options = IslandSettings(enabled = false, obsEnabled = true, fixedWidth = true,
        backgroundStyle = IslandBackgroundStyle.LIQUID_GLASS, sideContent = SideContent.NONE)
    check(!IslandSettings().obsEnabled)
    val line = LyricLine(0, 2000, "Timeline", null, listOf(Word(0, 1000, "Time"), Word(1000, 2000, "line")))
    val snap = PlaybackSnapshot(Track("Test", "", ""), line, 0, true, PlaybackStatus.READY)
    val frame = ObsCanvas().use { canvas ->
        val frames = (0..6).map {
            val rendered = canvas.render(snap.copy(positionMs = it * 240L), options, FloatArray(4), .24)
            rendered.copy(pixels = ByteBuffer.allocate(rendered.pixels.remaining()).put(rendered.pixels).flip())
        }
        val first = frames.first()
        val plane = first.width * first.height * 4
        check(first.material == 2 && first.pixels.remaining() == 2 * plane)
        check(first.pixels[3] == 0.toByte() && first.pixels[plane + 2] == 0.toByte())
        check(first.pixels[plane + (first.height / 2 * first.width + first.width / 2) * 4 + 2] == (-1).toByte())
        check(frames.zipWithNext().all { (a, b) ->
            a.pixels != b.pixels && a.pixels.slice(plane, plane) == b.pixels.slice(plane, plane)
        })
        val scaled = canvas.render(snap, options.copy(obsScale = 150, notch = true,
            backgroundStyle = IslandBackgroundStyle.GAUSSIAN_BLUR), FloatArray(4), .1)
        check(scaled.width > first.width && scaled.material == 1)
        val low = options.copy(lowPerformance = true)
        check(low.performance.maxObsFrameRate == 15)
        val simple = canvas.render(snap, low, FloatArray(4), .1)
        check(simple.material == 0 && simple.pixels.remaining() == simple.width * simple.height * 4)
        first
    }

    // The lyric springs must not feed their overshoot back into the OBS texture size.
    ObsCanvas().use { canvas ->
        val duet = LyricLine(500, 1900, "Duet", "合唱", emptyList())
        val multi = options.copy(experimentalMultiLine = true, translation = true)
        val document = snap.copy(lyrics = listOf(line, duet), translationsResolved = true)
        val levels = FloatArray(4)
        val first = canvas.render(document, multi, levels, .016)
        val paused = document.copy(positionMs = 700, playing = false)
        var height = first.height
        repeat(64) {
            val frame = canvas.render(paused, multi, levels, .016)
            check(frame.width == first.width && frame.height >= height)
            height = frame.height
        }
        check(height > first.height)
        val frozen = canvas.render(paused, multi, levels, .016).pixels.let { ByteArray(it.remaining()).also(it::get) }
        check(canvas.render(paused, multi, levels, .016).pixels == ByteBuffer.wrap(frozen))
        repeat(64) {
            val frame = canvas.render(document, multi, levels, .016)
            check(frame.height <= height)
            height = frame.height
        }
        check(height == first.height)
    }

    val name = "Local\\IslandTest${UUID.randomUUID()}"
    val kernel = Kernel32.INSTANCE
    val producer = ObsChannel(name)
    val handle = checkNotNull(kernel.OpenFileMapping(WinNT.FILE_MAP_WRITE, false, name))
    val reader = checkNotNull(kernel.MapViewOfFile(handle, WinNT.FILE_MAP_WRITE, 0, 0, 0))
    try {
        producer.use {
            check(!it.connected())
            reader.setInt(0, kernel.GetTickCount())
            check(it.connected())
            it.publish(frame.width, frame.height, frame.material, frame.pixels, options)
            check(reader.getInt(4) == 2 && reader.getInt(8) != 0)
            check(reader.getInt(12) == frame.width && reader.getInt(20) == 2)
            check(reader.getByteBuffer(64, frame.pixels.remaining().toLong()) == frame.pixels)
            reader.setInt(0, kernel.GetTickCount() - 3000)
            check(!it.connected())
        }
        check(reader.getInt(8) == 0)
        ObsChannel(name).use {
            reader.setInt(0, kernel.GetTickCount())
            check(it.connected())
            it.publish(frame.width, frame.height, frame.material, frame.pixels, options)
            check(reader.getInt(4) == 4 && reader.getInt(8) != 0)
        }
        val error = AtomicReference<Throwable>()
        val spectrum = object : SpectrumSource {
            override val status = ""
            override fun setEnabled(value: Boolean) = Unit
            override fun levels() = FloatArray(4)
            override fun usesSyntheticFallback() = false
            override fun close() = Unit
        }
        fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!condition()) {
                error.get()?.let { throw it }
                check(System.nanoTime() < deadline) { "OBS output timed out" }
                Thread.sleep(10)
            }
        }
        ObsOutput({ snap }, spectrum, {}, error::set) { ObsChannel(name) }.use { output ->
            output.configure(options)
            await {
                reader.setInt(0, kernel.GetTickCount())
                reader.getInt(8) != 0
            }
            reader.setInt(0, kernel.GetTickCount() - 3000)
            Thread.sleep(150)
            val stopped = reader.getInt(4)
            Thread.sleep(150)
            check(reader.getInt(4) == stopped)
            reader.setInt(0, kernel.GetTickCount())
            await { reader.getInt(4) != stopped && reader.getInt(4) % 2 == 0 }
            output.configure(options.copy(obsEnabled = false))
            await { reader.getInt(8) == 0 }
            output.configure(options.copy(obsScale = 50))
            await { reader.getInt(8) != 0 && reader.getInt(40) == 50 }
        }
        check(reader.getInt(8) == 0)
        error.get()?.let { throw it }
        checkObsStableMaskPublish(snap, options)
        println("OBS offscreen animation, transparent mask, shared frames, idle reader and restart passed")
    } finally {
        kernel.UnmapViewOfFile(reader)
        kernel.CloseHandle(handle)
    }
}

private fun checkObsStableMaskPublish(snap: PlaybackSnapshot, baseOptions: IslandSettings) {
    val kernel = Kernel32.INSTANCE
    val optName = "Local\\IslandOpt${UUID.randomUUID()}"
    val refName = "Local\\IslandRef${UUID.randomUUID()}"
    val optChannel = ObsChannel(optName)
    val refChannel = ObsChannel(refName)
    val optHandle = checkNotNull(kernel.OpenFileMapping(WinNT.FILE_MAP_WRITE, false, optName))
    val refHandle = checkNotNull(kernel.OpenFileMapping(WinNT.FILE_MAP_WRITE, false, refName))
    val optReader = checkNotNull(kernel.MapViewOfFile(optHandle, WinNT.FILE_MAP_WRITE, 0, 0, 0))
    val refReader = checkNotNull(kernel.MapViewOfFile(refHandle, WinNT.FILE_MAP_WRITE, 0, 0, 0))
    try {
        optChannel.use { opt ->
            refChannel.use { ref ->
                ObsCanvas().use { canvas ->
                    optReader.setInt(0, kernel.GetTickCount())
                    refReader.setInt(0, kernel.GetTickCount())

                    fun publishAndCompare(posMs: Long, cfg: IslandSettings, passToken: Boolean = true): ObsCanvas.Frame {
                        val rendered = canvas.render(snap.copy(positionMs = posMs), cfg, FloatArray(4), 0.05)
                        val expectedSize = rendered.pixels.remaining()
                        opt.publish(rendered.width, rendered.height, rendered.material, rendered.pixels, cfg,
                            if (passToken) rendered.maskToken else null)
                        ref.publish(rendered.width, rendered.height, rendered.material, rendered.pixels, cfg, null)
                        check(optReader.getInt(12) == refReader.getInt(12))
                        check(optReader.getInt(16) == refReader.getInt(16))
                        check(optReader.getInt(20) == refReader.getInt(20))
                        val optBuf = optReader.getByteBuffer(64, expectedSize.toLong())
                        val refBuf = refReader.getByteBuffer(64, expectedSize.toLong())
                        check(optBuf == refBuf) { "Optimized OBS mapping bytes diverged from full-write reference" }
                        return rendered
                    }

                    // 1. N=8 stable double-plane frames: bytes drop from 2*N*P to (N+1)*P.
                    val n = 8
                    var plane = 0L
                    repeat(n) { i ->
                        val f = publishAndCompare(i * 120L, baseOptions)
                        plane = (f.width * f.height * 4).toLong()
                    }
                    check(opt.publishedBytes == (n + 1) * plane) {
                        "Expected ${(n + 1) * plane} bytes, got ${opt.publishedBytes}"
                    }
                    check(ref.publishedBytes == 2L * n * plane)
                    check(opt.fullPublishes == 1L && opt.foregroundOnlyPublishes == (n - 1).toLong())

                    // 2. Null token forces full write.
                    val fullBeforeNull = opt.fullPublishes
                    publishAndCompare(1000L, baseOptions, passToken = false)
                    check(opt.fullPublishes == fullBeforeNull + 1)
                    // Next frame with token also does full write because null invalidated lastMaskToken.
                    publishAndCompare(1100L, baseOptions, passToken = true)
                    check(opt.fullPublishes == fullBeforeNull + 2)
                    // Following stable frame reuses mask again.
                    val fgBeforeReuse = opt.foregroundOnlyPublishes
                    publishAndCompare(1200L, baseOptions, passToken = true)
                    check(opt.foregroundOnlyPublishes == fgBeforeReuse + 1)

                    // 3. Cross-material switches (LIQUID_GLASS -> CLASSIC -> LIQUID_GLASS -> GAUSSIAN_BLUR).
                    val classic = baseOptions.copy(backgroundStyle = IslandBackgroundStyle.CLASSIC)
                    val bytesBeforeClassic = opt.publishedBytes
                    val classicFrame = publishAndCompare(1300L, classic)
                    check(classicFrame.material == 0 && classicFrame.maskToken == null)
                    check(opt.publishedBytes - bytesBeforeClassic == (classicFrame.width * classicFrame.height * 4).toLong())
                    val fullBeforeBack = opt.fullPublishes
                    publishAndCompare(1400L, baseOptions)
                    check(opt.fullPublishes == fullBeforeBack + 1)
                    val blur = baseOptions.copy(backgroundStyle = IslandBackgroundStyle.GAUSSIAN_BLUR)
                    publishAndCompare(1500L, blur)
                    check(opt.fullPublishes == fullBeforeBack + 2)

                    // 4. Geometry / scale / notch / roundness changes force full write.
                    val fullBeforeGeom = opt.fullPublishes
                    publishAndCompare(1600L, blur.copy(notch = true))
                    publishAndCompare(1700L, blur.copy(notch = true, cornerRoundness = 40))
                    publishAndCompare(1800L, blur.copy(notch = true, cornerRoundness = 40, obsScale = 150))
                    check(opt.fullPublishes == fullBeforeGeom + 3)

                    // 5. Interrupted odd sequence forces full write on next publish.
                    val stableCfg = blur.copy(notch = true, cornerRoundness = 40, obsScale = 150)
                    publishAndCompare(1850L, stableCfg) // reuse
                    val fullBeforeOdd = opt.fullPublishes
                    optReader.setInt(4, optReader.getInt(4) or 1)
                    publishAndCompare(1900L, stableCfg)
                    check(opt.fullPublishes == fullBeforeOdd + 1)

                    // 6. Sequence wrap-around near Int.MAX_VALUE preserves exact bytes & mask reuse.
                    optReader.setInt(4, Int.MAX_VALUE - 1)
                    refReader.setInt(4, Int.MAX_VALUE - 1)
                    publishAndCompare(1920L, stableCfg) // seq changes from MAX_VALUE-1 -> MAX_VALUE (odd) -> MIN_VALUE (even)
                    check(optReader.getInt(4) == Int.MIN_VALUE)
                    val fgBeforeWrap = opt.foregroundOnlyPublishes
                    publishAndCompare(1940L, stableCfg) // MIN_VALUE -> MIN_VALUE+1 (odd) -> MIN_VALUE+2 (even)
                    check(optReader.getInt(4) == Int.MIN_VALUE + 2)
                    check(opt.foregroundOnlyPublishes == fgBeforeWrap + 1)

                    // 7. New ObsCanvas never reuses old token; forces full write on first frame.
                    val fullBeforeNewCanvas = opt.fullPublishes
                    ObsCanvas().use { freshCanvas ->
                        val f = freshCanvas.render(snap.copy(positionMs = 1960L), stableCfg, FloatArray(4), 0.05)
                        opt.publish(f.width, f.height, f.material, f.pixels, stableCfg, f.maskToken)
                        ref.publish(f.width, f.height, f.material, f.pixels, stableCfg, null)
                        check(opt.fullPublishes == fullBeforeNewCanvas + 1)
                        val sz = f.pixels.remaining().toLong()
                        check(optReader.getByteBuffer(64, sz) == refReader.getByteBuffer(64, sz))
                    }
                }
            }
        }
    } finally {
        kernel.UnmapViewOfFile(optReader)
        kernel.CloseHandle(optHandle)
        kernel.UnmapViewOfFile(refReader)
        kernel.CloseHandle(refHandle)
    }
}
