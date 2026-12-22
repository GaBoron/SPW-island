// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.telemetry

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.UUID

internal data class TelemetryIdentity(val id: String, val firstDayUtc: String)

internal data class QueuedTelemetryReport(
    val dayUtc: String,
    val seq: Int,
    val payloadJson: String,
    val attempts: Int = 0,
    val nextRetryEpochMs: Long = 0L
)

/**
 * Isolated local storage under %LOCALAPPDATA%\spw-island\telemetry\.
 * Separate from island.json so plugin upgrades and settings resets keep the install ID stable.
 */
internal class TelemetryStore(val directory: Path = defaultDirectory()) {
    private val gson = Gson()
    private val queueDir: Path = directory.resolve("queue")
    private val identityFile: Path = directory.resolve("install.id")
    private val currentFile: Path = directory.resolve("current.json")
    private val faultFile: Path = directory.resolve("fault-sent.json")
    private val backoffFile: Path = directory.resolve("backoff.json")
    private val purgeMarker: Path = directory.resolve("opt-out.pending")

    fun loadOrCreateIdentity(todayUtc: String): TelemetryIdentity {
        readIdentity()?.let { return it }
        val bytes = ByteArray(16).also(random::nextBytes)
        // RFC 4122 version 4 UUID bits.
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x40).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
        var msb = 0L
        var lsb = 0L
        for (i in 0..7) msb = (msb shl 8) or (bytes[i].toLong() and 0xFF)
        for (i in 8..15) lsb = (lsb shl 8) or (bytes[i].toLong() and 0xFF)
        val created = TelemetryIdentity(UUID(msb, lsb).toString(), todayUtc)
        val obj = JsonObject().apply {
            addProperty("id", created.id)
            addProperty("firstDay", created.firstDayUtc)
        }
        atomicWrite(identityFile, gson.toJson(obj))
        return created
    }

    fun readIdentity(): TelemetryIdentity? = runCatching {
        if (!Files.isRegularFile(identityFile, NOFOLLOW_LINKS)) return null
        val obj = gson.fromJson(Files.readString(identityFile, StandardCharsets.UTF_8), JsonObject::class.java)
            ?: return null
        val id = obj.get("id")?.asString?.takeIf { UUID_REGEX.matches(it) } ?: return null
        val firstDay = obj.get("firstDay")?.asString?.takeIf { DAY_REGEX.matches(it) } ?: return null
        TelemetryIdentity(id, firstDay)
    }.getOrNull()

    fun saveCurrent(report: TelemetryDailyReport) {
        atomicWrite(currentFile, report.toCompactJson(gson))
    }

    fun loadCurrent(): TelemetryDailyReport? = runCatching {
        if (!Files.isRegularFile(currentFile, NOFOLLOW_LINKS)) return null
        val obj = gson.fromJson(Files.readString(currentFile, StandardCharsets.UTF_8), JsonObject::class.java)
            ?: return null
        val id = obj.get("id")?.asString?.takeIf { UUID_REGEX.matches(it) } ?: return null
        val day = obj.get("d")?.asString?.takeIf { DAY_REGEX.matches(it) } ?: return null
        val env = TelemetryEnvironment(
            pluginVersion = obj.get("pv")?.asString ?: "unknown",
            spwVersion = obj.get("sv")?.asString ?: "unknown",
            channel = obj.get("ch")?.asString ?: "other",
            os = obj.get("os")?.asString ?: "other",
            gpu = obj.get("gpu")?.asString ?: "unknown",
            refreshHz = obj.get("hz")?.asInt ?: 60,
            dpiPercent = obj.get("dpi")?.asInt ?: 100,
            hdr = (obj.get("hdr")?.asInt ?: 0) == 1,
            renderBackend = obj.get("ren")?.asString ?: "unknown",
            capturePath = obj.get("cap")?.asString ?: "none"
        )
        TelemetryDailyReport(
            schemaVersion = obj.get("v")?.asInt ?: TelemetryDailyReport.SCHEMA_VERSION,
            project = obj.get("p")?.asString ?: TelemetryDailyReport.PROJECT_ID,
            installId = id,
            dayUtc = day,
            seq = obj.get("seq")?.asInt ?: 1,
            isNew = (obj.get("new")?.asInt ?: 0) == 1,
            env = env,
            launches = obj.get("run")?.asInt ?: 0,
            uptimeSec = obj.get("up_s")?.asLong ?: 0L,
            visibleSec = obj.get("vis_s")?.asLong ?: 0L,
            featuresEnabled = obj.get("f_on")?.asInt ?: 0,
            featuresUsed = obj.get("f_use")?.asInt ?: 0,
            initMs = obj.get("init_ms")?.asLong ?: 0L,
            firstFrameMs = obj.get("f1_ms")?.asLong ?: 0L,
            normalPerf = readPerf(obj.getAsJsonObject("pn")),
            glassPerf = readPerf(obj.getAsJsonObject("pg")),
            errors = readIntMap(obj.getAsJsonObject("err")),
            fallbacks = readIntMap(obj.getAsJsonObject("fb"))
        )
    }.getOrNull()

    fun enqueue(dayUtc: String, seq: Int, payloadJson: String) {
        if (!DAY_REGEX.matches(dayUtc)) return
        val bytes = payloadJson.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > TelemetryDailyReport.MAX_PAYLOAD_BYTES * 2) return
        Files.createDirectories(queueDir)
        val entry = JsonObject().apply {
            addProperty("d", dayUtc)
            addProperty("seq", seq)
            addProperty("attempts", 0)
            addProperty("nextRetry", 0L)
            addProperty("payload", payloadJson)
        }
        atomicWrite(queueDir.resolve("$dayUtc.json"), gson.toJson(entry))
        trimQueue()
    }

    fun listQueue(): List<QueuedTelemetryReport> {
        if (!Files.isDirectory(queueDir, NOFOLLOW_LINKS)) return emptyList()
        return runCatching {
            Files.list(queueDir).use { stream ->
                stream.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".json") }
                    .toList()
                    .mapNotNull { readQueueEntry(it) }
                    .sortedBy { it.dayUtc }
            }
        }.getOrDefault(emptyList())
    }

    fun updateQueueRetry(dayUtc: String, attempts: Int, nextRetryEpochMs: Long) {
        val file = queueDir.resolve("$dayUtc.json")
        if (!DAY_REGEX.matches(dayUtc) || !Files.isRegularFile(file, NOFOLLOW_LINKS)) return
        if (attempts >= MAX_RETRY_ATTEMPTS) {
            removeQueued(dayUtc)
            return
        }
        val existing = readQueueEntry(file) ?: return
        val updated = JsonObject().apply {
            addProperty("d", existing.dayUtc)
            addProperty("seq", existing.seq)
            addProperty("attempts", attempts)
            addProperty("nextRetry", nextRetryEpochMs)
            addProperty("payload", existing.payloadJson)
        }
        atomicWrite(file, gson.toJson(updated))
    }

    fun removeQueued(dayUtc: String) {
        if (!DAY_REGEX.matches(dayUtc)) return
        runCatching { Files.deleteIfExists(queueDir.resolve("$dayUtc.json")) }
    }

    fun wasFaultSent(dayUtc: String): Boolean = runCatching {
        if (!Files.isRegularFile(faultFile, NOFOLLOW_LINKS)) return false
        val obj = gson.fromJson(Files.readString(faultFile, StandardCharsets.UTF_8), JsonObject::class.java)
            ?: return false
        obj.get("day")?.asString == dayUtc
    }.getOrDefault(false)

    fun markFaultSent(dayUtc: String) {
        if (!DAY_REGEX.matches(dayUtc)) return
        val obj = JsonObject().apply { addProperty("day", dayUtc) }
        atomicWrite(faultFile, gson.toJson(obj))
    }

    fun readBackoffUntilMs(): Long = runCatching {
        if (!Files.isRegularFile(backoffFile, NOFOLLOW_LINKS)) return 0L
        val obj = gson.fromJson(Files.readString(backoffFile, StandardCharsets.UTF_8), JsonObject::class.java)
            ?: return 0L
        obj.get("untilMs")?.asLong ?: 0L
    }.getOrDefault(0L)

    fun writeBackoffUntilMs(untilMs: Long) {
        val obj = JsonObject().apply { addProperty("untilMs", untilMs.coerceAtLeast(0L)) }
        atomicWrite(backoffFile, gson.toJson(obj))
    }

    /** Unknown file state is treated conservatively, not as successful deletion. */
    fun requiresPurge(): Boolean = !Files.notExists(purgeMarker, NOFOLLOW_LINKS)

    /** Keep a durable marker until every telemetry file has actually disappeared. */
    fun purgeAll(): Boolean {
        if (Files.notExists(directory, NOFOLLOW_LINKS)) return true
        runCatching { Files.writeString(purgeMarker, "pending", StandardCharsets.UTF_8) }
        val files = listOf(identityFile, currentFile, faultFile, backoffFile)
            .flatMap { listOf(it, it.resolveSibling("${it.fileName}.tmp")) }
        for (file in files) runCatching { Files.deleteIfExists(file) }
        val queueEmpty = runCatching {
            if (Files.isDirectory(queueDir, NOFOLLOW_LINKS)) {
                Files.list(queueDir).use { stream ->
                    stream.forEach { path -> runCatching { Files.deleteIfExists(path) } }
                }
                Files.list(queueDir).use { stream -> !stream.findAny().isPresent }
            } else Files.notExists(queueDir, NOFOLLOW_LINKS)
        }.getOrDefault(false)
        if (!queueEmpty || files.any { !Files.notExists(it, NOFOLLOW_LINKS) }) return false
        runCatching { Files.deleteIfExists(purgeMarker) }
        return Files.notExists(purgeMarker, NOFOLLOW_LINKS)
    }

    private fun trimQueue() {
        if (!Files.isDirectory(queueDir, NOFOLLOW_LINKS)) return
        val files = Files.list(queueDir).use { stream ->
            stream.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".json") }
                .toList()
                .sortedBy { it.fileName.toString() }
        }.toMutableList()
        var totalBytes = files.sumOf { runCatching { Files.size(it) }.getOrDefault(0L) }
        while (files.size > MAX_QUEUE_REPORTS || totalBytes > MAX_QUEUE_BYTES) {
            val oldest = files.removeFirst()
            val size = runCatching { Files.size(oldest) }.getOrDefault(0L)
            runCatching { Files.deleteIfExists(oldest) }
            totalBytes -= size
        }
    }

    private fun readQueueEntry(file: Path): QueuedTelemetryReport? = runCatching {
        val obj = gson.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject::class.java)
            ?: return null
        val day = obj.get("d")?.asString?.takeIf { DAY_REGEX.matches(it) } ?: return null
        val seq = obj.get("seq")?.asInt ?: 1
        val attempts = obj.get("attempts")?.asInt ?: 0
        val nextRetry = obj.get("nextRetry")?.asLong ?: 0L
        val payload = obj.get("payload")?.asString ?: return null
        QueuedTelemetryReport(day, seq, payload, attempts, nextRetry)
    }.getOrNull()

    private fun readPerf(obj: JsonObject?): TelemetryHistogram.Snapshot {
        if (obj == null) return TelemetryHistogram.Snapshot(0L, 0L, 0L, LongArray(TelemetryHistogram.BUCKET_COUNT))
        val buckets = LongArray(TelemetryHistogram.BUCKET_COUNT)
        val arr: JsonArray? = obj.getAsJsonArray("h")
        if (arr != null) {
            val n = minOf(arr.size(), buckets.size)
            for (i in 0 until n) buckets[i] = arr[i].asLong.coerceAtLeast(0L)
        }
        return TelemetryHistogram.Snapshot(
            frames = obj.get("n")?.asLong?.coerceAtLeast(0L) ?: 0L,
            droppedFrames = obj.get("drop")?.asLong?.coerceAtLeast(0L) ?: 0L,
            activeMs = obj.get("ms")?.asLong?.coerceAtLeast(0L) ?: 0L,
            buckets = buckets
        )
    }

    private fun readIntMap(obj: JsonObject?): Map<String, Int> {
        if (obj == null) return emptyMap()
        val out = linkedMapOf<String, Int>()
        for (entry in obj.entrySet()) {
            val value = runCatching { entry.value.asInt }.getOrNull() ?: continue
            if (value > 0) out[entry.key] = value
        }
        return out
    }

    private fun atomicWrite(target: Path, content: String) {
        Files.createDirectories(target.parent)
        val temp = target.resolveSibling("${target.fileName}.tmp")
        Files.writeString(temp, content, StandardCharsets.UTF_8)
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val MAX_QUEUE_REPORTS = 14
        const val MAX_QUEUE_BYTES = 64L * 1024L
        const val MAX_RETRY_ATTEMPTS = 5
        private val random = SecureRandom()
        private val UUID_REGEX = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
        private val DAY_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}$")

        fun defaultDirectory(): Path {
            val root = System.getenv("LOCALAPPDATA")?.let(Path::of)
                ?: Path.of(System.getProperty("user.home"), "AppData", "Local")
            return root.resolve("spw-island").resolve("telemetry").toAbsolutePath().normalize()
        }
    }
}
