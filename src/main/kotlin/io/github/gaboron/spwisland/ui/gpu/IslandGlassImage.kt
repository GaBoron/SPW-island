// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop
import org.jetbrains.skia.*
import kotlin.math.ceil
import kotlin.math.floor

/** Clear-rim, transition and soft-center filters of the same crop, cached per desktop frame and DPI. */
internal class IslandGlassImage : AutoCloseable {
    private var region: IRect? = null
    private val sampling = FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)
    private var source: WindowsDesktopBackdrop.Pixels? = null
    private var scaleX = 0f
    private var scaleY = 0f
    private var offsetX = 0f
    private var offsetY = 0f
    private val blurFilters = mutableMapOf<Float, ImageFilter>()
    private var image: Image? = null
    private var filtered: Shader? = null
    private var filteredTransition: Shader? = null
    private var filteredEdge: Shader? = null
    var generation = 0L
        private set

    // The native crop includes spare tiles for window motion. Bound only the output:
    // Skia still reads the full desktop image for blur taps outside this rectangle.
    private fun filterRegion(sample: WindowsDesktopBackdrop.Sample, bounds: Rect): IRect {
        val pixels = sample.pixels
        val x = sample.islandX - pixels.x
        val y = sample.islandY - pixels.y
        val pad = IslandGlassShaders.FILTER_OUTPUT_PADDING
        fun start(value: Float) = maxOf(0, floor(value / 32).toInt() * 32)
        fun end(value: Float, limit: Int) = minOf(limit, ceil(value / 32).toInt() * 32)
        return IRect.makeLTRB(
            start(x + (bounds.left - pad) * sample.scaleX),
            start(y + (bounds.top - pad) * sample.scaleY),
            end(x + (bounds.right + pad) * sample.scaleX, pixels.width),
            end(y + (bounds.bottom + pad) * sample.scaleY, pixels.height)
        )
    }

    fun update(sample: WindowsDesktopBackdrop.Sample, bounds: Rect? = null,
               target: ((Int, Int) -> Surface?)? = null) {
        val pixels = sample.pixels
        val output = if (bounds != null && target != null) filterRegion(sample, bounds) else null
        val nextX = sample.islandX - pixels.x - (output?.left ?: 0)
        val nextY = sample.islandY - pixels.y - (output?.top ?: 0)
        val dpiChanged = scaleX != sample.scaleX || scaleY != sample.scaleY
        if (source !== pixels || dpiChanged || region != output) {
            if (dpiChanged) releaseFilters()
            val surface = output?.let { target?.invoke(it.width, it.height) }
            surface.use { upload(sample, it, output) }
            scaleX = sample.scaleX
            scaleY = sample.scaleY
            region = output
        } else if (offsetX == nextX && offsetY == nextY) return
        offsetX = nextX
        offsetY = nextY
        generation++
    }

    // Resolve logical-to-physical coordinates once in the lens program. All three
    // sampled layers use the same crop, including when only the window moves.
    fun bind(program: RuntimeShaderBuilder) {
        program.child("content", checkNotNull(filtered))
        program.child("transitionContent", checkNotNull(filteredTransition))
        program.child("edgeContent", checkNotNull(filteredEdge))
        program.uniform("deviceScale", scaleX, scaleY)
        program.uniform("captureOffset", offsetX, offsetY)
    }

    private fun upload(sample: WindowsDesktopBackdrop.Sample, surface: Surface?, output: IRect?) {
        val pixels = sample.pixels
        val owned = if (pixels.texture == null) Image.makeRaster(ImageInfo(pixels.width, pixels.height,
            ColorType.BGRA_8888, ColorAlphaType.OPAQUE), checkNotNull(pixels.data), pixels.width * 4) else null
        val nextImage = pixels.texture ?: checkNotNull(owned)
        val nextShader = try {
            filter(nextImage, sample, surface, output, IslandGlassShaders.CENTER_BLUR_SIGMA)
        } catch (error: Throwable) { owned?.close(); throw error }
        val nextTransition = try {
            filter(nextImage, sample, surface, output, IslandGlassShaders.TRANSITION_BLUR_SIGMA)
        } catch (error: Throwable) { nextShader.close(); owned?.close(); throw error }
        val nextEdge = try {
            filter(nextImage, sample, surface, output, IslandGlassShaders.EDGE_BLUR_SIGMA)
        } catch (error: Throwable) { nextTransition.close(); nextShader.close(); owned?.close(); throw error }
        filtered?.close(); filteredTransition?.close(); filteredEdge?.close(); image?.close()
        filteredTransition = nextTransition
        filtered = nextShader; filteredEdge = nextEdge; image = owned
        source = pixels
    }

    private fun filter(image: Image, sample: WindowsDesktopBackdrop.Sample, surface: Surface?,
                       output: IRect?, sigma: Float): Shader = Paint().use { paint ->
        paint.imageFilter = blurFilters.getOrPut(sigma) { blurFilter(sigma, sample) }
        fun draw(canvas: Canvas) {
            canvas.drawImage(image, -(output?.left ?: 0).toFloat(), -(output?.top ?: 0).toFloat(), paint)
        }
        if (surface != null) {
            // A full clear lets Skia discard the previous backing store without copying it.
            // Each immutable snapshot is shared by line contrast and the visible lens.
            surface.canvas.clear(Color.TRANSPARENT)
            draw(surface.canvas)
            surface.makeImageSnapshot().use {
                it.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, sampling)
            }
        } else {
            PictureRecorder().use { recorder ->
                val width = output?.width ?: image.width
                val height = output?.height ?: image.height
                draw(recorder.beginRecording(Rect.makeWH(width.toFloat(), height.toFloat())))
                recorder.finishRecordingAsPicture().use {
                    it.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, FilterMode.LINEAR)
                }
            }
        }
    }

    // The filter graph depends on DPI, independently of the desktop frame.
    private fun blurFilter(sigma: Float, sample: WindowsDesktopBackdrop.Sample): ImageFilter =
        ColorFilter.makeMatrix(ColorMatrix(
            1.3935f, -.3575f, -.036f, 0f, 0f,
            -.1065f, 1.1425f, -.036f, 0f, 0f,
            -.1065f, -.3575f, 1.464f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )).use { color ->
            ImageFilter.makeColorFilter(color, null, null).use { vibrancy ->
                ImageFilter.makeBlur(sigma * sample.scaleX, sigma * sample.scaleY, FilterTileMode.CLAMP, vibrancy)
            }
        }

    private fun releaseFilters() {
        blurFilters.values.forEach(ImageFilter::close)
        blurFilters.clear()
    }

    override fun close() {
        filtered?.close(); filtered = null
        filteredTransition?.close(); filteredTransition = null
        filteredEdge?.close(); filteredEdge = null
        releaseFilters()
        image?.close(); image = null; source = null
        region = null
    }
}
