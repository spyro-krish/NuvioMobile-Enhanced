package com.nuvio.app.features.linkfinder

enum class LinkFinderMode {
    /** Feature off: the app behaves exactly like upstream. */
    OFF,

    /** Parse and rank only; no network probes. */
    RANK_ONLY,

    /** Rank, and verify the best candidates from this device. */
    RANK_AND_VERIFY,

    /** Rank, verify, and let autoplay pick the best verified link. */
    RANK_VERIFY_AUTOPLAY,
}

/**
 * User preferences. Defaults encode the owner's order:
 * 4K always above 1080p; then IMAX > HDR10(+)/HLG > Dolby Vision > Tamil/English multi-audio + premium audio
 * > file size (10–45 GB best for 4K) > measured speed. 720p and below, CAM/TS and archives are dropped.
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
    /** How many of the best-ranked HTTP links to verify per title. */
    val verifyTopK: Int = 12,
    val maxParallelProbes: Int = 3,
    val probeBytes4k: Long = 4L * 1024 * 1024,
    val probeBytes1080: Long = 2L * 1024 * 1024,
    val perLinkTimeoutMs: Long = 6_000L,
    /** No new probes start after this much time has passed since the title's streams began loading. */
    val totalBudgetMs: Long = 15_000L,
    val cacheTtlMs: Long = 30L * 60L * 1000L,
    val verifyOnWifiOnly: Boolean = false,
) {
    val verifies: Boolean
        get() = mode == LinkFinderMode.RANK_AND_VERIFY || mode == LinkFinderMode.RANK_VERIFY_AUTOPLAY

    val enabled: Boolean get() = mode != LinkFinderMode.OFF
}
