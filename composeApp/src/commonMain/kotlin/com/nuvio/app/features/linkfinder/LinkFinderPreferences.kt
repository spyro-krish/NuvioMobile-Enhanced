package com.nuvio.app.features.linkfinder

enum class LinkFinderMode {
    /** Feature off: the app behaves exactly like upstream. */
    OFF,

    /** Parse and rank only; no network probes. */
    RANK_ONLY,

    /** Rank, and verify links from this device. */
    RANK_AND_VERIFY,

    /** Rank, verify, and let autoplay pick the best verified link. */
    RANK_VERIFY_AUTOPLAY,
}

/** Which list the "Best links" box opens on. */
enum class BestLinksTab { DIRECT, TORRENTS, ALL }

/**
 * User preferences. Defaults encode the owner's order:
 * 4K always above 1080p; then IMAX > HDR10(+)/HLG > Dolby Vision > Tamil/English multi-audio + premium audio
 * > file size (10–45 GB best for 4K) > measured speed. 720p and below, CAM/TS and archives are dropped.
 *
 * Verification has two phases:
 *  1. quick check ([checkAllDirectLinks]): every direct link gets a tiny [quickCheckBytes] request — alive? a real
 *     video? right size? — up to [maxChecksPerTitle] links;
 *  2. speed test: the best [verifyTopK] working direct links get a full sample to measure real Mbps.
 */
data class LinkFinderPreferences(
    val mode: LinkFinderMode = LinkFinderMode.RANK_AND_VERIFY,
    val minResolution: LfResolution = LfResolution.FHD1080,
    val dropUnknownResolution: Boolean = false,
    val preferredLanguages: List<String> = listOf("tamil", "english"),
    val sizeSweetSpotMinGb: Double = 10.0,
    val sizeSweetSpotMaxGb: Double = 45.0,
    val sizeTooLargeGb: Double = 65.0,
    val minMbps4k: Double = 25.0,
    val minMbps1080: Double = 8.0,
    val includeTorrents: Boolean = true,
    val minSeeds4k: Int = 12,
    val minSeeds1080: Int = 5,
    /** Phase 1: quick-check every direct link (not only the best ones). */
    val checkAllDirectLinks: Boolean = true,
    val quickCheckBytes: Long = 64L * 1024,
    /** Phase 2: how many of the best working direct links get the full speed test. */
    val verifyTopK: Int = 15,
    val maxChecksPerTitle: Int = 600,
    val maxParallelProbes: Int = 6,
    /** Checks running at once against one host (avoids HTTP 429 "too many requests"). */
    val maxPerHost: Int = 2,
    /** Speed-test sample: read up to this much, or for [speedTestWindowMs] after the first byte, whichever is first. */
    val probeBytes4k: Long = 16L * 1024 * 1024,
    val probeBytes1080: Long = 6L * 1024 * 1024,
    val speedTestWindowMs: Long = 6_000L,
    /** Connect + first byte must happen within this; the speed-test window comes on top. */
    val perLinkTimeoutMs: Long = 8_000L,
    /** A link must be this much faster than the file's bitrate to play without buffering (1.15 = 15 % spare). */
    val playbackHeadroom: Double = 1.15,
    /** Torrents: ask the trackers for live seeders instead of trusting the number the addon printed. */
    val checkTorrentSwarms: Boolean = true,
    /** No new checks start after this long since the title's streams began loading. */
    val totalBudgetMs: Long = 180_000L,
    val cacheTtlMs: Long = 30L * 60L * 1000L,
    val verifyOnWifiOnly: Boolean = false,
    val defaultBestLinksTab: BestLinksTab = BestLinksTab.DIRECT,
) {
    val verifies: Boolean
        get() = mode == LinkFinderMode.RANK_AND_VERIFY || mode == LinkFinderMode.RANK_VERIFY_AUTOPLAY

    val enabled: Boolean get() = mode != LinkFinderMode.OFF
}
