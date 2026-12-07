package com.nuvio.app.features.linkfinder.app

import com.nuvio.app.features.linkfinder.LfLinkKind
import com.nuvio.app.features.linkfinder.LinkCandidate
import com.nuvio.app.features.streams.StreamDebridCacheState
import com.nuvio.app.features.streams.StreamItem

/**
 * Nuvio LF glue: maps the app's [StreamItem] (identical in NuvioDesktop and NuvioMobile-Enhanced) to the shared
 * Smart Link Finder's [LinkCandidate].
 */

/** Identity used for health lookups; always equals [toLinkCandidate]'s key. Null for streams we don't handle. */
internal val StreamItem.linkFinderKey: String?
    get() {
        if (isUsenet || serverTarget != null || youTubeIdToResolve != null) return null
        val url = playableDirectUrl
        if (url != null && url.startsWith("http", ignoreCase = true) && !isTorrentStream) return url
        val hash = p2pInfoHash ?: return null
        return "btih:$hash:${p2pFileIdx ?: -1}"
    }

internal fun StreamItem.toLinkCandidate(): LinkCandidate? {
    val key = linkFinderKey ?: return null
    val isHttp = !key.startsWith("btih:")
    return LinkCandidate(
        key = key,
        kind = if (isHttp) LfLinkKind.HTTP else LfLinkKind.TORRENT,
        url = if (isHttp) key else null,
        infoHash = if (isHttp) null else p2pInfoHash,
        fileIdx = if (isHttp) null else p2pFileIdx,
        name = name.orEmpty(),
        title = title.orEmpty(),
        description = description.orEmpty(),
        filename = behaviorHints.filename,
        videoSizeBytes = behaviorHints.videoSize ?: debridCacheStatus?.cachedSize,
        requestHeaders = behaviorHints.proxyHeaders?.request.orEmpty(),
        isDebridInstant = debridResolved || debridCacheStatus?.state == StreamDebridCacheState.CACHED,
        probeAllowed = isHttp && !looksLikeDebridResolveEndpoint(key),
        sourceName = addonName,
        // Stremio "sources": "tracker:udp://…" entries name the torrent's trackers ("dht:…" entries are skipped).
        trackers = if (isHttp) emptyList() else sources.filter { it.startsWith("tracker:") }.map { it.removePrefix("tracker:") },
    )
}

/**
 * Debrid "resolve" links ask the debrid service to add/unrestrict a torrent when fetched. Probing them would
 * quietly add torrents to the user's debrid account, so they are ranked but never probed automatically.
 */
private val DEBRID_RESOLVE_MARKERS = listOf(
    "/resolve/", "/playback/", "/realdebrid/", "/alldebrid/", "/premiumize/", "/debridlink/",
    "/torbox/", "/offcloud/", "/easydebrid/", "/streaming_provider/",
)

internal fun looksLikeDebridResolveEndpoint(url: String): Boolean {
    val lower = url.lowercase()
    return DEBRID_RESOLVE_MARKERS.any { it in lower }
}
