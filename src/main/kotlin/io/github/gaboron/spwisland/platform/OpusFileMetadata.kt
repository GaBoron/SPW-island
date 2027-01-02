// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import io.github.gaboron.spwisland.diagnostics.IslandLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.roundToLong

/** Reads the Opus identification and comment packets and the Ogg granule positions. */
internal object OpusFileMetadata {
    data class Result(val durationMs: Long, val artwork: ByteArray?)

    private const val MAX_TAG_PACKET = 24 * 1024 * 1024
    private const val MAX_ARTWORK = 16 * 1024 * 1024
    private val OGG_MAGIC = byteArrayOf('O'.code.toByte(), 'g'.code.toByte(), 'g'.code.toByte(), 'S'.code.toByte())
    private val OPUS_HEAD = byteArrayOf('O'.code.toByte(), 'p'.code.toByte(), 'u'.code.toByte(), 's'.code.toByte(),
        'H'.code.toByte(), 'e'.code.toByte(), 'a'.code.toByte(), 'd'.code.toByte())
    private val OPUS_TAGS = byteArrayOf('O'.code.toByte(), 'p'.code.toByte(), 'u'.code.toByte(), 's'.code.toByte(),
        'T'.code.toByte(), 'a'.code.toByte(), 'g'.code.toByte(), 's'.code.toByte())

    private fun hasPrefix(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) if (bytes[i] != prefix[i]) return false
        return true
    }

    fun read(file: File): Result? = RandomAccessFile(file, "r").use { input ->
        val fileLength = input.length()
        var serialSet = false
        var serial = 0
        var preSkip = 0
        var lastGranule = -1L
        var packetNumber = 0
        var artwork: ByteArray? = null
        val packet = ByteArrayOutputStream()
        val header = ByteArray(27)
        val lacing = ByteArray(255)
        val segmentBuffer = ByteArray(255)
        while (input.filePointer < fileLength) {
            if (fileLength - input.filePointer < 27) return null
            input.readFully(header)
            if (!hasPrefix(header, OGG_MAGIC) || header[4].toInt() != 0) return null
            val segments = header[26].toInt() and 0xff
            if (fileLength - input.filePointer < segments) return null
            input.readFully(lacing, 0, segments)
            var pageSize = 0
            for (i in 0 until segments) pageSize += lacing[i].toInt() and 0xff
            if (fileLength - input.filePointer < pageSize) return null
            val pageSerial = leInt(header, 14)
            if (!serialSet) { serial = pageSerial; serialSet = true }
            if (pageSerial != serial) {
                input.seek(input.filePointer + pageSize)
                continue
            }
            val granule = leLong(header, 6)
            if (granule >= 0) lastGranule = granule
            if (packetNumber >= 2) {
                input.seek(input.filePointer + pageSize)
                continue
            }
            for (i in 0 until segments) {
                val size = lacing[i].toInt() and 0xff
                if (packet.size() + size > MAX_TAG_PACKET) return null
                if (size > 0) {
                    input.readFully(segmentBuffer, 0, size)
                    packet.write(segmentBuffer, 0, size)
                }
                if (size == 255) continue
                val bytes = packet.toByteArray()
                packet.reset()
                when (packetNumber++) {
                    0 -> {
                        if (bytes.size < 19 || !hasPrefix(bytes, OPUS_HEAD)) return null
                        preSkip = (bytes[10].toInt() and 0xff) or ((bytes[11].toInt() and 0xff) shl 8)
                    }
                    1 -> artwork = readArtwork(bytes)
                }
            }
        }
        if (packetNumber == 0 || lastGranule < 0) return null
        Result(((lastGranule - preSkip).coerceAtLeast(0) / 48.0).roundToLong(), artwork)
    }

    private fun readArtwork(packet: ByteArray): ByteArray? {
        if (packet.size < 16 || !hasPrefix(packet, OPUS_TAGS)) return null
        val data = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN).apply { position(8) }
        val vendorLength = data.int
        if (vendorLength < 0 || vendorLength > data.remaining() - 4) return null
        data.position(data.position() + vendorLength)
        val count = data.int
        if (count < 0 || count > data.remaining() / 4) return null
        repeat(count) {
            if (data.remaining() < 4) return null
            val length = data.int
            if (length < 0 || length > data.remaining()) return null
            val start = data.position()
            var separator = -1
            for (pos in start until start + length) {
                if (packet[pos] == '='.code.toByte()) { separator = pos; break }
            }
            if (separator >= 0) {
                val key = String(packet, start, separator - start, Charsets.US_ASCII)
                if (key.equals("METADATA_BLOCK_PICTURE", ignoreCase = true)) {
                    val encodedLength = start + length - separator - 1
                    if (encodedLength <= ((MAX_ARTWORK + 1024) * 4L / 3 + 4)) {
                        val picture = IslandLog.attempt("metadata", "opus.artwork_decode_failed") {
                            val decoded = Base64.getDecoder().decode(ByteBuffer.wrap(packet, separator + 1, encodedLength))
                            ByteArray(decoded.remaining()).also(decoded::get)
                        }.getOrNull()
                        val image = picture?.let(::pictureData)
                        if (image != null) return image
                    }
                }
            }
            data.position(start + length)
        }
        return null
    }

    /** FLAC picture block fields use network byte order. */
    private fun pictureData(picture: ByteArray): ByteArray? {
        val data = ByteBuffer.wrap(picture).order(ByteOrder.BIG_ENDIAN)
        if (data.remaining() < 32) return null
        data.int // picture type
        repeat(2) { index ->
            val length = data.int
            val reserved = if (index == 0) 24 else 20
            if (length < 0 || length > data.remaining() - reserved) return null
            data.position(data.position() + length)
        }
        if (data.remaining() < 20) return null
        data.position(data.position() + 16) // width, height, depth, palette size
        val length = data.int
        if (length <= 0 || length > MAX_ARTWORK || length > data.remaining()) return null
        return ByteArray(length).also(data::get)
    }

    private fun leInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)

    private fun leLong(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xffL) or
            ((bytes[offset + 1].toLong() and 0xffL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xffL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xffL) shl 24) or
            ((bytes[offset + 4].toLong() and 0xffL) shl 32) or
            ((bytes[offset + 5].toLong() and 0xffL) shl 40) or
            ((bytes[offset + 6].toLong() and 0xffL) shl 48) or
            ((bytes[offset + 7].toLong() and 0xffL) shl 56)
}
