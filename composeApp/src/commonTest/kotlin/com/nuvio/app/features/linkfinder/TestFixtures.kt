package com.nuvio.app.features.linkfinder

internal const val GIB: Long = 1024L * 1024 * 1024
internal const val MIB: Long = 1024L * 1024

internal fun http(
    name: String = "Server",
    title: String = "",
    description: String = "",
    url: String = "https://cdn.example.com/files/Movie.mkv",
    filename: String? = null,
    videoSizeBytes: Long? = null,
    instant: Boolean = false,
    probeAllowed: Boolean = true,
    key: String = url,
) = LinkCandidate(
    key = key,
    kind = LfLinkKind.HTTP,
    url = url,
    name = name,
    title = title,
    description = description,
    filename = filename,
    videoSizeBytes = videoSizeBytes,
    isDebridInstant = instant,
    probeAllowed = probeAllowed,
)

internal fun torrent(
    title: String,
    hash: String = "a".repeat(40),
    name: String = "Torrentio",
    description: String = "",
) = LinkCandidate(
    key = "btih:$hash:0",
    kind = LfLinkKind.TORRENT,
    infoHash = hash,
    fileIdx = 0,
    name = name,
    title = title,
    description = description,
)

internal fun mkvHead(): ByteArray = ByteArray(ContentSniffer.HEAD_BYTES).also {
    it[0] = 0x1A
    it[1] = 0x45
    it[2] = 0xDF.toByte()
    it[3] = 0xA3.toByte()
}

internal fun ascii(text: String): ByteArray = text.encodeToByteArray()

/** Records calls and the maximum number of concurrent fetches. */
internal class FakeFetcher(private val handler: suspend (ProbeRequest) -> ProbeResponse) : RangeFetcher {
    val requests = mutableListOf<ProbeRequest>()
    var active = 0
        private set
    var maxActive = 0
        private set

    override suspend fun fetch(request: ProbeRequest): ProbeResponse {
        requests += request
        active++
        maxActive = maxOf(maxActive, active)
        try {
            return handler(request)
        } finally {
            active--
        }
    }
}

/** A healthy 206 response that delivered the whole sample at [mbps]. */
internal fun fastResponse(request: ProbeRequest, mbps: Double = 80.0, total: Long = 30 * GIB) = ProbeResponse(
    statusCode = 206,
    contentType = "video/x-matroska",
    totalSizeBytes = total,
    head = mkvHead(),
    bytesRead = request.maxBytes,
    ttfbMs = 120,
    transferMs = (request.maxBytes * 8.0 / (mbps * 1000.0)).toLong(),
)
