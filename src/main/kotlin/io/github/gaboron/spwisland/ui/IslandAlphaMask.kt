// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.*
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import kotlin.math.ceil

/** Reuses pixel buffers and an antialiased mask instead of clipping the window to a binary region. */
internal class IslandAlphaMask {
    private var pixels: BufferedImage? = null
    private var mask: BufferedImage? = null
    private var foreground: BufferedImage? = null
    private var key: List<Any>? = null
    private var contentWidth = 0
    private var contentHeight = 0
    private var trimSince = 0L
    private var recentWidth = 0
    private var recentHeight = 0
    val capacityPixels: Long get() = pixels?.let { it.width.toLong() * it.height } ?: 0L

    fun release() {
        recentWidth = 0
        pixels?.flush(); mask?.flush(); foreground?.flush()
        pixels = null; mask = null; foreground = null; key = null
        contentWidth = 0; contentHeight = 0
    }

    fun prepare(panel: IslandPanel, scale: AffineTransform, now: Long = System.nanoTime()) =
        reserveFor(panel, scale.scaleX, scale.scaleY, 1, 1, now)

    fun paint(target: Graphics2D, panel: IslandPanel, frame: IslandHoverGeometry.Frame,
              drawBackground: (Graphics2D) -> Unit, drawContent: (Graphics2D) -> Unit) {
        if (panel.width <= 0 || panel.height <= 0 || frame.opacity <= 0.0 && !frame.maskKey.prewarm) return
        // Only device scaling reaches the rasterizer; hover motion changes the mask, never text density.
        val sx = target.transform.scaleX
        val sy = target.transform.scaleY
        val bounds = frame.shape.bounds.apply { grow(1, 1) }
        val w = ceil(bounds.width * sx).toInt().coerceAtLeast(1)
        val h = ceil(bounds.height * sy).toInt().coerceAtLeast(1)
        reserveFor(panel, sx, sy, w, h)
        val nextContentWidth = ceil(panel.width * sx).toInt()
        val nextContentHeight = ceil(panel.height * sy).toInt()
        // The first transparent reveal frame warms the resident foreground before it fades in.
        foreground!!.createGraphics().let { layer ->
            try {
                layer.composite = AlphaComposite.Clear
                layer.fillRect(0, 0, maxOf(contentWidth, nextContentWidth), maxOf(contentHeight, nextContentHeight))
                layer.composite = AlphaComposite.SrcOver
                layer.clipRect(0, 0, ceil(panel.width * sx).toInt(), ceil(panel.height * sy).toInt())
                layer.scale(sx, sy)
                renderingHints(layer)
                drawContent(layer)
            } finally { layer.dispose() }
        }
        contentWidth = nextContentWidth; contentHeight = nextContentHeight
        if (frame.opacity <= 0.0) return
        val next = listOf(bounds, frame.maskKey, sx, sy)
        if (key != next) {
            mask!!.createGraphics().let { g ->
                g.clipRect(0, 0, w, h)
                g.composite = AlphaComposite.Clear; g.fillRect(0, 0, w, h)
                g.composite = AlphaComposite.Src; g.color = Color.WHITE
                g.scale(sx, sy)
                g.translate(-bounds.x.toDouble(), -bounds.y.toDouble())
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.fill(frame.shape)
                g.dispose()
            }
            key = next
        }
        pixels!!.createGraphics().let { g ->
            g.clipRect(0, 0, w, h)
            g.composite = AlphaComposite.Clear; g.fillRect(0, 0, w, h)
            g.composite = AlphaComposite.SrcOver
            val content = g.create() as Graphics2D
            content.scale(sx, sy)
            content.translate(-bounds.x.toDouble(), -bounds.y.toDouble())
            renderingHints(content)
            try { drawBackground(content) } finally { content.dispose() }
            // All hover phases use the same content path; only this final composite changes.
            g.composite = AlphaComposite.SrcOver.derive(frame.contentOpacity.toFloat())
            g.drawImage(foreground, AffineTransform.getTranslateInstance(
                -bounds.x * sx, (-bounds.y + frame.contentOffsetY) * sy), null)
            g.composite = AlphaComposite.DstIn; g.drawImage(mask, 0, 0, null)
            g.dispose()
        }
        val presentation = target.create() as Graphics2D
        try {
            val composite = presentation.composite as? AlphaComposite ?: AlphaComposite.SrcOver
            presentation.composite = composite.derive(composite.alpha * frame.opacity.toFloat())
            presentation.drawImage(pixels, bounds.x, bounds.y, bounds.x + bounds.width, bounds.y + bounds.height,
                0, 0, w, h, null)
        } finally { presentation.dispose() }
    }

    private fun reserveFor(panel: IslandPanel, sx: Double, sy: Double, minimumWidth: Int, minimumHeight: Int,
                           now: Long = Long.MIN_VALUE) {
        // The native canvas can be clipped by a screen edge; reserve the full morph in the raster buffers.
        val reserved = (panel.parent as? IslandSurface)?.renderCapacity ?: panel.size
        val width = ceil(maxOf(panel.width, reserved.width) * sx).toInt().coerceAtLeast(minimumWidth)
        val height = ceil(maxOf(panel.height, reserved.height) * sy).toInt().coerceAtLeast(minimumHeight)
        val current = pixels
        if (current == null || width > current.width || height > current.height) {
            resize(maxOf(width, current?.width ?: 0), maxOf(height, current?.height ?: 0))
            return
        }
        if (recentWidth == 0) {
            if (now == Long.MIN_VALUE) return
            trimSince = now
            recentHeight = 0
        }
        recentWidth = maxOf(recentWidth, aligned(width))
        recentHeight = maxOf(recentHeight, aligned(height))
        // Keep a full minute of peak demand, including paint-only hover bounds.
        // Reallocate three ARGB layers only if it saves both half the pixels and 4 MiB.
        val needed = recentWidth.toLong() * recentHeight
        val saved = capacityPixels - needed
        if (saved < needed || saved * 12 < 4 * 1024 * 1024) {
            recentWidth = 0
        } else if (now != Long.MIN_VALUE && now - trimSince >= 60_000_000_000L) {
            resize(recentWidth, recentHeight)
        }
    }

    private fun aligned(size: Int) = (size + 63) / 64 * 64

    private fun resize(width: Int, height: Int) {
        release()
        fun layer() = BufferedImage(aligned(width), aligned(height), BufferedImage.TYPE_INT_ARGB_PRE)
        pixels = layer()
        mask = layer()
        foreground = layer()
    }

    private fun renderingHints(g: Graphics2D) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    }
}
