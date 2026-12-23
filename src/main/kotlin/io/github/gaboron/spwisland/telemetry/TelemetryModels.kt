// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.telemetry

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject

internal object TelemetryFeatures {
    const val LIQUID_GLASS = 1 shl 0
    const val GAUSSIAN_BLUR = 1 shl 1
    const val ARTWORK_FLOW = 1 shl 2
    const val SPECTRUM = 1 shl 3
    const val KARAOKE = 1 shl 4
    const val FORCE_KARAOKE = 1 shl 5
    const val MULTI_LINE = 1 shl 6
    const val AUTO_HIDE_HOVER = 1 shl 7
    const val PLAYBACK_QUEUE = 1 shl 8
    const val LOW_PERFORMANCE = 1 shl 9
}

internal enum class TelemetryError(val key: String, val severe: Boolean) {
    RENDER_INIT_FAILED("render_init_fail", severe = true),
    RENDER_STOPPED("render_stopped", severe = true),
    DEVICE_LOST("device_lost", severe = true),
    CAPTURE_FAILED("cap_fail", severe = false),
    FRAME_TICK_FAILED("tick_fail", severe = false),
    SPECTRUM_FAILED("spec_fail", severe = false),
    THREAD_UNCAUGHT("thread_uncaught", severe = false)
}

internal enum class TelemetryFallback(val key: String) {
    GLASS_CPU("glass_cpu"),
    GLASS_CLASSIC("glass_classic"),
    GAUSSIAN_CLASSIC("gaussian_classic"),
    FLOW_STATIC("flow_static"),
    SPECTRUM_SYNTHETIC("spec_synth"),
    CONTRAST_OUTLINE("contrast_outline")
}

/** Source priority for `TelemetryEnvironment.gpu`: active rendering adapter wins over display probe. */
internal enum class TelemetryGpuSource {
    UNKNOWN,
    DISPLAY_PROBE,
    RENDERER
}

internal data class TelemetryEnvironment(
    val pluginVersion: String = "unknown",
    val spwVersion: String = "unknown",
    val channel: String = "other",
    val os: String = "other",
    /** Normalized adapter used for rendering; display-output probe is used only as a fallback. */
    val gpu: String = "unknown",
    val refreshHz: Int = 60,
    val dpiPercent: Int = 100,
    val hdr: Boolean = false,
    val renderBackend: String = "unknown",
    val capturePath: String = "none"
)

internal data class TelemetryDailyReport(
    val schemaVersion: Int = SCHEMA_VERSION,
    val project: String = PROJECT_ID,
    val installId: String,
    val dayUtc: String,
    val seq: Int,
    val isNew: Boolean,
    val env: TelemetryEnvironment,
    val launches: Int,
    val uptimeSec: Long,
    val visibleSec: Long,
    val featuresEnabled: Int,
    val featuresUsed: Int,
    val initMs: Long,
    val firstFrameMs: Long,
    val normalPerf: TelemetryHistogram.Snapshot,
    val glassPerf: TelemetryHistogram.Snapshot,
    val errors: Map<String, Int>,
    val fallbacks: Map<String, Int>
) {
    fun toCompactJson(gson: Gson = DEFAULT_GSON): String {
        val root = JsonObject().apply {
            addProperty("v", schemaVersion)
            addProperty("p", project)
            addProperty("id", installId)
            addProperty("d", dayUtc)
            addProperty("seq", seq.coerceIn(1, 1000))
            addProperty("new", if (isNew) 1 else 0)
            addProperty("pv", env.pluginVersion)
            addProperty("sv", env.spwVersion)
            addProperty("ch", env.channel)
            addProperty("os", env.os)
            addProperty("gpu", env.gpu)
            addProperty("hz", env.refreshHz.coerceIn(24, 1000))
            addProperty("dpi", env.dpiPercent.coerceIn(50, 600))
            addProperty("hdr", if (env.hdr) 1 else 0)
            addProperty("ren", env.renderBackend)
            addProperty("cap", env.capturePath)
            addProperty("run", launches.coerceIn(0, 1000))
            addProperty("up_s", uptimeSec.coerceIn(0L, 86_400L))
            addProperty("vis_s", visibleSec.coerceIn(0L, 86_400L))
            addProperty("f_on", featuresEnabled)
            addProperty("f_use", featuresUsed)
            addProperty("init_ms", initMs.coerceIn(0L, 600_000L))
            addProperty("f1_ms", firstFrameMs.coerceIn(0L, 600_000L))
            addProperty("hv", TelemetryHistogram.VERSION)
            if (!normalPerf.isEmpty) add("pn", perfObject(normalPerf))
            if (!glassPerf.isEmpty) add("pg", perfObject(glassPerf))
            if (errors.isNotEmpty()) {
                val obj = JsonObject()
                errors.entries.sortedBy { it.key }.forEach { (k, v) -> if (v > 0) obj.addProperty(k, v.coerceAtMost(10_000)) }
                if (obj.size() > 0) add("err", obj)
            }
            if (fallbacks.isNotEmpty()) {
                val obj = JsonObject()
                fallbacks.entries.sortedBy { it.key }.forEach { (k, v) -> if (v > 0) obj.addProperty(k, v.coerceAtMost(10_000)) }
                if (obj.size() > 0) add("fb", obj)
            }
        }
        return gson.toJson(root)
    }

    private fun perfObject(snap: TelemetryHistogram.Snapshot): JsonObject = JsonObject().apply {
        addProperty("n", snap.frames)
        addProperty("ms", snap.activeMs)
        addProperty("drop", snap.droppedFrames)
        val arr = JsonArray()
        for (value in snap.buckets) arr.add(value)
        add("h", arr)
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val PROJECT_ID = "spw-island"
        const val MAX_PAYLOAD_BYTES = 2048
        val DEFAULT_GSON = Gson()
    }
}

internal data class TelemetryFaultReport(
    val schemaVersion: Int = TelemetryDailyReport.SCHEMA_VERSION,
    val project: String = TelemetryDailyReport.PROJECT_ID,
    val installId: String,
    val dayUtc: String,
    val errorCode: String,
    val env: TelemetryEnvironment
) {
    fun toCompactJson(gson: Gson = TelemetryDailyReport.DEFAULT_GSON): String {
        val root = JsonObject().apply {
            addProperty("v", schemaVersion)
            addProperty("p", project)
            addProperty("id", installId)
            addProperty("d", dayUtc)
            addProperty("code", errorCode)
            addProperty("pv", env.pluginVersion)
            addProperty("sv", env.spwVersion)
            addProperty("ch", env.channel)
            addProperty("os", env.os)
            addProperty("gpu", env.gpu)
            addProperty("ren", env.renderBackend)
            addProperty("cap", env.capturePath)
        }
        return gson.toJson(root)
    }
}
