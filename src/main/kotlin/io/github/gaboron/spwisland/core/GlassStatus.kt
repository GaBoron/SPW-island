// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

/** [hdrWhiteNits] is null for SDR and zero when Windows could not report the HDR display's SDR white. */
internal data class GlassStatus(val summary: String, val detail: String = "", val warning: Boolean = false,
                                val framesPerSecond: Int? = null, val nativeTimeMs: Long? = null,
                                val hdrWhiteNits: Int? = null)
