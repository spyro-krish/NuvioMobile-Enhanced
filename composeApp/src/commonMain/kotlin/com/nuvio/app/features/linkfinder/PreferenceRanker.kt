package com.nuvio.app.features.linkfinder

/**
 * Filters and orders links by the owner's preference. Ordering is lexicographic (each rule only breaks ties
 * of the rules before it), so "4K always above 1080p" and "IMAX beats everything below it" hold exactly:
 *
 *  1. resolution tier (4K > 1080p > unknown)
 *  2. healthy before demoted (too slow, or a torrent with too few seeds)
 *  3. IMAX  4. any HDR  5. Dolby Vision
 *  6. audio: preferred languages, then premium audio (Atmos/TrueHD/DTS-HD/DTS:X), then multi-audio
 *  7. size sweet spot (4K: 10–45 GB best, > 65 GB worst)
 *  8. HDR grade (HDR10+ > HDR10 > HLG)  9. debrid instant  10. measured Mbps (verified first)
 *  11. HTTP before torrent  12. seeders  — then the source's original order.
 */
object PreferenceRanker {

    fun evaluate(
        candidate: LinkCandidate,
        info: ReleaseInfo,
        health: LinkHealth,
        prefs: LinkFinderPreferences,
    ): RankedLink {
        val torrentHealth = torrentHealth(candidate, info, prefs, health)
        val reject = when {
            info.archive || health.contentKind.isArchive -> RejectReason.ARCHIVE
            info.lowQuality -> RejectReason.LOW_QUALITY_SOURCE
            info.resolution == LfResolution.UNKNOWN && prefs.dropUnknownResolution -> RejectReason.UNKNOWN_RESOLUTION
            info.resolution != LfResolution.UNKNOWN && info.resolution.rank < prefs.minResolution.rank ->
                RejectReason.LOW_RESOLUTION
            candidate.kind == LfLinkKind.TORRENT && !prefs.includeTorrents -> RejectReason.TORRENTS_DISABLED
            health.status == LinkStatus.DEAD -> RejectReason.DEAD
            health.status == LinkStatus.NOT_VIDEO -> RejectReason.NOT_VIDEO
            health.status == LinkStatus.TIMEOUT -> RejectReason.TIMEOUT
            else -> null
        }
        return RankedLink(candidate, info, health, torrentHealth, reject)
    }

    /** Live seeders from the trackers when we have them, else the number the addon printed. */
    fun seeders(link: RankedLink): Int? = link.health.seeders ?: link.info.seeders

    fun torrentHealth(
        candidate: LinkCandidate,
        info: ReleaseInfo,
        prefs: LinkFinderPreferences,
        health: LinkHealth = LinkHealth.Unchecked,
    ): TorrentHealth {
        if (candidate.kind != LfLinkKind.TORRENT) return TorrentHealth.NOT_TORRENT
        val seeders = health.seeders ?: info.seeders ?: return TorrentHealth.UNKNOWN
        val minimum = if (info.resolution == LfResolution.UHD2160) prefs.minSeeds4k else prefs.minSeeds1080
        return if (seeders >= minimum) TorrentHealth.HEALTHY else TorrentHealth.WEAK
    }

    /** Kept links, best first. The sort is stable, so equal links keep the addon order. */
    fun rank(links: List<RankedLink>, prefs: LinkFinderPreferences): List<RankedLink> =
        links.filter { it.isKept }.sortedWith(comparator(prefs))

    fun comparator(prefs: LinkFinderPreferences): Comparator<RankedLink> =
        compareByDescending<RankedLink> { it.info.resolution.rank }
            .thenBy { if (it.isDemoted) 1 else 0 }
            .thenByDescending { it.info.imax }
            .thenByDescending { it.info.hasHdr }
            .thenByDescending { it.info.dolbyVision }
            .thenByDescending { audioScore(it.info, prefs) }
            .thenByDescending { sizeBucket(it.info, prefs) }
            .thenByDescending { it.info.hdr.rank }
            .thenByDescending { it.candidate.isDebridInstant }
            .thenByDescending { it.health.mbps ?: -1.0 }
            .thenBy { if (it.candidate.kind == LfLinkKind.HTTP) 0 else 1 }
            .thenByDescending { seeders(it) ?: -1 }

    /** Preferred languages dominate (×100), then premium audio formats (×10), then a generic multi-audio flag. */
    internal fun audioScore(info: ReleaseInfo, prefs: LinkFinderPreferences): Int {
        val preferred = prefs.preferredLanguages.count { it.lowercase() in info.languages }
        return preferred * 100 + info.premiumAudioCount * 10 + if (info.multiAudio) 1 else 0
    }

    /** 2 = sweet spot, 1 = acceptable/unknown, 0 = too large. Only 4K is size-sensitive. */
    internal fun sizeBucket(info: ReleaseInfo, prefs: LinkFinderPreferences): Int {
        if (info.resolution != LfResolution.UHD2160) return 1
        val bytes = info.sizeBytes ?: return 1
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        return when {
            gb >= prefs.sizeSweetSpotMinGb && gb <= prefs.sizeSweetSpotMaxGb -> 2
            gb > prefs.sizeTooLargeGb -> 0
            else -> 1
        }
    }
}
