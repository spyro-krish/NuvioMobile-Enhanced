package com.nuvio.app.features.linkfinder

import kotlin.math.roundToLong

/** Short texts for stream-card badges. Pure functions so both apps render the same wording. */
object LinkBadges {

    /** e.g. "✓ 48.3 Mbps", "⚠ 6.1 Mbps", "✗ Dead", "… Checking". Null when there is nothing to show. */
    fun health(health: LinkHealth): String? {
        val seeders = health.seeders
        if (seeders != null) {
            // Torrent with a live tracker answer.
            return when (health.status) {
                LinkStatus.SLOW -> "⚠ $seeders live seed${if (seeders == 1) "" else "s"}"
                LinkStatus.CHECKING -> "… Checking"
                else -> "🧲 $seeders live seed${if (seeders == 1) "" else "s"}"
            }
        }
        val needs = health.neededMbps?.let { " · needs ${it.roundToLong()}" }.orEmpty()
        return when (health.status) {
            LinkStatus.UNCHECKED -> null
            LinkStatus.CHECKING -> "… Checking"
            LinkStatus.OK -> health.mbps?.let { "✓ ${formatMbps(it)} Mbps$needs" } ?: "✓ Works"
            LinkStatus.SLOW -> "⚠ ${health.mbps?.let(::formatMbps) ?: "?"} Mbps$needs"
            LinkStatus.DEAD -> "✗ Dead"
            LinkStatus.NOT_VIDEO -> "✗ Not a video"
            LinkStatus.TIMEOUT -> "✗ No answer"
        }
    }

    /** e.g. "🧲 54 seeds" (as the addon listed them). */
    fun seeds(info: ReleaseInfo): String? = info.seeders?.let { "🧲 $it seeds" }

    /** e.g. "4K · IMAX · HDR10+ · DV · Tamil+English · Atmos · 32.1 GB". */
    fun features(info: ReleaseInfo, preferredLanguages: List<String> = emptyList()): String {
        val parts = mutableListOf<String>()
        if (info.resolution != LfResolution.UNKNOWN) parts += info.resolution.label
        if (info.imax) parts += "IMAX"
        if (info.hasHdr) parts += info.hdr.label
        if (info.dolbyVision) parts += "DV"
        val languages = preferredLanguages.filter { it.lowercase() in info.languages }
            .ifEmpty { info.languages.toList() }
        if (languages.isNotEmpty()) parts += languages.joinToString("+") { it.replaceFirstChar(Char::uppercaseChar) }
        else if (info.multiAudio) parts += "Multi-audio"
        info.audio.firstOrNull { it.premium }?.let { parts += it.label }
        info.sizeBytes?.let { parts += formatSize(it) }
        return parts.joinToString(" · ")
    }

    fun formatMbps(value: Double): String =
        if (value >= 100.0) value.roundToLong().toString() else oneDecimal(value)

    fun formatSize(bytes: Long): String {
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) "${oneDecimal(gb)} GB" else "${(bytes / (1024.0 * 1024.0)).roundToLong()} MB"
    }

    private fun oneDecimal(value: Double): String {
        val tenths = (value * 10.0).roundToLong()
        return "${tenths / 10}.${tenths % 10}"
    }
}
