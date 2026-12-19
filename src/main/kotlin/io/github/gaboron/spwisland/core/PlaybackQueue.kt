// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

/** Actual playback order. An entry ID identifies an occurrence, even for repeated songs. */
data class PlaybackQueue(
    val entries: List<Entry> = emptyList(),
    val currentIndex: Int = -1,
    val message: String? = null
) {
    val current get() = entries.getOrNull(currentIndex)
    data class Entry(val id: String, val title: String, val artist: String)
}
