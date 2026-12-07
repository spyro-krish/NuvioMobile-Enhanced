package com.nuvio.app.features.linkfinder

import kotlin.math.ceil

/**
 * "Will this link play without buffering?"
 *
 * A file plays smoothly when the link delivers data faster than the video consumes it. The video consumes its
 * average bitrate = file size × 8 ÷ runtime. So a 60 GB, 2 h 20 min 4K remux needs ≈ 61 Mbps (+ headroom), while a
 * 15 GB 4K encode needs only ≈ 15 Mbps. The fixed per-resolution minimum (25 Mbps 4K / 8 Mbps 1080p) is the floor.
 *
 * Equivalent view: the first minute of video is (bitrate × 60 s) of data; at the measured speed it arrives in
 * [secondsForFirstMinute] seconds. Under ~52 s (60 ÷ 1.15 headroom) it never stalls.
 */
object PlaybackMath {

    /** Average bitrate of a file in Mbps, or null when size or runtime is unknown. */
    fun bitrateMbps(sizeBytes: Long?, runtimeSec: Int?): Double? {
        if (sizeBytes == null || sizeBytes <= 0L || runtimeSec == null || runtimeSec <= 0) return null
        return sizeBytes * 8.0 / runtimeSec / 1_000_000.0
    }

    /** Speed needed to play without buffering: max(resolution floor, bitrate × headroom). */
    fun neededMbps(info: ReleaseInfo, sizeBytes: Long?, runtimeSec: Int?, prefs: LinkFinderPreferences): Double {
        val floor = if (info.resolution == LfResolution.UHD2160) prefs.minMbps4k else prefs.minMbps1080
        val fromBitrate = bitrateMbps(sizeBytes, runtimeSec)?.times(prefs.playbackHeadroom) ?: 0.0
        return maxOf(floor, fromBitrate)
    }

    /** Seconds the first minute of video takes to download at [mbps]; null when unknown. */
    fun secondsForFirstMinute(sizeBytes: Long?, runtimeSec: Int?, mbps: Double?): Int? {
        val bitrate = bitrateMbps(sizeBytes, runtimeSec) ?: return null
        if (mbps == null || mbps <= 0.0) return null
        return ceil(60.0 * bitrate / mbps).toInt()
    }

    /**
     * Runtime in seconds from text like "142 min", "2h 22min", "2 h 22 m", "1:58:00" or "58". Null when unreadable.
     */
    fun parseRuntimeSeconds(text: String?): Int? {
        val raw = text?.trim()?.lowercase().orEmpty()
        if (raw.isEmpty()) return null
        Regex("""^(\d{1,2}):(\d{2})(?::(\d{2}))?$""").find(raw)?.let { m ->
            val (a, b, c) = m.destructured
            return if (c.isEmpty()) a.toInt() * 3600 + b.toInt() * 60 else a.toInt() * 3600 + b.toInt() * 60 + c.toInt()
        }
        val hours = Regex("""(\d+)\s*h""").find(raw)?.groupValues?.get(1)?.toIntOrNull()
        val minutes = Regex("""(\d+)\s*m""").find(raw)?.groupValues?.get(1)?.toIntOrNull()
        if (hours != null || minutes != null) return ((hours ?: 0) * 60 + (minutes ?: 0)).takeIf { it > 0 }?.times(60)
        return Regex("""^(\d{1,3})$""").find(raw)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.times(60)
    }

    /** When the real runtime is unknown: a typical movie / episode length (seconds). */
    fun typicalRuntimeSeconds(type: String): Int = if (type.equals("movie", ignoreCase = true)) 8_100 else 2_700
}
