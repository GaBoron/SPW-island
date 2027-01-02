// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*

/** Text selection, shaping and timing for one lyric and its translation. */
class IslandTextBlock(snapshot: PlaybackSnapshot, settings: IslandSettings,
                      selectedLine: LyricLine? = snapshot.line) {
    val line = selectedLine
    val main = line?.text?.takeIf { it.isNotBlank() } ?: snapshot.track?.title?.takeIf { it.isNotBlank() } ?: "SPW"
    val mainFont = SystemUiFont.lyric(settings.fontFamily, settings.fontWeight, settings.fontSize.toFloat())
    private val mainFallbackFont = SystemUiFont.lyricFallback(settings.fontWeight, settings.fontSize.toFloat())
    val sub = if (settings.translation) {
        if (snapshot.translationsResolved) line?.translation else ChineseTranslation.select(line?.translation)
    } else null
    val subFontSize = settings.fontSize * .7f
    val mainLineHeight = mainFont.getLineMetrics("Ag", LyricTypography.context).height
    val shapedMain = LyricTypography.shape(main, mainFont, mainFallbackFont)
    val shapedSub = sub?.let {
        LyricTypography.shape(it,
            SystemUiFont.lyric(settings.fontFamily, settings.fontWeight, subFontSize),
            SystemUiFont.lyricFallback(settings.fontWeight, subFontSize))
    }
    private val wordTiming = LyricWordTiming.resolve(line, snapshot.usesWordTiming, settings.forceKaraoke)
    val timedWords = wordTiming.words
    val longTones = if (settings.karaoke && settings.performance.detailedKaraoke) wordTiming.longTones() else null
    val gap = if (sub == null) 0f else 8f
    val height = shapedMain.height + gap + (shapedSub?.height ?: 0f)
}
