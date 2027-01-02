// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.core.ChineseTranslation
import io.github.gaboron.spwisland.core.LyricLine
import io.github.gaboron.spwisland.core.Word
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** Read absolute vocal spans only. Published SPL covers unsupported TTML timing modes. */
internal object TtmlTimingReader {
    data class Row(val line: LyricLine, val hasTranslations: Boolean, val background: Boolean = false)

    private val documentFactory: DocumentBuilderFactory by lazy {
        DocumentBuilderFactory.newDefaultInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", "64")
        }
    }

    fun read(xml: String): List<Row> {
        if (xml.isBlank() || xml.length > 4_000_000) return emptyList()
        return try {
            val builder = documentFactory.newDocumentBuilder()
            builder.setErrorHandler(DefaultHandler())
            val body = builder.parse(InputSource(StringReader(xml))).getElementsByTagNameNS("*", "body")
                .item(0) as? Element ?: return emptyList()
            val paragraphs = body.getElementsByTagNameNS("*", "p")
            val linked = mutableMapOf<String, Translation>()
            val texts = body.ownerDocument.getElementsByTagNameNS("*", "text")
            for (i in 0 until texts.length) {
                val text = texts.item(i) as Element
                val track = text.parentNode as? Element ?: continue
                val key = text.getAttribute("for")
                if (track.localName == "translation" && key.isNotBlank()) {
                    linked.getOrPut(key) { Translation() }.add(text, track.language())
                }
            }
            val paragraphCount = minOf(paragraphs.length, 20_000)
            val roles = arrayOfNulls<String>(paragraphCount)
            val byTime = mutableMapOf<Long, Translation>()
            for (i in 0 until paragraphCount) {
                val p = paragraphs.item(i) as Element
                val role = p.role()
                roles[i] = role
                if (role in translationRoles) {
                    val start = time(p.getAttribute("begin")) ?: continue
                    byTime.getOrPut(start) { Translation() }.add(p)
                }
            }
            buildList {
                for (i in 0 until paragraphCount) {
                    val role = roles[i]
                    if (role !in translationRoles && role !in romanRoles)
                        collect(paragraphs.item(i) as Element, this, linked, byTime, background = role in backgroundRoles)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private val translationRoles = setOf("x-translation", "translation")
    private val romanRoles = setOf("x-roman", "x-romanization", "x-transliteration", "romanization", "transliteration")
    private val backgroundRoles = setOf("x-bg", "background")

    private fun Element.role() = getAttributeNS("http://www.w3.org/ns/ttml#metadata", "role")
        .ifBlank { getAttribute("role") }.lowercase()

    private fun Element.language() = getAttributeNS(XMLConstants.XML_NS_URI, "lang").ifBlank { getAttribute("lang") }

    // A rejected track must still override the snapshot's concatenated translations.
    private class Translation {
        var text: String? = null
        var priority = 0

        fun add(element: Element, trackLanguage: String = "") {
            val lang = element.language().ifBlank { trackLanguage }.trim().lowercase().replace('_', '-')
            val value = element.textContent.trim()
            if (value.isEmpty()) return
            val rank = when {
                lang.startsWith("zh-hans-") || lang == "zh-hans" -> 3
                lang == "zh-cn" || lang == "zh-sg" || lang == "zh-chs" -> 2
                lang == "zh" || lang.isEmpty() -> 1
                else -> 0
            }
            val candidate = if (rank == 1) ChineseTranslation.select(value) else value
            if (candidate != null && rank > priority) {
                priority = rank
                text = candidate
            }
        }
    }

    private fun collect(
        row: Element,
        output: MutableList<Row>,
        linked: Map<String, Translation>,
        byTime: Map<Long, Translation>,
        background: Boolean = false,
        inheritedStart: Long? = null,
        inheritedEnd: Long? = null,
    ) {
        val text = StringBuilder()
        val words = mutableListOf<Word>()
        var inline: Translation? = null
        val rowStart = time(row.getAttribute("begin"))
        val rowEnd = endTime(row, rowStart)
        val pendingBackgrounds = mutableListOf<Element>()
        fun visit(node: Node) {
            var child = node.firstChild
            while (child != null) {
                val span = child
                child = span.nextSibling
                if (span !is Element) {
                    if (span.nodeType == Node.TEXT_NODE || span.nodeType == Node.CDATA_SECTION_NODE)
                        text.append(span.nodeValue)
                    continue
                }
                when (span.role()) {
                    in translationRoles -> (inline ?: Translation().also { inline = it }).add(span)
                    in romanRoles -> continue
                    in backgroundRoles -> pendingBackgrounds += span
                    else -> {
                        val start = time(span.getAttribute("begin"))
                        val end = endTime(span, start)
                        val before = text.length
                        val count = words.size
                        visit(span)
                        if (start != null && end != null && end >= start && count == words.size &&
                            text.length > before) words += Word(start, end, text.substring(before))
                    }
                }
            }
        }
        visit(row)
        val start = rowStart ?: words.firstOrNull()?.startMs ?: inheritedStart
        val end = rowEnd ?: words.lastOrNull()?.endMs ?: inheritedEnd
        if (start != null && end != null && end >= start && text.isNotBlank()) {
            val key = row.getAttributeNS("http://music.apple.com/lyric-ttml-internal", "key")
                .ifBlank { row.getAttributeNS("http://lrc.red/lyric-ttml-internal", "key") }
            var translation = inline
            linked[key]?.let { if (translation == null || it.priority > translation.priority) translation = it }
            byTime[start]?.let { if (translation == null || it.priority > translation.priority) translation = it }
            output += Row(
                LyricLine(start, end, text.toString().trim(), translation?.text, words),
                translation != null,
                background = background,
            )
        }
        for (bg in pendingBackgrounds) {
            collect(bg, output, linked, emptyMap(), background = true, inheritedStart = start, inheritedEnd = end)
        }
    }

    private fun endTime(element: Element, start: Long?): Long? =
        time(element.getAttribute("end"))
            ?: time(element.getAttribute("dur"))?.let { duration -> start?.plus(duration) }

    private fun time(value: String): Long? {
        if (value.isEmpty()) return null
        val ms = when {
            value.endsWith("ms") -> value.dropLast(2).toDoubleOrNull()
            value.endsWith("s") -> value.dropLast(1).toDoubleOrNull()?.times(1000)
            else -> {
                val parts = value.split(':')
                if (parts.size !in 1..3) return null
                parts.fold(0.0) { total, part -> total * 60 + (part.toDoubleOrNull() ?: return null) } * 1000
            }
        }
        return ms?.takeIf { it in 0.0..60_000_000_000.0 }?.roundToLong()
    }
}
