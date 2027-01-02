// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

/** Numeric lyric weight; named values remain for bundled static font faces. */
data class LyricFontWeight(val value: Int) : java.io.Serializable {
    init { require(value in 100..900) }
    val storageName: String get() = value.toString()

    companion object {
        val REGULAR = LyricFontWeight(400)
        val BOLD = LyricFontWeight(700)

        fun fromStorage(value: String): LyricFontWeight =
            value.toIntOrNull()?.takeIf { it in 100..900 }?.let(::LyricFontWeight) ?: REGULAR
    }
}
