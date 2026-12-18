// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.AlphaComposite
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import kotlin.math.ceil

/** Fade the controls as one layer while the secondary island spreads. */
internal class IslandExpandedContentTransition {
    private var pixels: BufferedImage? = null

    fun release() { pixels?.flush(); pixels = null }

    fun prepare(scale: AffineTransform) = reserve(
        ceil(ControlIsland.WIDTH * scale.scaleX).toInt(), ceil(ControlIsland.HEIGHT * scale.scaleY).toInt())

    fun paint(target: Graphics2D, controls: ControlIsland, draw: (Graphics2D) -> Unit) {
        if (controls.opacity == 0f) return
        if (controls.opacity == 1f && controls.centerY == controls.bounds.centerY) return draw(target)
        val sx = target.transform.scaleX
        val sy = target.transform.scaleY
        val bounds = controls.bounds
        reserve(ceil(bounds.width * sx).toInt(), ceil(bounds.height * sy).toInt())
        val buffer = pixels!!
        val layer = buffer.createGraphics()
        try {
            layer.composite = AlphaComposite.Clear; layer.fillRect(0, 0, buffer.width, buffer.height)
            layer.composite = AlphaComposite.SrcOver
            layer.scale(sx, sy)
            layer.translate(-bounds.x, -bounds.y)
            layer.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            layer.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            layer.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
            draw(layer)
        } finally { layer.dispose() }
        val presentation = target.create() as Graphics2D
        try {
            val composite = presentation.composite as? AlphaComposite ?: AlphaComposite.SrcOver
            presentation.composite = composite.derive(composite.alpha * controls.opacity)
            presentation.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            presentation.drawImage(buffer, AffineTransform().apply {
                translate(controls.centerX, controls.centerY)
                scale(controls.contentScale, controls.contentScale)
                translate(-bounds.width / 2.0, -bounds.height / 2.0)
                scale(1 / sx, 1 / sy)
            }, null)
        } finally { presentation.dispose() }
    }

    private fun reserve(width: Int, height: Int) {
        val w = ((maxOf(width, pixels?.width ?: 0, 1) + 63) / 64) * 64
        val h = ((maxOf(height, pixels?.height ?: 0, 1) + 63) / 64) * 64
        if (pixels == null || pixels!!.width < w || pixels!!.height < h)
            pixels = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE)
    }
}
