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
        println("OBS offscreen animation, transparent mask, shared frames, idle reader and restart passed")
    } finally {
        kernel.UnmapViewOfFile(reader)
        kernel.CloseHandle(handle)
    }
}
