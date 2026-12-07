package com.nuvio.app.features.linkfinder

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TorrentSwarmTest {

    private val h1 = "1".repeat(40)
    private val h2 = "2".repeat(40)
    private val h3 = "3".repeat(40)
    private val opentrackr = "tracker.opentrackr.org"

    @Test
    fun protocolRoundTrip() {
        val connect = UdpTrackerProtocol.connectRequest(7)
        assertEquals(16, connect.size)
        assertEquals(0x00, connect[0].toInt()); assertEquals(0x80.toByte(), connect[7]) // 0x41727101980
        val hash = UdpTrackerProtocol.hexToBytes(h1)!!
        val scrape = UdpTrackerProtocol.scrapeRequest(0x1122334455667788L, 9, listOf(hash, hash))
        assertEquals(16 + 40, scrape.size)
        assertNull(UdpTrackerProtocol.parseConnectResponse(ByteArray(16), 7)) // wrong transaction id
        assertEquals("tracker.opentrackr.org" to 1337, UdpTrackerProtocol.parseUdpTracker("udp://tracker.opentrackr.org:1337/announce"))
        assertEquals("open.stealth.si" to 80, UdpTrackerProtocol.parseUdpTracker("tracker:udp://open.stealth.si:80/announce"))
        assertNull(UdpTrackerProtocol.parseUdpTracker("http://tracker.example.com/announce"))
        assertNull(UdpTrackerProtocol.hexToBytes("zz"))
    }

    @Test
    fun scraperKeepsTheBestAnswerAcrossTrackers() = runTest {
        val world = FakeTrackers(
            mapOf(
                opentrackr to mapOf(h1 to SwarmStats(40, 5, 100), h2 to SwarmStats(2, 1, 10)),
                "open.stealth.si" to mapOf(h1 to SwarmStats(55, 9, 80)),
            ),
        )
        val stats = TrackerScraper(world).scrape(listOf(h1, h2, h3), TrackerScraper.DEFAULT_TRACKERS)
        assertEquals(55, stats[h1]?.seeders)
        assertEquals(2, stats[h2]?.seeders)
        assertEquals(0, stats[h3]?.seeders) // trackers answered with zero
    }

    @Test
    fun manyTorrentsAreBatched() = runTest {
        val hashes = (1..150).map { it.toString(16).padStart(40, '0') }
        val world = FakeTrackers(mapOf(opentrackr to hashes.associateWith { SwarmStats(9, 0, 1) }))
        val stats = TrackerScraper(world).scrape(hashes, listOf("udp://tracker.opentrackr.org:1337/announce"))
        assertEquals(150, stats.size)
        assertEquals(3, world.scrapeRequests) // 70 + 70 + 10
    }

    private fun TestScope.finder(world: FakeTrackers, prefs: LinkFinderPreferences = LinkFinderPreferences()): LinkFinder {
        val clock = { testScheduler.currentTime }
        return LinkFinder(
            HttpLinkVerifier(FakeFetcher { fastResponse(it) }, clock), this, { prefs }, clock,
            swarmScraper = TrackerScraper(world),
        )
    }

    @Test
    fun liveSeedsReplaceListedSeedsInTheRanking() = runTest {
        // Addon says torrent 1 has 500 seeds and torrent 2 has 20; the trackers say 3 and 60 right now.
        val world = FakeTrackers(mapOf(opentrackr to mapOf(h1 to SwarmStats(3, 0, 1), h2 to SwarmStats(60, 0, 9))))
        val lf = finder(world)
        lf.startSession()
        lf.submit(listOf(torrent("Movie 2160p 👤 500", hash = h1), torrent("Movie 2160p 👤 20", hash = h2)))
        advanceUntilIdle()

        val health = lf.health.value
        assertEquals(LinkStatus.SLOW, health.getValue("btih:$h1:0").status) // 3 < 12 needed for 4K → weak
        assertEquals(60, health.getValue("btih:$h2:0").seeders)
        assertEquals(listOf(h2, h1), lf.rankedNow().map { it.candidate.infoHash })
        assertEquals(TorrentCheckProgress(2, 2, 1, 1, 0, 0), lf.torrentProgress())
    }

    @Test
    fun noTrackerAnswerKeepsListedSeeds() = runTest {
        val lf = finder(FakeTrackers(emptyMap()))
        lf.startSession()
        lf.submit(listOf(torrent("Movie 2160p 👤 500", hash = h1)))
        advanceUntilIdle()
        val h = lf.health.value.getValue("btih:$h1:0")
        assertEquals(LinkStatus.UNCHECKED, h.status)
        assertEquals(LinkFinder.NO_TRACKER_ANSWER, h.reason)
        assertEquals(1, lf.rankedNow().size)
        assertEquals(1, lf.torrentProgress().noAnswer)
    }

    @Test
    fun torrentsAreAskedOncePerSession() = runTest {
        val world = FakeTrackers(mapOf(opentrackr to mapOf(h1 to SwarmStats(30, 0, 1))))
        val lf = finder(world)
        lf.startSession()
        lf.submit(listOf(torrent("Movie 2160p", hash = h1)))
        advanceUntilIdle()
        lf.submit(listOf(http(title = "Movie 2160p")))
        advanceUntilIdle()
        assertEquals(1, world.scrapeRequests)
        assertTrue(world.opened.containsAll(listOf(opentrackr, "open.stealth.si")))
    }

    @Test
    fun cacheRoundTripKeepsSeeders() {
        val prefs = LinkFinderPreferences()
        var payload: String? = null
        val cache = BestLinksCache({ payload }, { payload = it }, { 0L })
        val t = torrent("Movie 2160p", hash = h1)
        cache.put(
            "movie:tt1",
            listOf(PreferenceRanker.evaluate(t, ReleaseParser.parse(t), LinkHealth(LinkStatus.OK, seeders = 44, leechers = 7), prefs)),
            prefs,
        )
        val restored = BestLinksCache({ payload }, { payload = it }, { 1L }).get("movie:tt1").getValue("btih:$h1:0")
        assertEquals(44, restored.seeders)
        assertEquals(7, restored.leechers)
    }
}
