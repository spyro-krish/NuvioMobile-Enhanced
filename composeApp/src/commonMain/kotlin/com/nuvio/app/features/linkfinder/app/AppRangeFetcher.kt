package com.nuvio.app.features.linkfinder.app

import com.nuvio.app.features.autosync.AutoSyncHttpClientKind
import com.nuvio.app.features.autosync.AutoSyncHttpResponse
import com.nuvio.app.features.autosync.autoSyncHttpGet
import com.nuvio.app.features.linkfinder.ContentSniffer
import com.nuvio.app.features.linkfinder.ProbeRequest
import com.nuvio.app.features.linkfinder.ProbeResponse
import com.nuvio.app.features.linkfinder.RangeFetcher
import kotlinx.coroutines.CancellationException
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * [RangeFetcher] on the app's own streaming client ([autoSyncHttpGet], CONTAINER_INDEX kind: OkHttp on Android,
 * Darwin on iOS, the JVM client on Desktop). It streams the body, stops at maxBytes even when the server ignores
 * Range, and cancelling the caller cancels the network call — unlike a buffering client.
 */
internal object AppRangeFetcher : RangeFetcher {

    private const val READ_CHUNK = 64 * 1024

    override suspend fun fetch(request: ProbeRequest): ProbeResponse {
        val headers = LinkedHashMap<String, String>()
        request.headers.forEach { (name, value) ->
            if (!name.equals("Host", ignoreCase = true) && !name.equals("Range", ignoreCase = true)) {
                headers[name] = value
            }
        }
        headers["Range"] = "bytes=0-${request.maxBytes - 1}"
        headers["Accept-Encoding"] = "identity"

        val start = TimeSource.Monotonic.markNow()
        return try {
            autoSyncHttpGet(
                url = request.url,
                headers = headers,
                kind = AutoSyncHttpClientKind.CONTAINER_INDEX,
                timeoutMs = request.timeoutMs,
            ) { response -> readSample(response, request.maxBytes, request.sampleWindowMs, start) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            ProbeResponse(statusCode = 0, error = error.message ?: error::class.simpleName ?: "Request failed")
        }
    }

    private suspend fun readSample(
        response: AutoSyncHttpResponse,
        maxBytes: Long,
        sampleWindowMs: Long,
        start: TimeSource.Monotonic.ValueTimeMark,
    ): ProbeResponse {
        val head = ByteArray(ContentSniffer.HEAD_BYTES)
        var headLength = 0
        var bytesRead = 0L
        var firstByteAt: Duration? = null
        var lastByteAt = Duration.ZERO
        var error: String? = null

        if (response.status in 200..299) {
            val buffer = ByteArray(READ_CHUNK)
            try {
                while (bytesRead < maxBytes) {
                    val wanted = minOf(buffer.size.toLong(), maxBytes - bytesRead).toInt()
                    val read = response.body.read(buffer, 0, wanted)
                    if (read < 0) break
                    if (read == 0) continue
                    if (firstByteAt == null) firstByteAt = start.elapsedNow()
                    if (headLength < head.size) {
                        val copy = minOf(read, head.size - headLength)
                        buffer.copyInto(head, headLength, 0, copy)
                        headLength += copy
                    }
                    bytesRead += read
                    lastByteAt = start.elapsedNow()
                    // Time-boxed speed test: a slow link stops after the window with a real measurement
                    // instead of running into the timeout.
                    val firstAt = firstByteAt
                    if (sampleWindowMs > 0 && firstAt != null && (lastByteAt - firstAt).inWholeMilliseconds >= sampleWindowMs) break
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (readError: Throwable) {
                error = readError.message ?: "Read failed"
            }
        }

        val first = firstByteAt
        return ProbeResponse(
            statusCode = response.status,
            contentType = response.header("content-type"),
            totalSizeBytes = totalSize(response),
            head = head.copyOf(headLength),
            bytesRead = bytesRead,
            ttfbMs = (first ?: start.elapsedNow()).inWholeMilliseconds,
            transferMs = if (first == null) 0L else (lastByteAt - first).inWholeMilliseconds,
            error = error,
        )
    }

    /** "bytes 0-4194303/123456789" → 123456789; a plain 200 → Content-Length. */
    private fun totalSize(response: AutoSyncHttpResponse): Long? {
        val contentRange = response.header("content-range")
        if (contentRange != null) {
            return contentRange.substringAfterLast('/', "").trim().toLongOrNull()
        }
        if (response.status == 200) {
            return response.header("content-length")?.trim()?.toLongOrNull()
        }
        return null
    }
}
