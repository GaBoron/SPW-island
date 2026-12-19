// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Shape

/** Separates glyphs from desktop content showing through a translucent island. */
internal object LyricContrastOutline {
    fun draw(g: Graphics2D, text: ShapedText, fontSize: Float, color: Color?, x: Float, y: Float) {
        if (color == null) return
        draw(g, text.outline, fontSize, color, x.toDouble(), y.toDouble())
    }

    fun draw(g: Graphics2D, shape: Shape, fontSize: Float, color: Color, x: Double = 0.0, y: Double = 0.0) {
        val copy = g.create() as Graphics2D
        try {
            copy.translate(x, y)
            copy.color = color
            copy.stroke = BasicStroke((fontSize * .09f).coerceAtLeast(1.5f),
                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            copy.draw(shape)
        } finally { copy.dispose() }
    }
}
