// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.spwhooks.SpwHooks
import io.github.gaboron.spwisland.core.PlaybackQueue

/** Resolve SPW's renamed queue and media getters once, without loading a Compose player page. */
internal class HostQueueEntries(hooks: SpwHooks) {
    private val layout = hooks.resolve(SpwHooks.QUEUE)
    private val original = layout.original()
    private val index = layout.index()
    private val shuffled = layout.shuffled()
    private val media = layout.media()
    private val key = hooks.resolve(SpwHooks.ENTRY_KEY)
    private val title = hooks.resolve(SpwHooks.TITLE)
    private val artist = hooks.resolve(SpwHooks.ARTIST)

    fun read(state: Any, shuffle: Boolean): PlaybackQueue {
        val ordered = original.invoke(state) as List<*>
        val current = ordered.getOrNull(index.invoke(state) as Int)?.let(::id)
        val actual = if (shuffle) shuffled.invoke(state) as List<*> else ordered
        val entries = actual.map { item ->
            val track = media.invoke(item)
            PlaybackQueue.Entry(id(item), (title.invoke(track) as? String).orEmpty(),
                (artist.invoke(track) as? String).orEmpty())
        }
        return PlaybackQueue(entries, entries.indexOfFirst { it.id == current })
    }

    private fun id(item: Any?) = key.invoke(null, item) as String
}
