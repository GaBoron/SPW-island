// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.core.AuthoritativeLyricLine
import io.github.gaboron.spwisland.core.AuthoritativeLyricsSnapshot
import io.github.gaboron.spwisland.core.AuthoritativeTrackIdentity
import java.lang.management.ManagementFactory
import javax.management.MBeanServer
import javax.management.ObjectName
import javax.management.openmbean.CompositeData

/** Read-only JDK client for SPW Lyrics' in-process JMX v1 endpoint. */
internal class CurrentLyricsClient(
    private val server: MBeanServer = ManagementFactory.getPlatformMBeanServer(),
    private val name: ObjectName = NAME,
) {
    private var cached: AuthoritativeLyricsSnapshot? = null

    fun read(): AuthoritativeLyricsSnapshot? {
        val result = readSnapshot()
        cached = result
        return result
    }

    private fun readSnapshot(): AuthoritativeLyricsSnapshot? = try {
        if (!server.isRegistered(name)) return null
        if (server.getAttribute(name, "ProtocolVersion") != 1) return null
        if (server.getAttribute(name, "Active") != true) return null
        val data = server.getAttribute(name, "Snapshot") as? CompositeData ?: return null
        val sessionId = data.text("sessionId")
        val trackRevision = data.number("trackRevision")
        val trackKey = data.text("trackKey")
        if (sessionId.isEmpty() || trackRevision <= 0L || trackKey.isEmpty()) return null
        // Recheck session ownership after reading to avoid mixing snapshots across plugin restarts.
        if (server.getAttribute(name, "SessionId") != sessionId ||
            server.getAttribute(name, "Active") != true
        ) return null

        val revision = data.number("revision")
        cached?.let {
            if (it.sessionId == sessionId && it.trackRevision == trackRevision &&
                it.trackKey == trackKey && it.revision == revision) return it
        }
        val track = AuthoritativeTrackIdentity(
            trackId = data.text("trackId"),
            path = data.text("path"),
            title = data.text("title"),
            artist = data.text("artist"),
            durationMs = data.number("durationMs").coerceAtLeast(0L),
            playbackProvider = data.text("playbackProvider"),
            playbackUri = data.text("playbackUri"),
            playbackSessionId = data.text("playbackSessionId"),
            playbackTrackRevision = data.number("playbackTrackRevision"),
            playbackObjectName = data.text("playbackObjectName"),
        )
        AuthoritativeLyricsSnapshot(
            sessionId = sessionId,
            revision = revision,
            trackRevision = trackRevision,
            trackKey = trackKey,
            track = track,
            status = data.text("status"),
            updating = data.flag("updating"),
            offsetMs = data.number("offsetMs").coerceIn(-600_000L, 600_000L),
            lines = data.lines(),
            ttml = data.text("ttml"),
            spl = data.text("spl"),
            format = data.text("format"),
        )
    } catch (_: Exception) {
        null
    } catch (_: LinkageError) {
        null
    }

    private fun CompositeData.lines(): List<AuthoritativeLyricLine> {
        if (!containsKey("lines")) return emptyList()
        val raw = get("lines") as? Array<*> ?: return emptyList()
        val result = ArrayList<AuthoritativeLyricLine>(raw.size)
        for (item in raw) {
            val row = item as? CompositeData ?: continue
            result.add(
                AuthoritativeLyricLine(
                    startMs = row.number("startMs", defaultValue = -1L),
                    endMs = row.number("endMs", defaultValue = -1L),
                    text = row.text("text"),
                    translation = row.text("translation"),
                    romanization = row.text("romanization"),
                    background = row.flag("background"),
                    agent = row.text("agent"),
                )
            )
        }
        return result
    }

    private fun CompositeData.text(key: String): String =
        if (containsKey(key)) get(key) as? String ?: "" else ""

    private fun CompositeData.number(key: String, defaultValue: Long = 0L): Long =
        if (containsKey(key)) (get(key) as? Number)?.toLong() ?: defaultValue else defaultValue

    private fun CompositeData.flag(key: String): Boolean =
        containsKey(key) && get(key) == true

    companion object {
        val NAME = ObjectName("dev.gaboron.spw:type=Lyrics,version=1")
    }
}
