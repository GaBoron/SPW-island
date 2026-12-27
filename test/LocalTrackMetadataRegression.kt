// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Base64
import javax.imageio.ImageIO

internal fun checkLocalTrackMetadata() {
    val hostColor = 0xffff0000.toInt()
    val embeddedColor = 0xff00ff00.toInt()
    val sidecarColor = 0xff0000ff.toInt()
    val hostPng = solidPng(hostColor)
    val embeddedPng = solidPng(embeddedColor)
    val sidecarPng = solidPng(sidecarColor)

    val tempDir = Files.createTempDirectory("spw-island-local-metadata")
    try {
        val trackWithEmbedded = tempDir.resolve("with-embedded.opus").toFile()
        trackWithEmbedded.writeBytes(opusWithArtwork(durationMs = 2000, artwork = embeddedPng))
        val trackWithoutEmbedded = tempDir.resolve("without-embedded.opus").toFile()
        trackWithoutEmbedded.writeBytes(opusWithArtwork(durationMs = 2000, artwork = null))
        tempDir.resolve("cover.png").toFile().writeBytes(sidecarPng)

        // Valid host artwork wins over embedded and sidecar, while still reading duration when missing.
        val validHost = LocalTrackMetadata.read(trackWithEmbedded.path, durationMs = 0, artwork = hostPng)
        check(validHost.durationMs == 2000L)
        check(validHost.coverRgb == hostColor)

        // Undecodable host artwork (empty, corrupt, byte-oversized, pixel-oversized) must fall back to embedded cover.
        val invalidInputs = listOf(
            ByteArray(0),
            byteArrayOf(0x01, 0x02, 0x03, 0x04),
            ByteArray(16 * 1024 * 1024 + 1),
            oversizedDimensionPng(10_001, 10_001),
        )
        for (invalid in invalidInputs) {
            for (duration in listOf(0L, 3500L)) {
                val result = LocalTrackMetadata.read(trackWithEmbedded.path, durationMs = duration, artwork = invalid)
                check(result.durationMs == if (duration > 0) duration else 2000L)
                check(result.coverRgb == embeddedColor) {
                    "Expected embedded cover fallback for invalid host artwork (${invalid.size} bytes, duration=$duration), got ${result.coverRgb}"
                }
            }
        }

        // Sidecar cover is used only when both host and embedded covers are unavailable or undecodable.
        val sidecarFallback = LocalTrackMetadata.read(trackWithoutEmbedded.path, durationMs = 3500L, artwork = byteArrayOf(1, 2, 3))
        check(sidecarFallback.durationMs == 3500L)
        check(sidecarFallback.coverRgb == sidecarColor)
    } finally {
        tempDir.toFile().deleteRecursively()
    }
    println("LocalTrackMetadata artwork fallback checks passed")
}

private fun solidPng(argb: Int): ByteArray {
    val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
    image.setRGB(0, 0, argb)
    return ByteArrayOutputStream().also { check(ImageIO.write(image, "png", it)) }.toByteArray()
}

private fun oversizedDimensionPng(width: Int, height: Int): ByteArray {
    val ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN)
        .putInt(width).putInt(height).put(8).put(6).put(0).put(0).put(0).array()
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(ihdr.size).array())
    out.write("IHDR".toByteArray(Charsets.US_ASCII))
    out.write(ihdr)
    out.write(ByteArray(4)) // CRC unused by header dimension read
    return out.toByteArray()
}

private fun opusWithArtwork(durationMs: Long, artwork: ByteArray?): ByteArray {
    val head = ByteArray(19).also { "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(it) }
    val tags = ByteArrayOutputStream().apply {
        write("OpusTags".toByteArray(Charsets.US_ASCII))
        write(leInt(0)) // vendor length
        if (artwork == null) {
            write(leInt(0))
        } else {
            val comment = ("METADATA_BLOCK_PICTURE=" + Base64.getEncoder().encodeToString(flacPicture(artwork)))
                .toByteArray(Charsets.US_ASCII)
            write(leInt(1))
            write(leInt(comment.size))
            write(comment)
        }
    }.toByteArray()
    return ByteArrayOutputStream().apply {
        write(oggPage(granule = 0L, sequence = 0, payload = head))
        write(oggPage(granule = durationMs * 48L, sequence = 1, payload = tags))
    }.toByteArray()
}

private fun flacPicture(png: ByteArray): ByteArray {
    val mime = "image/png".toByteArray(Charsets.US_ASCII)
    return ByteBuffer.allocate(32 + mime.size + png.size).order(ByteOrder.BIG_ENDIAN)
        .putInt(3)
        .putInt(mime.size).put(mime)
        .putInt(0)
        .putInt(0).putInt(0).putInt(0).putInt(0)
        .putInt(png.size).put(png)
        .array()
}

private fun oggPage(granule: Long, sequence: Int, payload: ByteArray): ByteArray {
    val lacing = ArrayList<Byte>()
    var remaining = payload.size
    while (remaining >= 255) {
        lacing.add(255.toByte())
        remaining -= 255
    }
    lacing.add(remaining.toByte())
    val header = ByteBuffer.allocate(27).order(ByteOrder.LITTLE_ENDIAN)
        .put("OggS".toByteArray(Charsets.US_ASCII))
        .put(0)
        .put(0)
        .putLong(granule)
        .putInt(1)
        .putInt(sequence)
        .putInt(0)
        .put(lacing.size.toByte())
        .array()
    return ByteArrayOutputStream().apply {
        write(header)
        write(lacing.toByteArray())
        write(payload)
    }.toByteArray()
}

private fun leInt(value: Int): ByteArray =
    ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
