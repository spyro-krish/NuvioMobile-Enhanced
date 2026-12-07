package com.nuvio.app.features.linkfinder

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** A ranged GET of the first [maxBytes] of [url]. */
data class ProbeRequest(
    val url: String,
    val headers: Map<String, String>,
    val maxBytes: Long,
    val timeoutMs: Long,
    /** Stop reading this long after the first body byte, even before [maxBytes] (0 = no limit). */
    val sampleWindowMs: Long = 0L,
)

/**
 * What the platform fetcher observed. Timing is measured by the fetcher so throughput reflects the actual
 * transfer, not coroutine scheduling.
 */
class ProbeResponse(
    val statusCode: Int,
    val contentType: String? = null,
    /** Full resource size: Content-Range total for 206, Content-Length for 200. */
    val totalSizeBytes: Long? = null,
    /** First bytes of the body (up to [ContentSniffer.HEAD_BYTES]). */
    val head: ByteArray = ByteArray(0),
    /** Body bytes read before stopping (the fetcher stops at maxBytes, even if the server ignored Range). */
    val bytesRead: Long = 0L,
    /** Request start → first body byte. */
    val ttfbMs: Long = 0L,
    /** First body byte → last body byte read. */
    val transferMs: Long = 0L,
    /** Transport error (connection reset, TLS, DNS…). Bytes read before the error still count. */
    val error: String? = null,
)

/**
 * Platform hook. Implementations MUST stream the body and stop after [ProbeRequest.maxBytes] (cancelling the
 * request), follow redirects, send [ProbeRequest.headers] plus `Range: bytes=0-(maxBytes-1)`, and honour
 * coroutine cancellation. Do NOT use a client that buffers the whole body first (that is what made the old
 * iPad JS plugin hang on servers that ignore Range).
 */
fun interface RangeFetcher {
    suspend fun fetch(request: ProbeRequest): ProbeResponse
}

/** Verifies one HTTP link from this device: alive? a real video? how fast? */
class HttpLinkVerifier(
    private val fetcher: RangeFetcher,
    private val clock: () -> Long,
) {

    /**
     * [quick] = phase 1: only [LinkFinderPreferences.quickCheckBytes] are read — enough to prove the link is alive, a
     * real video and the right size, but not to measure speed. Otherwise the full speed-test sample is read.
     */
    suspend fun verify(
        candidate: LinkCandidate,
        info: ReleaseInfo,
        prefs: LinkFinderPreferences,
        quick: Boolean = false,
        /** The title's runtime, to work out the speed this file needs (see [PlaybackMath]). */
        runtimeSec: Int? = null,
    ): LinkHealth {
        val url = candidate.url
        if (url.isNullOrBlank() || !url.startsWith("http", ignoreCase = true)) {
            return LinkHealth(LinkStatus.DEAD, reason = "No HTTP URL", checkedAtMs = clock())
        }
        val is4k = info.resolution == LfResolution.UHD2160
        val maxBytes = when {
            quick -> prefs.quickCheckBytes
            is4k -> prefs.probeBytes4k
            else -> prefs.probeBytes1080
        }
        val window = if (quick) 0L else prefs.speedTestWindowMs
        val timeoutMs = prefs.perLinkTimeoutMs + window

        val response = try {
            withTimeoutOrNull(timeoutMs) {
                fetcher.fetch(ProbeRequest(url, candidate.requestHeaders, maxBytes, timeoutMs, window))
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            return LinkHealth(LinkStatus.DEAD, reason = error.message ?: "Request failed", checkedAtMs = clock())
        } ?: return LinkHealth(
            LinkStatus.TIMEOUT,
            reason = "No answer within ${prefs.perLinkTimeoutMs / 1000}s",
            checkedAtMs = clock(),
        )

        val health = classify(response, info, prefs, runtimeSec)
        // A quick check never claims a speed; a full test is final even when no speed could be measured.
        return if (quick && health.contentKind != ContentKind.HLS) {
            health.copy(mbps = null, status = if (health.status == LinkStatus.SLOW) LinkStatus.OK else health.status, speedTested = false)
        } else {
            health.copy(speedTested = true)
        }
    }

    internal fun classify(
        response: ProbeResponse,
        info: ReleaseInfo,
        prefs: LinkFinderPreferences,
        runtimeSec: Int? = null,
    ): LinkHealth {
        val now = clock()
        if (response.error != null && response.bytesRead == 0L) {
            return LinkHealth(LinkStatus.DEAD, reason = response.error, checkedAtMs = now)
        }
        if (response.statusCode == 429 || response.statusCode == 503) {
            return LinkHealth(LinkStatus.DEAD, reason = "$BUSY_PREFIX${response.statusCode}", checkedAtMs = now)
        }
        if (response.statusCode !in 200..299) {
            return LinkHealth(LinkStatus.DEAD, reason = "HTTP ${response.statusCode}", checkedAtMs = now)
        }

        val sniffed = ContentSniffer.sniff(response.head)
        val kind = if (sniffed != ContentKind.UNKNOWN) sniffed else ContentSniffer.fromContentType(response.contentType)
        val base = LinkHealth(
            status = LinkStatus.OK,
            ttfbMs = response.ttfbMs,
            contentKind = kind,
            totalSizeBytes = response.totalSizeBytes,
            checkedAtMs = now,
        )

        if (kind.isArchive) return base.copy(status = LinkStatus.NOT_VIDEO, reason = "Archive (${kind.name.lowercase()})")
        if (kind == ContentKind.HTML || kind == ContentKind.JSON) {
            return base.copy(status = LinkStatus.NOT_VIDEO, reason = "Web page, not a video")
        }
        if (kind == ContentKind.HLS) {
            // A playlist downloads instantly; its speed says nothing about the video segments.
            return base.copy(reason = "HLS playlist")
        }
        val total = response.totalSizeBytes
        if (total != null && total in 1 until MIN_VIDEO_BYTES) {
            return base.copy(status = LinkStatus.NOT_VIDEO, reason = "File too small (${LinkBadges.formatSize(total)})")
        }

        val mbps = if (response.bytesRead >= MIN_SPEED_SAMPLE_BYTES) {
            val ms = response.transferMs.coerceAtLeast(1L)
            response.bytesRead * 8.0 / ms / 1000.0
        } else {
            null
        }
        val needed = PlaybackMath.neededMbps(info, total ?: info.sizeBytes, runtimeSec, prefs)
        val withNeed = base.copy(neededMbps = needed)
        return when {
            mbps == null -> withNeed.copy(reason = "Speed not measured")
            mbps < needed -> withNeed.copy(
                status = LinkStatus.SLOW,
                mbps = mbps,
                reason = "Needs ${needed.toInt()} Mbps to play without buffering",
            )
            else -> withNeed.copy(mbps = mbps)
        }
    }

    companion object {
        /** Anything smaller than this is a sample, a placeholder or an error page, not a movie/episode. */
        const val MIN_VIDEO_BYTES: Long = 20L * 1024 * 1024

        /** Below this many bytes the transfer time is dominated by latency; don't report a speed. */
        const val MIN_SPEED_SAMPLE_BYTES: Long = 256L * 1024

        /** Reason prefix for HTTP 429 / 503: the host is busy, not the link dead; worth one or two retries. */
        const val BUSY_PREFIX: String = "Server busy · HTTP "

        fun isBusy(health: LinkHealth): Boolean =
            health.status == LinkStatus.DEAD && health.reason?.startsWith(BUSY_PREFIX) == true
    }
}
