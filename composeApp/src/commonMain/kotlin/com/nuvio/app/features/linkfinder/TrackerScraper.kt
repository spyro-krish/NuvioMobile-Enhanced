package com.nuvio.app.features.linkfinder

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.random.Random

/** Live swarm numbers for one torrent. */
data class SwarmStats(val seeders: Int, val leechers: Int, val completed: Int)

/** One UDP "connection" to a host (a socket bound to it). */
interface UdpLink {
    suspend fun send(data: ByteArray)

    /** Next datagram from the host, or null after [timeoutMs]. */
    suspend fun receive(timeoutMs: Long): ByteArray?
}

/** Platform hook: opens a UDP socket to [host]:[port], runs [block], closes it. */
interface UdpTransport {
    suspend fun <T> open(host: String, port: Int, block: suspend (UdpLink) -> T): T
}

/**
 * BitTorrent UDP tracker protocol (BEP 15), the same check the old nuvio-smart-aggregator did in prober.js:
 * connect → scrape → live seeders / leechers. Pure encode/decode, so it is unit-tested without a network.
 */
object UdpTrackerProtocol {
    private const val PROTOCOL_ID = 0x41727101980L
    const val ACTION_CONNECT = 0
    const val ACTION_SCRAPE = 2
    const val ACTION_ERROR = 3

    /** BEP 15 allows about 74 info hashes per scrape; stay safely below. */
    const val MAX_HASHES_PER_SCRAPE = 70

    fun connectRequest(transactionId: Int): ByteArray = ByteArray(16).also {
        it.putLong(0, PROTOCOL_ID)
        it.putInt(8, ACTION_CONNECT)
        it.putInt(12, transactionId)
    }

    /** The connection id, or null when [response] is not the answer to [transactionId]. */
    fun parseConnectResponse(response: ByteArray, transactionId: Int): Long? {
        if (response.size < 16) return null
        if (response.getInt(0) != ACTION_CONNECT || response.getInt(4) != transactionId) return null
        return response.getLong(8)
    }

    fun scrapeRequest(connectionId: Long, transactionId: Int, infoHashes: List<ByteArray>): ByteArray {
        require(infoHashes.size in 1..MAX_HASHES_PER_SCRAPE)
        val out = ByteArray(16 + 20 * infoHashes.size)
        out.putLong(0, connectionId)
        out.putInt(8, ACTION_SCRAPE)
        out.putInt(12, transactionId)
        infoHashes.forEachIndexed { index, hash ->
            require(hash.size == 20)
            hash.copyInto(out, 16 + 20 * index)
        }
        return out
    }

    /** Stats per requested hash, in request order; null when [response] is not the answer to [transactionId]. */
    fun parseScrapeResponse(response: ByteArray, transactionId: Int, count: Int): List<SwarmStats>? {
        if (response.size < 8) return null
        if (response.getInt(0) != ACTION_SCRAPE || response.getInt(4) != transactionId) return null
        if (response.size < 8 + 12 * count) return null
        return (0 until count).map { i ->
            val at = 8 + 12 * i
            SwarmStats(
                seeders = response.getInt(at).coerceAtLeast(0),
                completed = response.getInt(at + 4).coerceAtLeast(0),
                leechers = response.getInt(at + 8).coerceAtLeast(0),
            )
        }
    }

    /** "udp://tracker.opentrackr.org:1337/announce" → ("tracker.opentrackr.org", 1337); null for non-UDP. */
    fun parseUdpTracker(url: String): Pair<String, Int>? {
        val trimmed = url.trim().removePrefix("tracker:")
        if (!trimmed.startsWith("udp://", ignoreCase = true)) return null
        val authority = trimmed.substring(6).substringBefore('/').substringBefore('?')
        val host = authority.substringBeforeLast(':', authority).trim().lowercase()
        val port = authority.substringAfterLast(':', "").toIntOrNull() ?: 80
        if (host.isEmpty() || port !in 1..65535) return null
        return host to port
    }

    /** 40 hex chars → 20 bytes; null for anything else (v2 / malformed hashes). */
    fun hexToBytes(hex: String): ByteArray? {
        val h = hex.trim().lowercase()
        if (h.length != 40 || !h.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return ByteArray(20) { i -> ((h[2 * i].digitToInt(16) shl 4) or h[2 * i + 1].digitToInt(16)).toByte() }
    }

    private fun ByteArray.putInt(at: Int, value: Int) {
        this[at] = (value ushr 24).toByte(); this[at + 1] = (value ushr 16).toByte()
        this[at + 2] = (value ushr 8).toByte(); this[at + 3] = value.toByte()
    }

    private fun ByteArray.putLong(at: Int, value: Long) {
        putInt(at, (value ushr 32).toInt()); putInt(at + 4, value.toInt())
    }

    private fun ByteArray.getInt(at: Int): Int =
        ((this[at].toInt() and 0xff) shl 24) or ((this[at + 1].toInt() and 0xff) shl 16) or
            ((this[at + 2].toInt() and 0xff) shl 8) or (this[at + 3].toInt() and 0xff)

    private fun ByteArray.getLong(at: Int): Long =
        (getInt(at).toLong() shl 32) or (getInt(at + 4).toLong() and 0xffffffffL)
}

/**
 * Asks several UDP trackers at once for the live swarm of many torrents (batched, up to 70 per request) and keeps
 * the highest seeder count each tracker reported — like prober.js, but batched and parallel.
 */
class TrackerScraper(
    private val transport: UdpTransport,
    private val random: Random = Random.Default,
) {
    /**
     * Returns hash (lowercase hex) → best stats across [trackers]. A hash missing from the result means no
     * tracker answered for it. [timeoutMs] applies to each tracker request (connect, then each scrape).
     */
    suspend fun scrape(
        infoHashes: Collection<String>,
        trackers: List<String>,
        timeoutMs: Long = 2_500L,
    ): Map<String, SwarmStats> {
        val hashes = infoHashes.map { it.trim().lowercase() }.distinct().filter { UdpTrackerProtocol.hexToBytes(it) != null }
        val endpoints = trackers.mapNotNull(UdpTrackerProtocol::parseUdpTracker).distinct()
        if (hashes.isEmpty() || endpoints.isEmpty()) return emptyMap()

        val perTracker = coroutineScope {
            endpoints.map { (host, port) -> async { scrapeOne(host, port, hashes, timeoutMs) } }.awaitAll()
        }
        val best = HashMap<String, SwarmStats>()
        for (result in perTracker) {
            result.forEach { (hash, stats) ->
                val current = best[hash]
                if (current == null || stats.seeders > current.seeders) best[hash] = stats
            }
        }
        return best
    }

    private suspend fun scrapeOne(host: String, port: Int, hashes: List<String>, timeoutMs: Long): Map<String, SwarmStats> =
        try {
            transport.open(host, port) { link ->
                val connectionId = connect(link, timeoutMs) ?: return@open emptyMap()
                val out = HashMap<String, SwarmStats>()
                for (chunk in hashes.chunked(UdpTrackerProtocol.MAX_HASHES_PER_SCRAPE)) {
                    val tx = random.nextInt()
                    val request = UdpTrackerProtocol.scrapeRequest(
                        connectionId, tx, chunk.map { UdpTrackerProtocol.hexToBytes(it)!! },
                    )
                    val stats = exchange(link, request, timeoutMs) { UdpTrackerProtocol.parseScrapeResponse(it, tx, chunk.size) }
                        ?: break
                    chunk.forEachIndexed { i, hash -> out[hash] = stats[i] }
                }
                out
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            emptyMap() // DNS failure, unreachable host, ICMP port unreachable…
        }

    private suspend fun connect(link: UdpLink, timeoutMs: Long): Long? {
        val tx = random.nextInt()
        return exchange(link, UdpTrackerProtocol.connectRequest(tx), timeoutMs) {
            UdpTrackerProtocol.parseConnectResponse(it, tx)
        }
    }

    /** Sends [request] (once more if nothing came back) and returns the first reply [parse] accepts. */
    private suspend fun <T> exchange(link: UdpLink, request: ByteArray, timeoutMs: Long, parse: (ByteArray) -> T?): T? {
        repeat(2) {
            link.send(request)
            val deadline = timeoutMs / 2
            var waited = 0L
            while (waited < deadline) {
                val step = minOf(500L, deadline - waited)
                val reply = link.receive(step)
                waited += step
                if (reply != null) parse(reply)?.let { return it }
            }
        }
        return null
    }

    companion object {
        /** Big public trackers that answer scrapes (the same list the old aggregator used). */
        val DEFAULT_TRACKERS = listOf(
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://exodus.desync.com:6969/announce",
        )
    }
}
