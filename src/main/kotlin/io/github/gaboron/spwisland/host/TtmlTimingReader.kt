// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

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
    fun read(xml: String): List<LyricLine> {
        if (xml.isBlank() || xml.length > 4_000_000) return emptyList()
        return try {
            val builder = DocumentBuilderFactory.newDefaultInstance().apply {
                isNamespaceAware = true
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
                setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
                setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", "64")
            }.newDocumentBuilder()
            builder.setErrorHandler(DefaultHandler())
            val body = builder.parse(InputSource(StringReader(xml))).getElementsByTagNameNS("*", "body")
                .item(0) as? Element ?: return emptyList()
            val paragraphs = body.getElementsByTagNameNS("*", "p")
            buildList {
                for (i in 0 until minOf(paragraphs.length, 20_000)) {
                    collect(paragraphs.item(i) as Element, this)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun collect(row: Element, output: MutableList<LyricLine>) {
        val text = StringBuilder()
        val words = mutableListOf<Word>()
        var translation: String? = null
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
                val role = span.getAttributeNS("http://www.w3.org/ns/ttml#metadata", "role")
                    .ifBlank { span.getAttribute("role") }
                when (role) {
                    "x-translation" -> translation = span.textContent.trim()
                    "x-roman", "x-romanization", "x-transliteration" -> continue
                    "x-bg" -> collect(span, output)
                    else -> {
                        val start = time(span.getAttribute("begin"))
                        val end = time(span.getAttribute("end"))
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
        val start = time(row.getAttribute("begin")) ?: words.firstOrNull()?.startMs ?: return
        val end = time(row.getAttribute("end")) ?: words.lastOrNull()?.endMs ?: return
        if (end < start || text.isBlank()) return
        output += LyricLine(start, end, text.toString().trim(), translation, words)
    }

    private fun time(value: String): Long? {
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
