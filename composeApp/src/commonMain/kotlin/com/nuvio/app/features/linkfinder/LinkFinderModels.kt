package com.nuvio.app.features.linkfinder

/**
 * Smart Link Finder: shared, app-independent models.
 *
 * The apps adapt their own stream type (StreamItem) into [LinkCandidate]; everything in this package is pure
 * common Kotlin so the same files compile on Android, iOS and Desktop.
 */

enum class LfResolution(val rank: Int, val label: String) {
    UNKNOWN(0, "Unknown"),
    SD(1, "SD"),
    HD720(2, "720p"),
    FHD1080(3, "1080p"),
    UHD2160(4, "4K"),
}

enum class LfHdr(val rank: Int, val label: String) {
    NONE(0, ""),
    HLG(1, "HLG"),
    HDR10(2, "HDR10"),
    HDR10_PLUS(3, "HDR10+"),
}

enum class LfCodec(val label: String) {
    UNKNOWN(""),
    AVC("H.264"),
    HEVC("HEVC"),
    AV1("AV1"),
}

enum class LfAudio(val label: String, val premium: Boolean) {
    ATMOS("Atmos", true),
    TRUEHD("TrueHD", true),
    DTS_X("DTS:X", true),
    DTS_HD_MA("DTS-HD MA", true),
    DTS_HD("DTS-HD", true),
    DTS("DTS", false),
    DDP("DD+", false),
    DD("DD", false),
    AAC("AAC", false),
}

enum class LfLinkKind { HTTP, TORRENT }

/** One playable option for a title, as returned by an addon, plugin, debrid service or torrent source. */
data class LinkCandidate(
    /** Stable identity within a title: the URL for HTTP links, `btih:<hash>:<fileIdx>` for torrents. */
    val key: String,
    val kind: LfLinkKind,
    val url: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val name: String = "",
    val title: String = "",
    val description: String = "",
    val filename: String? = null,
    val videoSizeBytes: Long? = null,
    /** Headers the player must send (addon proxyHeaders); the probe sends them too. */
    val requestHeaders: Map<String, String> = emptyMap(),
    /** Debrid "instant"/cached link: plays without waiting for a download. */
    val isDebridInstant: Boolean = false,
    /** Never probe automatically (e.g. debrid "resolve" URLs that add torrents to the user's account). */
    val probeAllowed: Boolean = true,
    val sourceName: String = "",
    /** Torrent trackers the addon listed (e.g. "udp://tracker.opentrackr.org:1337/announce"). */
    val trackers: List<String> = emptyList(),
)

/** What the release name, description, filename and URL say about a link. */
data class ReleaseInfo(
    val resolution: LfResolution = LfResolution.UNKNOWN,
    val imax: Boolean = false,
    val hdr: LfHdr = LfHdr.NONE,
    val dolbyVision: Boolean = false,
    val codec: LfCodec = LfCodec.UNKNOWN,
    val audio: Set<LfAudio> = emptySet(),
    /** Canonical lowercase language names, e.g. "tamil", "english". */
    val languages: Set<String> = emptySet(),
    val multiAudio: Boolean = false,
    val sizeBytes: Long? = null,
    val seeders: Int? = null,
    /** CAM / TS / TC / SCR copies. */
    val lowQuality: Boolean = false,
    /** .zip / .rar / .7z and friends: not directly playable. */
    val archive: Boolean = false,
) {
    val hasHdr: Boolean get() = hdr != LfHdr.NONE
    val premiumAudioCount: Int get() = audio.count { it.premium }
}

enum class LinkStatus { UNCHECKED, CHECKING, OK, SLOW, DEAD, NOT_VIDEO, TIMEOUT }

enum class ContentKind {
    MATROSKA, MP4, MPEG_TS, HLS, AVI, HTML, JSON, ZIP, RAR, SEVEN_ZIP, UNKNOWN;

    val isVideo: Boolean get() = this == MATROSKA || this == MP4 || this == MPEG_TS || this == HLS || this == AVI
    val isArchive: Boolean get() = this == ZIP || this == RAR || this == SEVEN_ZIP
}

/** Result of verifying one link from this device. */
data class LinkHealth(
    val status: LinkStatus,
    /** Measured throughput of the probe sample (megabits per second), when it could be measured. */
    val mbps: Double? = null,
    /** Time to first byte. */
    val ttfbMs: Long? = null,
    val contentKind: ContentKind = ContentKind.UNKNOWN,
    /** Full file size reported by the server (Content-Range total or Content-Length). */
    val totalSizeBytes: Long? = null,
    val reason: String? = null,
    val checkedAtMs: Long = 0L,
    /**
     * True after the full speed test (large sample). False after a quick check, which only proves the link is
     * alive and a real video.
     */
    val speedTested: Boolean = false,
    /**
     * Speed this file needs to play without buffering: its average bitrate (size ÷ runtime) plus headroom, and never
     * below the minimum for its resolution. Null when unknown.
     */
    val neededMbps: Double? = null,
    /** Torrents: live seeders / leechers reported by the trackers right now (null = not asked or no answer). */
    val seeders: Int? = null,
    val leechers: Int? = null,
) {
    val isFailed: Boolean
        get() = status == LinkStatus.DEAD || status == LinkStatus.NOT_VIDEO || status == LinkStatus.TIMEOUT

    companion object {
        val Unchecked = LinkHealth(LinkStatus.UNCHECKED)
    }
}

enum class TorrentHealth { NOT_TORRENT, UNKNOWN, WEAK, HEALTHY }

enum class RejectReason(val label: String) {
    LOW_RESOLUTION("Below minimum resolution"),
    LOW_QUALITY_SOURCE("CAM / TS / screener"),
    ARCHIVE("Archive, not a video"),
    UNKNOWN_RESOLUTION("Unknown resolution"),
    TORRENTS_DISABLED("Torrents turned off"),
    DEAD("Link is dead"),
    NOT_VIDEO("Not a video"),
    TIMEOUT("Did not respond"),
}

/** A candidate after parsing, verification and filtering. [rejectReason] == null means it is kept. */
data class RankedLink(
    val candidate: LinkCandidate,
    val info: ReleaseInfo,
    val health: LinkHealth,
    val torrentHealth: TorrentHealth,
    val rejectReason: RejectReason?,
) {
    val isKept: Boolean get() = rejectReason == null

    /** Kept but pushed to the bottom of its resolution tier (too slow, or a torrent with too few seeds). */
    val isDemoted: Boolean get() = health.status == LinkStatus.SLOW || torrentHealth == TorrentHealth.WEAK
}
