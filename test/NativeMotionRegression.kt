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
    check(WindowsEngine.available)
    val sampler = LyricMotionBatch()
    fun compare(words: List<Word>, counts: List<Int>, times: Iterable<Long>) {
        val bounds = Rectangle2D.Double()
        val cell = WordGeometry.Cluster(bounds, bounds)
        val geometry = counts.map { WordGeometry.Cell(bounds, List(it) { cell }) }
        for (flags in listOf(null, BooleanArray(words.size) { true }, BooleanArray(words.size) { it % 2 == 0 })) {
            for (time in times) {
                sampler.sample(words, geometry, flags, time)
                check(sampler.nativeActive)
                var slot = 0
                for ((i, word) in words.withIndex()) {
                    repeat(counts[i]) { j ->
                        val expected = AmllMotion.word(word, time, j, counts[i], i == words.lastIndex, flags?.get(i) ?: false)
                        check(abs(sampler.xEm(slot) - expected.xEm) < 1e-10 &&
                            abs(sampler.yEm(slot) - expected.yEm) < 1e-10 &&
                            abs(sampler.scale(slot) - expected.scale) < 1e-10 &&
                            abs(sampler.glow(slot) - expected.glow) < 1e-10) {
                            "Motion differs at time=$time, word=$i, cluster=$j"
                        }
                        slot++
                    }
                }
            }
        }
    }
    compare(listOf(Word(0, 0, ""), Word(500, 900, "a"), Word(800, 2400, "rain"),
        Word(2600, 8800, "唱")), listOf(0, 1, 4, 1), (-500L..14_000L step 8) + listOf(2400L, 0L, 800L))
    compare(listOf(Word(0, 2000, "x".repeat(512))), listOf(512), listOf(0L, 1200L, 4000L))
    compare(List(512) { Word(it.toLong(), it + 1000L, "a") }, List(512) { 1 }, listOf(1100L))

    // A malformed record cannot write past a short direct output buffer.
    val input = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asLongBuffer()
    val output = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asDoubleBuffer()
    input.put(2, 2L)
    check(WindowsEngine.sampleMotion(input, 1, 0, output) < 0)
    input.put(2, -1L)
    check(WindowsEngine.sampleMotion(input, 1, 0, output) < 0)
    check(WindowsEngine.sampleMotion(input, 2, 0, output) < 0)
    Surface.makeRasterN32Premul(260, 88).use(::compareRenderedMotion)
    println("Native word motion, buffer bounds, seeks and offscreen lyric frames passed")
}

@OptIn(ExperimentalSkikoApi::class)
internal fun checkNativeMotionGpu() {
    Library.load()
    DirectXOffscreenContext().use { device ->
        val info = ImageInfo(260, 88, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        Surface.makeRenderTarget(device.directContext, true, info).use(::compareRenderedMotion)
    }
    println("Native and JVM motion match in Direct3D 12 offscreen lyric frames")
}

private fun compareRenderedMotion(surface: Surface) {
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
    val native = lazy { LyricMotionBatch() }
    val reference = lazy { LyricMotionBatch(useNative = false) }
    IslandGpuResources().use { resources ->
        val actual = IslandGpuLyrics(resources, native)
        val expected = IslandGpuLyrics(resources, reference)
        try {
            Bitmap().use { pixels ->
                check(pixels.allocN32Pixels(260, 88))
                fun draw(painter: IslandGpuLyrics, time: Long, detailed: Boolean = true): ByteArray {
                    surface.canvas.clear(0)
                    painter.line(surface.canvas, shaped, text, words, time, 10f, 58f, 240f,
                        36f, true, detailed, IslandTheme.DARK.info, 1f, longTones)
                    check(surface.readPixels(pixels, 0, 0))
                    return checkNotNull(pixels.readPixels())
                }
                draw(actual, 500, detailed = false)
                check(!native.isInitialized())
                var previous: ByteArray? = null
                var changes = 0
                for (time in (1250L..1750L step 10) + listOf(0L, 449L, 2450L, 4000L, 1250L)) {
                    val frame = draw(actual, time)
                    check(native.isInitialized() && native.value.nativeActive && frame.contentEquals(draw(expected, time))) {
                        "C++ and Kotlin lyric pixels differ at $time ms"
                    }
                    if (!frame.contentEquals(previous)) changes++
                    previous = frame
                }
                check(changes > 30)
            }
        } finally {
            actual.adaptiveContrast.close()
            expected.adaptiveContrast.close()
        }
    }
}
