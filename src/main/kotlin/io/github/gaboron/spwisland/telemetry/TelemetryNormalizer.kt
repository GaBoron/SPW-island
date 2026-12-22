// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.telemetry

import java.net.URI
import java.util.Locale

/** Privacy-safe normalization helpers. Never emit usernames, paths, serials, LUIDs or raw identifiers. */
internal object TelemetryNormalizer {
    private val hardwareIdPattern = Regex(
        """(?i)\b(?:PCI|VEN|DEV|SUBSYS|REV|LUID|GUID|DEVNODE|HDAUDIO|USB)[_:=\\/-][A-Z0-9&._-]*"""
    )
    private val hexTokenPattern = Regex("""(?i)\b(?:0x[0-9a-f]{4,}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\b""")
    private val parenJunkPattern = Regex("""(?i)\(\s*(?:TM|R|C|OEM|ES|QS)\s*\)""")
    private val trailingNoisePattern = Regex("""(?i)\s*(?:,?\s*(?:with\s+)?\d+\s*(?:GB|MB)\s*(?:GDDR\dX?|VRAM|HBM\d?)?|adapter|series|graphics\s+adapter|microsoft\s+basic\s+render\s+driver\s*-\s*.*|\(microsoft\s+corporation.*\)|wddm\s*\d+(?:\.\d+)?)$""")
    private val whitespacePattern = Regex("""\s+""")

    fun normalizeChannel(raw: String?): String {
        val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            value.isEmpty() -> "other"
            value.contains("steam") -> "steam"
            value.contains("microsoft") || value.contains("msstore") || value.contains("ms_store") ||
                value.contains("store") || value.contains("msix") || value.contains("uwp") -> "ms_store"
            else -> "other"
        }
    }

    fun normalizeOs(osName: String?, osVersion: String?, windowsBuild: Int? = null): String {
        val name = osName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val version = osVersion?.trim().orEmpty()
        val build = windowsBuild?.takeIf { it in 1000..999999 }
            ?: Regex("""(\d{5})""").find(version)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return when {
            name.contains("windows 11") || (name.contains("windows") && (build ?: 0) >= 22000) ->
                if (build != null) "win11-$build" else "win11"
            name.contains("windows 10") || name.contains("windows") ->
                if (build != null) "win10-$build" else "win10"
            name.contains("linux") -> "linux"
            else -> "other"
        }
    }

    /**
     * Keep specific GPU model and Laptop/Mobile distinction; strip hardware IDs, serials,
     * trademark markers and redundant vendor suffixes.
     */
    fun normalizeGpu(raw: String?): String {
        if (raw.isNullOrBlank()) return "unknown"
        var value = raw
            .replace("®", " ")
            .replace("™", " ")
            .replace("©", " ")
        value = hardwareIdPattern.replace(value, " ")
        value = hexTokenPattern.replace(value, " ")
        value = parenJunkPattern.replace(value, " ")
        // Strip everything after common driver/memory separator markers like " / " or " | " or " @ "
        value = value.substringBefore(" | ").substringBefore(" @ ").substringBefore(";")
        value = value.replace(Regex("""(?i)\s+/\s+.*$"""), "")
        value = value.replace(Regex("""(?i)\s+\([^)]*(?:directx|wddm|d3d|vulkan|rev|step|driver|luid|pci)[^)]*\)"""), "")
        repeat(3) {
            val next = trailingNoisePattern.replace(value.trim(), "").trim()
            value = next.trimEnd('-', ',', '/')
        }
        value = whitespacePattern.replace(value, " ").trim()
        // Reject strings that still look like raw device paths or serial blobs.
        if (value.isEmpty() || value.length < 3 || value.contains("\\") || value.contains("/")) {
            return "unknown"
        }
        return value.take(64)
    }

    fun normalizeRenderBackend(raw: String?): String {
        val value = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
        return when {
            value.contains("DIRECT3D") || value == "D3D" || value.contains("D3D11") || value.contains("D3D12") -> "d3d"
            value.contains("OPENGL") || value == "GL" -> "gl"
            value.contains("VULKAN") -> "vk"
            value.contains("SOFTWARE") || value == "SW" -> "sw"
            value.isEmpty() -> "unknown"
            else -> "other"
        }
    }

    fun normalizeCapturePath(raw: String?): String {
        val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            value.isEmpty() || value == "none" -> "none"
            value == "gpu_shared" || value.contains("gpu 共享") || value.contains("shared") -> "gpu_shared"
            value == "cpu_readback" || value.contains("cpu") -> "cpu_readback"
            value == "native_blur" || value.contains("gaussian") || value.contains("高斯") -> "native_blur"
            else -> "other"
        }
    }

    fun normalizeVersion(raw: String?): String {
        val value = raw?.trim().orEmpty()
        val match = Regex("""^[0-9A-Za-z._+-]{1,32}$""").matches(value)
        return if (match) value else "unknown"
    }

    /** Only accept explicit HTTPS base URLs with no credentials, query, or fragment. Blank disables networking. */
    fun sanitizeEndpoint(raw: String?): String {
        val trimmed = raw?.trim()?.trimEnd('/').orEmpty()
        if (trimmed.isEmpty()) return ""
        return try {
            val uri = URI(trimmed)
            if (!uri.scheme.equals("https", ignoreCase = true)) return ""
            if (uri.host.isNullOrBlank()) return ""
            if (uri.userInfo != null || uri.query != null || uri.fragment != null) return ""
            trimmed
        } catch (_: Exception) {
            ""
        }
    }
}
