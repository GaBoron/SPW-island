// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import io.github.gaboron.spwisland.core.TrackMetadata
import io.github.gaboron.spwisland.core.CoverArtwork
import io.github.gaboron.spwisland.diagnostics.IslandLog
import org.jaudiotagger.audio.AudioFile
import org.jaudiotagger.audio.AudioFileIO
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import kotlin.math.ceil
import kotlin.math.roundToLong

/** Reads local tags and decodes caller-supplied artwork. */
object LocalTrackMetadata {
    private const val MAX_ARTWORK_BYTES = 16 * 1024 * 1024

    fun fromArtwork(durationMs: Long, bytes: ByteArray?): TrackMetadata =
        metadata(durationMs, decodeBytes(bytes, "external_artwork.decode_failed"))

    fun read(path: String, durationMs: Long = 0, artwork: ByteArray? = null): TrackMetadata {
        val hostCover = decodeBytes(artwork, "external_artwork.decode_failed")
        val file = File(path)
        val needsTags = file.isFile && (durationMs <= 0 || hostCover == null)
        val opus = if (needsTags && file.extension.equals("opus", ignoreCase = true))
            IslandLog.attempt("metadata", "opus.read_failed") { OpusFileMetadata.read(file) }.getOrNull() else null
        val audio = if (needsTags && opus == null)
            IslandLog.attempt("metadata", "tags.read_failed") { AudioFileIO.read(file) }.getOrNull() else null
        val duration = durationMs.takeIf { it > 0 } ?: opus?.durationMs ?: audio?.audioHeader?.preciseTrackLength
            ?.takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).roundToLong() } ?: 0
        val cover = hostCover ?: decodeEmbeddedCover(opus, audio) ?: readSidecarCover(file)
        return metadata(duration, cover)
    }

    private fun decodeBytes(bytes: ByteArray?, event: String): BufferedImage? =
        bytes?.takeIf { it.isNotEmpty() && it.size <= MAX_ARTWORK_BYTES }?.let {
            IslandLog.attempt("metadata", event) { ByteArrayInputStream(it).use(::decode) }.getOrNull()
        }

    private fun decodeEmbeddedCover(opus: OpusFileMetadata.Result?, audio: AudioFile?): BufferedImage? {
        decodeBytes(opus?.artwork, "artwork.decode_failed")?.let { return it }
        val artworks = IslandLog.attempt("metadata", "artwork.read_failed") { audio?.tag?.artworkList }.getOrNull()
            ?: return null
        return artworks.asSequence().mapNotNull { artwork ->
            val bytes = IslandLog.attempt("metadata", "artwork.read_failed") { artwork.binaryData }.getOrNull()
            decodeBytes(bytes, "artwork.decode_failed")
        }.firstOrNull()
    }

    private fun readSidecarCover(file: File): BufferedImage? {
        if (!file.isFile) return null
        return sequenceOf("cover.jpg", "cover.png", "folder.jpg", "folder.png").mapNotNull { name ->
            val image = File(file.parentFile, name)
            if (!image.isFile || image.length() !in 1L..MAX_ARTWORK_BYTES) null
            else IslandLog.attempt("metadata", "sidecar.decode_failed") { image.inputStream().use(::decode) }.getOrNull()
        }.firstOrNull()
    }

    private external fun dominant(pixels: IntArray): Int

    private fun metadata(duration: Long, image: BufferedImage?): TrackMetadata {
        if (image == null) return TrackMetadata(duration)
        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        WindowsEngine.ensureLoaded()
        val rgb = dominant(pixels).takeIf { it != 0 }
        return TrackMetadata(duration, rgb, CoverArtwork(image.width, image.height, pixels))
    }

    private fun decode(input: java.io.InputStream): BufferedImage? = MemoryCacheImageInputStream(input).use { stream ->
        val readers = ImageIO.getImageReaders(stream)
        if (!readers.hasNext()) return null
        val reader = readers.next()
        try {
            reader.input = stream
            val width = reader.getWidth(0); val height = reader.getHeight(0)
            if (width <= 0 || height <= 0 || width.toLong() * height > 100_000_000) return null
            val step = ceil(maxOf(width, height) / 64.0).toInt().coerceAtLeast(1)
            val params = reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) }
            reader.read(0, params)
        } finally { reader.dispose() }
    }
}
