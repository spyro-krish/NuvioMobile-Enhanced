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
    trackers: List<String> = emptyList(),
) = LinkCandidate(
    key = "btih:$hash:0",
    kind = LfLinkKind.TORRENT,
    infoHash = hash,
    fileIdx = 0,
    name = name,
    title = title,
    description = description,
    trackers = trackers,
)

/** A fake UDP tracker world: host → (info hash → stats). Unknown hosts never answer. */
internal class FakeTrackers(private val swarms: Map<String, Map<String, SwarmStats>>) : UdpTransport {
    val opened = mutableListOf<String>()
    var scrapeRequests = 0
        private set

    override suspend fun <T> open(host: String, port: Int, block: suspend (UdpLink) -> T): T {
        opened += host
        val known = swarms[host]
        val inbox = ArrayDeque<ByteArray>()
        return block(object : UdpLink {
            override suspend fun send(data: ByteArray) {
                if (known == null) return
                val action = data.readInt(8)
                val tx = data.readInt(12)
                if (data.size == 16 && data.readInt(8) == 0) {
                    // connect: action 0, tx, connection id 0x1122334455667788
                    inbox += ints(0, data.readInt(12)) + byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88.toByte())
                } else if (action == UdpTrackerProtocol.ACTION_SCRAPE) {
                    scrapeRequests++
                    val count = (data.size - 16) / 20
                    var reply = ints(UdpTrackerProtocol.ACTION_SCRAPE, tx)
                    for (i in 0 until count) {
                        val hash = data.copyOfRange(16 + 20 * i, 36 + 20 * i).toHex()
                        val s = known[hash] ?: SwarmStats(0, 0, 0)
                        reply += ints(s.seeders, s.completed, s.leechers)
                    }
                    inbox += reply
                }
            }

            override suspend fun receive(timeoutMs: Long): ByteArray? {
                if (inbox.isEmpty()) {
                    kotlinx.coroutines.delay(timeoutMs)
                    return null
                }
                return inbox.removeFirst()
            }
        })
    }

    private fun ints(vararg values: Int): ByteArray = ByteArray(4 * values.size).also { out ->
        values.forEachIndexed { i, v ->
            out[4 * i] = (v ushr 24).toByte(); out[4 * i + 1] = (v ushr 16).toByte()
            out[4 * i + 2] = (v ushr 8).toByte(); out[4 * i + 3] = v.toByte()
        }
    }

    private fun ByteArray.readInt(at: Int): Int =
        ((this[at].toInt() and 0xff) shl 24) or ((this[at + 1].toInt() and 0xff) shl 16) or
            ((this[at + 2].toInt() and 0xff) shl 8) or (this[at + 3].toInt() and 0xff)

    private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}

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
