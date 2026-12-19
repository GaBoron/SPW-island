// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.IslandSettings

internal fun checkFontPreview() {
    val settings = IslandSettings()
    fun FontPreview.frame(weight: Int = 400, translation: String = "一闪一闪亮晶晶", dpi: Int = 96): ByteArray {
        val w = 560 * dpi / 96
        val h = 160 * dpi / 96
        val pixels = render("", weight, "Twinkle, twinkle, little star", translation, w, h, dpi)
        check(pixels.size == w * h * 4)
        check((3 until pixels.size step 4).any { pixels[it].toInt() != 0 })
        return pixels
    }
    val initial = FontPreview(settings).use { preview ->
        val frame = preview.frame()
        check(!frame.contentEquals(preview.frame(translation = "")))
        check(!frame.contentEquals(preview.frame(weight = 700)))
        preview.frame(dpi = 144)
        frame
    }
    FontPreview(settings).use { check(initial.contentEquals(it.frame())) }
}
