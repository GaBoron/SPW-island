// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.diagnostics.IslandLog
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.TagTextField
import org.jaudiotagger.tag.id3.AbstractID3v2Frame
import org.jaudiotagger.tag.id3.ID3v1Tag
import org.jaudiotagger.tag.id3.framebody.FrameBodyTXXX
import org.jaudiotagger.tag.id3.framebody.FrameBodyUSLT
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/** Reads bounded local sidecar or embedded TTML when the host delivers lyrics without background vocals. */
internal object LocalTtmlReader {
    private const val MAX_TTML_BYTES = 4_000_000L
    private val XML_DECLARATION = Regex("^<\\?xml\\b[^?]*\\?>", RegexOption.IGNORE_CASE)
    private val LEADING_COMMENTS = Regex("^(?:\\s*<!--[\\s\\S]*?-->)*")
    private val TT_ROOT = Regex("^<(?:[A-Za-z_][\\w.-]*:)?tt(?=[\\s>/])", RegexOption.IGNORE_CASE)
    private val TAG_ALIASES = setOf("LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS", "TTML", "TTMLLYRIC", "TTML_LYRICS")

    fun candidates(rawPath: String): List<String> {
        val local = localMediaPath(rawPath) ?: return emptyList()
        val audio = runCatching { Path.of(local) }.getOrNull()?.takeIf { Files.isRegularFile(it) } ?: return emptyList()
        val result = ArrayList<String>(2)
        readSidecar(audio)?.let { if (looksLikeTtml(it)) result += it }
        readEmbedded(audio)?.let { if (looksLikeTtml(it) && it !in result) result += it }
        return result
    }

    internal fun looksLikeTtml(raw: String): Boolean {
        if (raw.isBlank() || raw.length > MAX_TTML_BYTES) return false
        val opening = raw.take(4096).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            .replaceFirst(XML_DECLARATION, "")
            .replace(LEADING_COMMENTS, "")
            .trimStart()
        return TT_ROOT.containsMatchIn(opening)
    }

    private fun readSidecar(audio: Path): String? {
        val name = audio.fileName?.toString() ?: return null
        val stem = name.substringBeforeLast('.', name)
        val sidecar = audio.resolveSibling("$stem.ttml")
        if (!Files.isRegularFile(sidecar)) return null
        val size = runCatching { Files.size(sidecar) }.getOrNull() ?: return null
        if (size !in 1L..MAX_TTML_BYTES) return null
        return IslandLog.attempt("lyrics", "local_ttml.sidecar_read_failed") {
            Files.readString(sidecar)
        }.getOrNull()
    }

    private fun readEmbedded(audio: Path): String? = IslandLog.attempt("lyrics", "local_ttml.embedded_read_failed") {
        val tag = AudioFileIO.read(audio.toFile()).tag ?: return@attempt null
        readEmbeddedTag(tag).takeIf(String::isNotBlank)
    }.getOrNull()

    private fun readEmbeddedTag(tag: Tag): String {
        if (tag is ID3v1Tag) return ""
        runCatching {
            tag.getAll(FieldKey.LYRICS).map { it.trimEnd('\u0000') }.firstOrNull(String::isNotBlank)
        }.getOrNull()?.let { return it }
        val fields = tag.fields
        while (fields.hasNext()) {
            val field = fields.next()
            val body = (field as? AbstractID3v2Frame)?.body
            val value = when {
                body is FrameBodyTXXX && isAlias(body.description) -> body.textWithoutTrailingNulls
                body is FrameBodyUSLT -> body.lyric.trimEnd('\u0000')
                field is TagTextField && isAlias(field.id) -> field.content
                else -> null
            }
            if (!value.isNullOrBlank()) return value
        }
        return ""
    }

    private fun isAlias(id: String) = id.uppercase(Locale.ROOT) in TAG_ALIASES
}
