// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop
import io.github.gaboron.spwisland.ui.IslandHoverGeometry
import io.github.gaboron.spwisland.ui.IslandHoverMotion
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
    checkGlassFrames()
    checkGlassProgress()
    checkGlassContour()
    checkPackedDistance()
    println("Glass material, lyric contrast reuse, scrolling and shader lifetime checks passed")
}

// Cross several batches, leave the closing edge in a partial batch and
// check distances to all four sides independently of the shader implementation.
private fun checkPackedDistance() {
    val shape = java.awt.geom.Path2D.Double().apply {
        moveTo(20.0, 20.0)
        for (i in 1..80) lineTo(20.0 + i, 20.0)
        lineTo(100.0, 60.0)
        lineTo(20.0, 60.0)
        closePath()
    }
    IslandGpuResources().use { resources ->
        IslandGlassContour().use { contour ->
            contour.update(resources.path(shape), shape, shape, 1f, 1f)
            Surface.makeRasterN32Premul(160, 120).use { surface ->
                Paint().use { paint ->
                    paint.shader = contour.shader
                    surface.canvas.drawPaint(paint)
                }
                Bitmap().use { bitmap ->
                    check(bitmap.allocN32Pixels(surface.width, surface.height))
                    check(surface.readPixels(bitmap, 0, 0))
                    fun checkPoint(x: Int, y: Int, distance: Double, inside: Boolean) {
                        val color = bitmap.getColor(x - contour.originX.toInt(), y - contour.originY.toInt())
                        val red = color ushr 16 and 255
                        val green = color ushr 8 and 255
                        check(kotlin.math.abs(red - distance * 255 / IslandGlassShaders.DISTANCE_RANGE) <= 1)
                        check(green == if (inside) 255 else 0)
                    }
                    checkPoint(68, 24, 4.5, true)
                    checkPoint(94, 40, 5.5, true)
                    checkPoint(63, 56, 3.5, true)
                    checkPoint(19, 40, .5, false)
                    checkPoint(0, 0, kotlin.math.hypot(19.5, 19.5), false)
                }
            }
        }
    }
}

// Changing tessellation and DPI must not leak segments from a prior contour.
private fun checkGlassContour() {
    IslandGpuResources().use { resources ->
        IslandGlassContour().use { cached ->
            Surface.makeRasterN32Premul(640, 240).use { target ->
                Bitmap().use { pixels ->
                    check(pixels.allocN32Pixels(target.width, target.height))
                    fun render(contour: IslandGlassContour, frame: IslandHoverGeometry.Frame, scale: Float): ByteArray {
                        contour.update(resources.path(frame.shape), frame.shape, frame.maskKey, scale, scale)
                        Paint().use { paint ->
                            paint.shader = checkNotNull(contour.shader)
                            target.canvas.drawPaint(paint)
                        }
                        check(target.readPixels(pixels, 0, 0))
                        return checkNotNull(pixels.readPixels())
                    }
                    fun compare(width: Int, notch: Boolean, reveal: Double, scale: Float) {
                        val frame = IslandHoverGeometry.frame(width, 48, notch, 95, IslandHoverMotion.Pose(reveal))
                        val actual = render(cached, frame, scale)
                        IslandGlassContour().use { fresh ->
                            check(actual.contentEquals(render(fresh, frame, scale)))
                        }
                    }
                    compare(180, false, 1.0, 1f)
                    compare(240, false, 1.0, 1f)
                    compare(240, false, .42, 2f)
                    compare(180, true, .75, 2f)
                    compare(180, true, 1.02, 1f)
                    compare(180, false, 1.0, 1f)
                }
            }
        }
    }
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

// Compare the bounded snapshot path with the full desktop picture on changing input.
private fun checkGlassFrames() {
    val bounds = Rect.makeWH(120f, 48f)
    Surface.makeRasterN32Premul(640, 384).use { desktop ->
        Surface.makeRasterN32Premul(120, 48).use { target ->
            fun render(image: IslandGlassImage, layer: String): ByteArray {
                val probe = IslandGlassShaders.DESKTOP_COORDINATES +
                    "half4 main(float2 coord) { return $layer.eval(desktop(coord)); }"
                RuntimeEffect.makeForShader(probe).use { effect ->
                    RuntimeShaderBuilder(effect).use { program ->
                        image.bind(program)
                        Paint().use { paint ->
                            program.makeShader().use { paint.shader = it }
                            target.canvas.drawPaint(paint)
                        }
                    }
                }
                return Bitmap().use { bitmap ->
                    check(bitmap.allocN32Pixels(target.width, target.height))
                    check(target.readPixels(bitmap, 0, 0))
                    checkNotNull(bitmap.readPixels())
                }
            }
            IslandGlassImage().use { cached ->
                var previous: ByteArray? = null
                repeat(6) { index ->
                    desktop.canvas.clear(if (index % 2 == 0) Color.BLUE else Color.RED)
                    Paint().use { paint ->
                        paint.color = Color.WHITE
                        desktop.canvas.drawCircle(252f + index * 9, 156f, 31f, paint)
                    }
                    desktop.makeImageSnapshot().use { image ->
                        val pixels = WindowsDesktopBackdrop.Pixels(index + 1L, null, image,
                            -640, 0, 640, 384, -640, 0, 0, 384)
                        val scale = if (index < 3) 1f else 1.25f
                        val sample = WindowsDesktopBackdrop.Sample(pixels, -448f + index * 4, 128f, scale, scale)
                        cached.update(sample, bounds) { w, h ->
                            check(w < image.width && h < image.height)
                            Surface.makeRasterN32Premul(w, h)
                        }
                        cached.update(sample, bounds) { _, _ -> error("Repeated filter pass") }
                        IslandGlassImage().use { full ->
                            full.update(sample)
                            val center = render(cached, "content")
                            check(!center.contentEquals(previous))
                            previous = center
                            check(center.contentEquals(render(full, "content")))
                            for (layer in listOf("transitionContent", "edgeContent")) {
                                check(render(cached, layer).contentEquals(render(full, layer)))
                            }
                            val moved = sample.copy(islandX = sample.islandX + 1f)
                            cached.update(moved, bounds) { _, _ -> error("Moved inside the same tile") }
                            full.update(moved)
                            val shifted = render(cached, "content")
                            check(!center.contentEquals(shifted) && shifted.contentEquals(render(full, "content")))
                        }
                    }
                }
            }
        }
    }
}
