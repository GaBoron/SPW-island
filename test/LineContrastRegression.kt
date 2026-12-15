// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop
import org.jetbrains.skia.*
import java.awt.geom.Rectangle2D

internal fun checkLineContrast() {
    val created = mutableListOf<Shader>()
    LineContrastCache().use { cache ->
        fun line(x: Float = 0f, y: Float = 0f, right: Float = 120f, color: Int = Color.WHITE) =
            cache.next().resolve(floatArrayOf(1f, 0f, x, 0f, 1f, y, 0f, 0f, 1f), 0f, right, 18f, 4f, color) {
                Shader.makeColor(Color.BLACK).also { created.add(it) }
            }

        Shader.makeColor(Color.WHITE).use { background ->
            cache.beginFrame(background)
            val main = line()
            val translation = line(y = 25f)
            cache.beginFrame(background)
            check(line(color = 0x7fffffff) === main && line(y = 25f) === translation)
            cache.beginFrame(background)
            val scrolled = line(x = .001f)
            check(main.isClosed && !scrolled.isClosed && line(y = 25f) === translation)
            cache.beginFrame(background)
            val narrower = line(x = .001f, right = 119f)
            check(scrolled.isClosed && !narrower.isClosed)
            cache.beginFrame(background)
            check(translation.isClosed)
            val recolored = line(x = .001f, right = 119f, color = Color.RED)
            check(narrower.isClosed && !recolored.isClosed)
        }
        Shader.makeColor(Color.WHITE).use { replacement ->
            cache.beginFrame(replacement)
            check(created.all { it.isClosed })
            repeat(64) { check(!line(y = it.toFloat()).isClosed) }
            check(created.count { !it.isClosed } <= 16)
        }
    }
    check(created.all { it.isClosed })
    checkGlassProgress()
    println("Glass material, lyric contrast reuse, scrolling and shader lifetime checks passed")
}

// Record the real material without a GPU or a desktop capture session.
private fun checkGlassProgress() {
    val shape = Rectangle2D.Float(0f, 0f, 96f, 48f)
    Surface.makeRasterN32Premul(96, 48).use { source ->
        source.canvas.clear(Color.WHITE)
        source.makeImageSnapshot().use { image ->
            val pixels = WindowsDesktopBackdrop.Pixels(1, null, image, 0, 0, 96, 48, 0, 0, 96, 48)
            val sample = WindowsDesktopBackdrop.Sample(pixels, 0f, 0f, 1f, 1f)
            PictureRecorder().use { recorder ->
                val canvas = recorder.beginRecording(Rect.makeWH(96f, 48f))
                IslandGpuResources().use { resources ->
                    val path = resources.path(shape)
                    IslandLiquidGlass().use { glass ->
                        fun material(progress: Float, fill: Float, opacity: Int = 50): Shader {
                            check(glass.draw(canvas, path, shape, shape, 48f, sample, opacity, progress, fill, 96))
                            return checkNotNull(glass.materialShader)
                        }
                        val initial = material(.1f, 0f)
                        check(material(.2f, 0f) === initial)
                        val filled = material(.2f, 1f)
                        check(filled !== initial && material(.3f, 1f) !== filled)
                        // During fade-out, 2% still uploads one alpha step. At 1.9% it rounds to zero.
                        val fading = material(.3f, .020f)
                        val lastVisible = material(.4f, .020f)
                        check(lastVisible !== fading)
                        val invisible = material(.4f, .019f)
                        check(invisible !== lastVisible)
                        check(material(.5f, .019f) === invisible && material(.6f, 0f) === invisible)
                        check(material(.6f, .020f) !== invisible)
                        val tinted = material(.3f, 1f, 75)
                        check(material(.3f, 1f, 50) !== tinted)
                    }
                }
                recorder.finishRecordingAsPicture().close()
            }
        }
    }
}
