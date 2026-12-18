// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import kotlin.math.ceil

/** Keeps the leading visual, lyrics and trailing status on one shared inset model. */
class IslandContentLayout private constructor(
    val leadingSize: Float,
    val leadingCenterX: Float,
    val textInset: Float,
    val minimumLyricHeight: Int
) {
    fun statusCenterX(width: Float): Float = width - leadingCenterX

    companion object {
        private const val LEADING_TEXT_GAP = 12f
        private const val VERTICAL_PADDING = 10f
        const val MINIMUM_WIDTH = 240

        fun from(mainLineHeight: Float, showSides: Boolean = true): IslandContentLayout {
            val leadingSize = mainLineHeight.coerceAtLeast(1f)
            val minimumHeight = leadingSize + VERTICAL_PADDING * 2
            val textInset = if (showSides) leadingSize + LEADING_TEXT_GAP else 0f
            return IslandContentLayout(
                leadingSize = leadingSize,
                leadingCenterX = leadingSize / 2f,
                textInset = textInset,
                minimumLyricHeight = ceil(minimumHeight).toInt()
            )
        }
    }
}
