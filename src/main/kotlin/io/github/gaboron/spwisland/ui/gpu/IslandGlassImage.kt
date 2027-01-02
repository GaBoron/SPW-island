// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop
import org.jetbrains.skia.*
import kotlin.math.ceil
import kotlin.math.floor

/** Clear-rim, transition and soft-center filters of the same crop, cached per desktop frame and DPI. */
internal class IslandGlassImage : AutoCloseable {
    private var hasRegion = false
    private var regionLeft = 0
    private var regionTop = 0
    private var regionRight = 0
    private var regionBottom = 0
    private val sampling = FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)
    private val paint = Paint()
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

    private fun startTile(value: Float) = maxOf(0, floor(value / 32).toInt() * 32)
    private fun endTile(value: Float, limit: Int) = minOf(limit, ceil(value / 32).toInt() * 32)

    fun update(sample: WindowsDesktopBackdrop.Sample, bounds: Rect, context: DirectContext?) {
        if (context == null) {
            update(sample)
            return
        }
        updateRegion(sample, bounds) { w, h ->
            Surface.makeRenderTarget(context, true, ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL))
        }
    }

    fun update(sample: WindowsDesktopBackdrop.Sample, bounds: Rect? = null,
               target: ((Int, Int) -> Surface?)? = null) {
        if (bounds != null && target != null) {
            updateRegion(sample, bounds, target)
            return
        }
        val pixels = sample.pixels
        val nextX = sample.islandX - pixels.x
        val nextY = sample.islandY - pixels.y
        val dpiChanged = scaleX != sample.scaleX || scaleY != sample.scaleY
        if (source !== pixels || dpiChanged || hasRegion) {
            if (dpiChanged) releaseFilters()
            upload(sample, null, 0, 0, 0, 0, bounded = false)
            scaleX = sample.scaleX
            scaleY = sample.scaleY
            hasRegion = false
        } else if (offsetX == nextX && offsetY == nextY) return
        offsetX = nextX
        offsetY = nextY
        generation++
    }

    // The native crop includes spare tiles for window motion. Bound only the output:
    // Skia still reads the full desktop image for blur taps outside this rectangle.
    private inline fun updateRegion(sample: WindowsDesktopBackdrop.Sample, bounds: Rect,
                                    target: (Int, Int) -> Surface?) {
        val pixels = sample.pixels
        val x = sample.islandX - pixels.x
        val y = sample.islandY - pixels.y
        val pad = IslandGlassShaders.FILTER_OUTPUT_PADDING
        val left = startTile(x + (bounds.left - pad) * sample.scaleX)
        val top = startTile(y + (bounds.top - pad) * sample.scaleY)
        val right = endTile(x + (bounds.right + pad) * sample.scaleX, pixels.width)
        val bottom = endTile(y + (bounds.bottom + pad) * sample.scaleY, pixels.height)
        val nextX = x - left
        val nextY = y - top
        val dpiChanged = scaleX != sample.scaleX || scaleY != sample.scaleY
        val regionChanged = !hasRegion || regionLeft != left || regionTop != top ||
            regionRight != right || regionBottom != bottom
        if (source !== pixels || dpiChanged || regionChanged) {
            if (dpiChanged) releaseFilters()
            val surface = target(right - left, bottom - top)
            surface.use { upload(sample, it, left, top, right - left, bottom - top, bounded = true) }
            scaleX = sample.scaleX
            scaleY = sample.scaleY
            hasRegion = true
            regionLeft = left; regionTop = top; regionRight = right; regionBottom = bottom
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

    private fun upload(sample: WindowsDesktopBackdrop.Sample, surface: Surface?,
                       left: Int, top: Int, width: Int, height: Int, bounded: Boolean) {
        val pixels = sample.pixels
        val owned = if (pixels.texture == null) Image.makeRaster(ImageInfo(pixels.width, pixels.height,
            ColorType.BGRA_8888, ColorAlphaType.OPAQUE), checkNotNull(pixels.data), pixels.width * 4) else null
        val nextImage = pixels.texture ?: checkNotNull(owned)
        val nextShader = try {
            filter(nextImage, sample, surface, left, top, width, height, bounded, IslandGlassShaders.CENTER_BLUR_SIGMA)
        } catch (error: Throwable) { owned?.close(); throw error }
        val nextTransition = try {
            filter(nextImage, sample, surface, left, top, width, height, bounded, IslandGlassShaders.TRANSITION_BLUR_SIGMA)
        } catch (error: Throwable) { nextShader.close(); owned?.close(); throw error }
        val nextEdge = try {
            filter(nextImage, sample, surface, left, top, width, height, bounded, IslandGlassShaders.EDGE_BLUR_SIGMA)
        } catch (error: Throwable) { nextTransition.close(); nextShader.close(); owned?.close(); throw error }
        filtered?.close(); filteredTransition?.close(); filteredEdge?.close(); image?.close()
        filteredTransition = nextTransition
        filtered = nextShader; filteredEdge = nextEdge; image = owned
        source = pixels
    }

    private fun filter(image: Image, sample: WindowsDesktopBackdrop.Sample, surface: Surface?,
                       left: Int, top: Int, width: Int, height: Int, bounded: Boolean, sigma: Float): Shader {
        paint.imageFilter = blurFilters.getOrPut(sigma) { blurFilter(sigma, sample) }
        val drawX = if (bounded) -left.toFloat() else 0f
        val drawY = if (bounded) -top.toFloat() else 0f
        return try {
            if (surface != null) {
                // A full clear lets Skia discard the previous backing store without copying it.
                // Each immutable snapshot is shared by line contrast and the visible lens.
                surface.canvas.clear(Color.TRANSPARENT)
                surface.canvas.drawImage(image, drawX, drawY, paint)
                surface.makeImageSnapshot().use {
                    it.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, sampling)
                }
            } else {
                PictureRecorder().use { recorder ->
                    val w = if (bounded) width else image.width
                    val h = if (bounded) height else image.height
                    recorder.beginRecording(Rect.makeWH(w.toFloat(), h.toFloat()))
                        .drawImage(image, drawX, drawY, paint)
                    recorder.finishRecordingAsPicture().use {
                        it.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, FilterMode.LINEAR)
                    }
                }
            }
        } finally {
            paint.imageFilter = null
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
        paint.close()
        filtered?.close(); filtered = null
        filteredTransition?.close(); filteredTransition = null
        filteredEdge?.close(); filteredEdge = null
        releaseFilters()
        image?.close(); image = null; source = null
        hasRegion = false
    }
}
