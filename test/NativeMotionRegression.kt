// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.Word
import io.github.gaboron.spwisland.longtone.LongToneAnalysis
import io.github.gaboron.spwisland.platform.WindowsEngine
import io.github.gaboron.spwisland.ui.*
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.Surface
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.Library
import org.jetbrains.skiko.graphicapi.DirectXOffscreenContext
import java.awt.Font
import java.awt.geom.Rectangle2D
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal fun checkNativeMotion() {
    val sampler = LyricMotionBatch()
    val bounds = Rectangle2D.Double()
    val cluster = WordGeometry.Cluster(bounds, bounds)
    fun cell(count: Int) = WordGeometry.Cell(bounds, List(count) { cluster })
    val words = listOf(Word(0, 0, ""), Word(0, 2000, "rain"), Word(2000, 2800, "a"))
    val geometry = listOf(cell(0), cell(4), cell(1))
    // Reference samples from the accepted curves. A silent cell has no slot.
    fun verify(x: Double, y: Double, scale: Double, glow: Double) {
        check(abs(sampler.xEm(1) - x) < 1e-10 && abs(sampler.yEm(1) - y) < 1e-10)
        check(abs(sampler.scale(1) - scale) < 1e-10 && abs(sampler.glow(1) - glow) < 1e-10)
    }
    val flags = booleanArrayOf(false, true, false)
    sampler.sample(words, geometry, flags, 500)
    verify(-.009019673826743, -.068759497824446, 1.030065579422476, .240524635379806)
    sampler.sample(words, geometry, flags, 1250)
    verify(-.017838511535095, -.103310205218044, 1.059461705116983, .475693640935865)
    sampler.sample(words, geometry, null, 1250)
    check(sampler.scale(1) == 1.0 && sampler.glow(1) == 0.0 && sampler.yEm(1) < 0)
    sampler.sample(words.take(2), geometry.take(2), flags, 1250)
    verify(-.028005761997651, -.113717379158738, 1.093352539992172, .560115239953029)
    sampler.sample(words, geometry, flags, -500)
    verify(0.0, 0.0, 1.0, 0.0)
    check(abs(WindowsEngine.lineProgress(.5) - 1.0336003592622465) < 1e-12)

    val limit = WordGeometry.MAX_CELLS
    sampler.sample(listOf(Word(0, 2000, "x".repeat(limit))), listOf(cell(limit)), booleanArrayOf(true), 1200)
    check(sampler.glow(limit - 1) > 0 && sampler.xEm(0) < 0 && sampler.xEm(limit - 1) > 0)
    sampler.sample(List(limit) { Word(it.toLong(), it + 1000L, "a") }, List(limit) { cell(1) }, null, 1100)
    check(sampler.scale(limit - 1) == 1.0 && sampler.yEm(limit - 1) in -.05..-.01)

    // A malformed record cannot write past a short direct output buffer.
    val input = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asLongBuffer()
    val output = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asDoubleBuffer()
    input.put(2, 2L)
    check(WindowsEngine.sampleMotion(input, 1, 0, output) < 0)
    input.put(2, -1L)
    check(WindowsEngine.sampleMotion(input, 1, 0, output) < 0)
    check(WindowsEngine.sampleMotion(input, 2, 0, output) < 0)
    Surface.makeRasterN32Premul(260, 88).use(::checkRenderedMotion)
    checkDrawingBuffers()
    checkClippedLyrics()
    println("Native word motion, buffer bounds, seeks and offscreen lyric frames passed")
}

private fun checkClippedLyrics() {
    val words = List(130) { i -> Word(i * 100L, (i + 1) * 100L, if (i == 129) "B" + " ".repeat(2049) else "A") }
    val text = words.joinToString("") { it.text }
    val shaped = LyricTypography.shape(text, Font("Dialog", Font.PLAIN, 24))
    IslandGpuResources().use { resources ->
        val lyrics = IslandGpuLyrics(resources)
        try {
            Surface.makeRasterN32Premul(280, 72).use { surface ->
                Bitmap().use { bitmap ->
                    check(bitmap.allocN32Pixels(280, 72))
                    fun draw(time: Long): ByteArray {
                        surface.canvas.clear(0)
                        lyrics.line(surface.canvas, shaped, text, words, time, 8f, 44f, 264f, 24f,
                            true, true, IslandTheme.DARK.info, 1f)
                        check(surface.readPixels(bitmap, 0, 0))
                        return checkNotNull(bitmap.readPixels())
                    }
                    val first = draw(50)
                    val last = draw(12900)
                    check(last.any { it != 0.toByte() } && !first.contentEquals(last))
                    check(draw(50).contentEquals(first))
                }
            }
        } finally {
            lyrics.adaptiveContrast.close()
        }
    }
}

private fun checkDrawingBuffers() {
    val source = intArrayOf(0x00ff88aa, 0x8001ff7f.toInt(), 0xff123456.toInt())
    val result = ByteArray(12)
    NativeDraw.premultiply(source, result)
    check(result.contentEquals(byteArrayOf(0, 0, 0, 0, 63, -128, 0, -128, 86, 52, 18, -1)))
    check(runCatching { NativeDraw.premultiply(source, ByteArray(11)) }.exceptionOrNull() is IllegalStateException)
    val shortCurve = ByteBuffer.allocateDirect(24).order(ByteOrder.nativeOrder()).asDoubleBuffer()
    shortCurve.put(0, 3.0)
    PathBuilder().use { builder ->
        check(runCatching { NativeDraw.append(builder, shortCurve, 3) }.exceptionOrNull() is IllegalStateException)
    }
}

@OptIn(ExperimentalSkikoApi::class)
internal fun checkNativeMotionGpu() {
    Library.load()
    DirectXOffscreenContext().use { device ->
        val info = ImageInfo(260, 88, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        Surface.makeRenderTarget(device.directContext, true, info).use(::checkRenderedMotion)
    }
    println("Native motion, seeking and settling passed in Direct3D 12 offscreen lyric frames")
}

private fun checkRenderedMotion(surface: Surface) {
    val words = listOf(Word(0, 450, "a"), Word(450, 2450, "rain"))
    val text = words.joinToString("") { it.text }
    val shaped = LyricTypography.shape(text, Font("Dialog", Font.PLAIN, 36))
    val deadline = System.nanoTime() + 5_000_000_000L
    while (WordGeometry.ready(shaped, text, words) == null) {
        check(System.nanoTime() < deadline) { "Glyph preparation timed out" }
        Thread.sleep(5)
    }
    val longTones = LongToneAnalysis()
    check(longTones.forWords(words).last())
    IslandGpuResources().use { resources ->
        val actual = IslandGpuLyrics(resources)
        try {
            Bitmap().use { pixels ->
                check(pixels.allocN32Pixels(260, 88))
                fun draw(time: Long, detailed: Boolean = true): ByteArray {
                    surface.canvas.clear(0)
                    actual.line(surface.canvas, shaped, text, words, time, 10f, 58f, 240f,
                        36f, true, detailed, IslandTheme.DARK.info, 1f, longTones)
                    check(surface.readPixels(pixels, 0, 0))
                    return checkNotNull(pixels.readPixels())
                }
                val still = draw(1250, detailed = false)
                val start = draw(1250)
                check(!still.contentEquals(start))
                var previous = start
                var changes = 0
                for (time in 1260L..1750L step 10) {
                    val frame = draw(time)
                    if (!frame.contentEquals(previous)) changes++
                    previous = frame
                }
                check(changes > 30)
                check(draw(4000).contentEquals(draw(4500)))
                check(draw(1250).contentEquals(start)) { "Seeking must reproduce the original long tone" }
            }
        } finally {
            actual.adaptiveContrast.close()
        }
    }
}
