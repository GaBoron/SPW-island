// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.Word
import io.github.gaboron.spwisland.core.LyricWordTiming
import io.github.gaboron.spwisland.ui.*
import org.jetbrains.skia.*
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.Library
import org.jetbrains.skiko.graphicapi.DirectXOffscreenContext
import java.awt.Font
import java.io.File
import java.lang.management.ManagementFactory
import java.util.Locale

/** Direct3D draw submission and completion, excluding shaping, readback and disk IO. */
@OptIn(ExperimentalSkikoApi::class)
object LyricBenchmark {
    @JvmStatic fun main(args: Array<String>) {
        require(args.isEmpty() || args.size == 2 && args[0] in setOf("record", "compare"))
        val directory = args.getOrNull(1)?.let(::File)
        if (args.firstOrNull() == "record") {
            check(checkNotNull(directory).mkdirs() || directory.list()?.isEmpty() == true)
        }
        Library.load()
        DirectXOffscreenContext().use { device ->
            val context = device.directContext
            val info = ImageInfo(720, 128, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
            Surface.makeRenderTarget(context, true, info).use { surface ->
                IslandGpuResources().use { resources ->
                    val lyrics = IslandGpuLyrics(resources)
                    try {
                        for ((name, count) in listOf("SHORT" to 6, "SCROLL" to 40, "LONG" to 100,
                            "CLIPPED" to 40, "OVERFLOW" to 640)) {
                            val words = List(count) { i ->
                                val offset = (i - count / 2) * 225L
                                val text = when {
                                    i == count / 2 -> "rain"
                                    name == "OVERFLOW" -> "abcd"[i % 4].toString()
                                    else -> "风云山海"[i % 4].toString()
                                }
                                Word(offset, offset + 225, text)
                            }.toMutableList()
                            words[count / 2] = Word(0, 2000, "rain")
                            // Exceed the optional geometry budget with blank advances. This exercises
                            // the timed clip path used while waiting for background glyph preparation.
                            if (name == "CLIPPED") words[count - 1] = words.last().copy(text = " ".repeat(2049))
                            run(name, words, lyrics, surface, context, directory, args.firstOrNull())
                        }
                    } finally {
                        lyrics.adaptiveContrast.close()
                    }
                }
            }
        }
    }

    private fun run(name: String, words: List<Word>, lyrics: IslandGpuLyrics, surface: Surface,
                    context: DirectContext, directory: File?, mode: String?) {
        val text = words.joinToString("") { it.text }
        val shaped = LyricTypography.shape(text, Font("Dialog", Font.PLAIN, 32))
        val deadline = System.nanoTime() + 10_000_000_000L
        while (name != "CLIPPED" && words.size <= WordGeometry.MAX_CELLS &&
            WordGeometry.ready(shaped, text, words) == null) {
            check(System.nanoTime() < deadline) { "Geometry preparation timed out" }
            Thread.sleep(5)
        }
        val flags = LyricWordTiming(words).longTones()
        val theme = IslandTheme.DARK
        val colors = LyricColors(theme.foreground, theme.dim, theme.outline)
        fun draw(i: Int) {
            val canvas = surface.canvas
            canvas.clear(0)
            canvas.scoped {
                canvas.scale(1.5f, 1.5f)
                lyrics.line(canvas, shaped, text, words, (i - 8) * 88L, 16f, 54f, 448f, 32f, true, true,
                    colors, if (i < 6) .61f else 1f, flags)
            }
        }
        if (directory != null) Bitmap().use { bitmap ->
            check(bitmap.allocN32Pixels(surface.width, surface.height))
            repeat(36) { i ->
                draw(i)
                check(surface.readPixels(bitmap, 0, 0))
                val bytes = checkNotNull(bitmap.readPixels())
                check(bytes.any { it != 0.toByte() })
                val file = File(directory, "$name-$i.bgra")
                if (mode == "record") file.writeBytes(bytes)
                else check(file.readBytes().contentEquals(bytes)) { "Frame changed: $file" }
            }
        }
        repeat(108) {
            draw(it % 36)
            context.flushAndSubmit(surface, true)
        }
        val submit = LongArray(360)
        val total = LongArray(submit.size)
        val memory = (ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean)
            ?.takeIf { it.isThreadAllocatedMemorySupported && it.isThreadAllocatedMemoryEnabled }
        val before = memory?.currentThreadAllocatedBytes
        for (i in total.indices) {
            val start = System.nanoTime()
            draw(i % 36)
            submit[i] = System.nanoTime() - start
            context.flushAndSubmit(surface, true)
            total[i] = System.nanoTime() - start
        }
        if (memory != null && before != null) {
            val allocated = memory.currentThreadAllocatedBytes - before
            println("$name render-thread heap bytes/frame=${allocated / total.size}")
        }
        submit.sort()
        total.sort()
        fun LongArray.ms(percent: Int) = this[(size - 1) * percent / 100] / 1e6
        println(String.format(Locale.ROOT, "%s n=%d submit p50=%.4f p95=%.4f total p50=%.4f p95=%.4f ms",
            name, total.size, submit.ms(50), submit.ms(95), total.ms(50), total.ms(95)))
    }
}
