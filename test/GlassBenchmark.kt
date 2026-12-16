// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop
import io.github.gaboron.spwisland.ui.IslandHoverGeometry
import io.github.gaboron.spwisland.ui.IslandHoverMotion
import org.jetbrains.skia.*
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.Library
import org.jetbrains.skiko.graphicapi.DirectXOffscreenContext
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos

/**
 * Windows, JDK 25, Direct3D 12. Run gradlew glassBenchmark, optionally with
 * --args="record D:/temp/baseline" or --args="compare D:/temp/baseline".
 * Use an empty external directory and the same driver for both runs.
 * Use --args="assess D:/temp/baseline" for non-identical algorithms. This reports
 * RGB and temporal errors on visible pixels without weakening strict compare.
 * No desktop capture, window, music, Present or host. Source preparation and
 * pixel readback are outside the timed draw + synchronous GPU completion.
 */
@OptIn(ExperimentalSkikoApi::class)
object GlassBenchmark {
    private const val cycle = 24
    private enum class Scene(val scale: Float, val notch: Boolean = false) {
        GAME(1.5f), EDGE(1.25f, true), HIGH_DPI(2f), MORPH(1.5f, true), STATIC(1.5f)
    }

    @JvmStatic fun main(args: Array<String>) {
        require(args.isEmpty() || args.size == 2 && args[0] in setOf("record", "compare", "assess"))
        val directory = args.getOrNull(1)?.let(::File)
        val record = args.firstOrNull() == "record"
        if (record) require(checkNotNull(directory).mkdirs() || directory.list()?.isEmpty() == true)
        Library.load()
        DirectXOffscreenContext().use { device ->
            for (scene in Scene.entries) {
                Run(device.directContext, scene).use { run ->
                    if (directory != null) run.verify(directory, args[0])
                    run.measure()
                }
            }
        }
    }

    private class Run(val context: DirectContext, val scene: Scene) : AutoCloseable {
        private val scale = scene.scale
        private val width = if (scene == Scene.HIGH_DPI) 600 else 360
        private val height = if (scene == Scene.HIGH_DPI) 90 else 48
        private val resources = IslandGpuResources()
        private val glass = IslandLiquidGlass()
        private val contrast = IslandLyricContrast()
        private val stroke = Paint().apply { color = Color.WHITE }
        private val mark = PathBuilder().use {
            it.addRect(Rect.makeXYWH(96f, 20f, 120f, 2f))
            it.detach()
        }
        private fun surface(w: Int, h: Int) = Surface.makeRenderTarget(context, true,
            ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL))
        private val margin = if (scene == Scene.MORPH) 112 else 48
        private val output = surface(((width + 2 * margin) * scale).toInt(), ((height + 16) * scale).toInt())
        private val desktop = surface((width * scale).toInt() + 640, (height * scale).toInt() + 448)
        private val shapes = List(cycle) { i ->
            val reveal = if (scene == Scene.MORPH) .62 + .38 * cos(i * 2 * PI / cycle) else 1.0
            IslandHoverGeometry.frame(width, height, scene.notch, 95, IslandHoverMotion.Pose(reveal))
        }
        private var source: Image? = null
        private var sample: WindowsDesktopBackdrop.Sample? = null
        private var serial = 0L

        private fun prepare(i: Int) {
            if (scene == Scene.STATIC && sample != null) return
            val canvas = desktop.canvas
            canvas.clear(if (i < cycle / 2) 0xff123589.toInt() else 0xfff59e23.toInt())
            repeat(18) { j ->
                val x = ((j * 137 + i * 57) % desktop.width).toFloat()
                canvas.drawRect(Rect.makeXYWH(x, 0f, 5f + j, desktop.height.toFloat()),
                    resources.fill(if (j % 2 == 0) Color.WHITE else Color.BLACK))
            }
            canvas.drawCircle(380f + 17 * i, if (scene.notch) 8f else 240f, 56f, resources.fill(0xff29dd99.toInt()))
            source?.close()
            source = desktop.makeImageSnapshot()
            val pixels = WindowsDesktopBackdrop.Pixels(++serial, null, source, 0, 0, desktop.width,
                desktop.height, 0, 0, desktop.width, desktop.height)
            sample = WindowsDesktopBackdrop.Sample(pixels, 320f, if (scene.notch) 0f else 224f, scale, scale)
            context.flushAndSubmit(desktop, true)
        }

        private fun draw(i: Int) {
            val frame = shapes[if (scene == Scene.MORPH) i else 0]
            val path = resources.path(frame.shape)
            val canvas = output.canvas
            canvas.clear(0)
            canvas.scoped {
                canvas.scale(scale, scale)
                canvas.translate(margin.toFloat(), 4f)
                canvas.clipPath(path, ClipMode.INTERSECT, true)
                check(glass.draw(canvas, path, frame.shape, frame.maskKey, height - 1f,
                    checkNotNull(sample), 50, i.toFloat() / cycle, 0f, width, context = context)) { glass.failure.orEmpty() }
                contrast.begin(glass.materialShader, canvas.localToDeviceAsMatrix33, context)
                contrast.prepareLine(canvas, 96f, 216f, 0f, 40f, Color.WHITE)
                check(contrast.draw(canvas, mark, stroke))
                glass.drawHighlight(canvas, path)
                check(glass.failure == null)
            }
            context.flushAndSubmit(output, true)
        }

        fun verify(directory: File, mode: String) {
            val difference = if (mode == "assess") GlassFrameDifference() else null
            var previous: ByteArray? = null
            repeat(cycle) { i ->
                prepare(i)
                draw(i)
                val bytes = Bitmap().use { pixels ->
                    check(pixels.allocN32Pixels(output.width, output.height))
                    check(output.readPixels(pixels, 0, 0))
                    if (i == 0) check(pixels.getColor(output.width / 2, (scale * 14).toInt()) ushr 24 != 0)
                    Image.makeFromBitmap(pixels).use { image ->
                        checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes }
                    }
                }
                if (previous != null) check(previous.contentEquals(bytes) == (scene == Scene.STATIC))
                previous = bytes
                val file = File(directory, "$scene-$i.png")
                when {
                    mode == "record" -> file.writeBytes(bytes)
                    difference != null -> difference.add(file, bytes)
                    else -> check(bytes.contentEquals(file.readBytes())) { "Frame changed: $file" }
                }
            }
            difference?.report(scene.name)
        }

        fun measure() {
            repeat(3 * cycle) {
                prepare(it % cycle)
                draw(it % cycle)
            }
            val ns = LongArray(16 * cycle) {
                val i = it % cycle
                prepare(i)
                val start = System.nanoTime()
                draw(i)
                System.nanoTime() - start
            }
            ns.sort()
            fun ms(p: Double) = ns[((ns.size - 1) * p).toInt()] / 1e6
            println(String.format(Locale.ROOT, "%s n=%d p50=%.4f p95=%.4f p99=%.4f mean=%.4f ms",
                scene, ns.size, ms(.5), ms(.95), ms(.99), ns.average() / 1e6))
        }

        override fun close() {
            contrast.close()
            mark.close()
            stroke.close()
            glass.close()
            resources.close()
            source?.close()
            desktop.close()
            output.close()
        }
    }
}
