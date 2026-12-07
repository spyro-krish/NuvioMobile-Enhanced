package com.nuvio.app.features.linkfinder

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BestLinksCacheTest {

    private val prefs = LinkFinderPreferences()
    private val hour = 60L * 60L * 1000L

    private class FakeStore {
        var payload: String? = null
        var writes = 0
    }

    private fun cache(store: FakeStore, now: () -> Long) = BestLinksCache(
        loadPayload = { store.payload },
        savePayload = { store.payload = it; store.writes++ },
        nowEpochMs = now,
    )

    private fun evaluated(c: LinkCandidate, h: LinkHealth) =
        PreferenceRanker.evaluate(c, ReleaseParser.parse(c), h, prefs)

    private fun fourK(n: Int, extra: String = "") =
        http(name = "s$n", title = "Movie 2160p $extra".trim(), url = "https://cdn.example.com/$n.mkv")

    @Test
    fun savesBestTenPlusFailedAndSkipsUncheckedAndTorrents() {
        val store = FakeStore()
        val c = cache(store) { 1_000L }
        val links = (1..14).map { evaluated(fourK(it), LinkHealth(LinkStatus.OK, mbps = 10.0 + it)) } +
            evaluated(fourK(20), LinkHealth(LinkStatus.DEAD, reason = "HTTP 404")) +
            evaluated(fourK(21), LinkHealth.Unchecked) +
            evaluated(torrent("Movie 2160p 👤 90"), LinkHealth.Unchecked)
        assertTrue(c.put("movie:tt1", links, prefs))

        val restored = cache(store) { 2_000L }.get("movie:tt1")
        assertEquals(11, restored.size)
        // the 10 fastest OK links (ranked by speed as all else is equal) + the dead one
        assertTrue("https://cdn.example.com/14.mkv" in restored)
        assertFalse("https://cdn.example.com/1.mkv" in restored)
        assertEquals(LinkStatus.DEAD, restored["https://cdn.example.com/20.mkv"]?.status)
        assertFalse("https://cdn.example.com/21.mkv" in restored)
    }

    @Test
    fun roundTripKeepsMeasurements() {
        val store = FakeStore()
        cache(store) { 0L }.put(
            "movie:tt1",
            listOf(evaluated(fourK(1, "IMAX"), LinkHealth(LinkStatus.OK, mbps = 48.3, ttfbMs = 120, contentKind = ContentKind.MATROSKA, totalSizeBytes = 30 * GIB, speedTested = true))),
            prefs,
        )
        val health = cache(store) { 1L }.get("movie:tt1").getValue("https://cdn.example.com/1.mkv")
        assertEquals(LinkStatus.OK, health.status)
        assertEquals(48.3, health.mbps)
        assertEquals(120L, health.ttfbMs)
        assertEquals(ContentKind.MATROSKA, health.contentKind)
        assertEquals(30 * GIB, health.totalSizeBytes)
        assertTrue(health.speedTested)
    }

    @Test
    fun expiresAfterTtl() {
        val store = FakeStore()
        var now = 0L
        val c = cache(store) { now }
        c.put("movie:tt1", listOf(evaluated(fourK(1), LinkHealth(LinkStatus.OK, mbps = 50.0))), prefs)
        now = 5 * hour
        assertEquals(1, c.get("movie:tt1").size)
        now = 7 * hour
        assertTrue(c.get("movie:tt1").isEmpty())
    }

    @Test
    fun keepsMostRecentTitlesOnly() {
        val store = FakeStore()
        var now = 0L
        val c = BestLinksCache({ store.payload }, { store.payload = it }, { now }, maxTitles = 3)
        for (i in 1..5) {
            now = i * 1_000L
            c.put("movie:tt$i", listOf(evaluated(fourK(i), LinkHealth(LinkStatus.OK, mbps = 50.0))), prefs)
        }
        val titles = BestLinksCacheCodec.decode(store.payload).keys.toList()
        assertEquals(listOf("movie:tt5", "movie:tt4", "movie:tt3"), titles)
    }

    @Test
    fun unchangedResultsAreNotRewritten() {
        val store = FakeStore()
        val c = cache(store) { 0L }
        val links = listOf(evaluated(fourK(1), LinkHealth(LinkStatus.OK, mbps = 50.0, checkedAtMs = 5)))
        assertTrue(c.put("movie:tt1", links, prefs))
        assertFalse(c.put("movie:tt1", links.map { it.copy(health = it.health.copy(checkedAtMs = 99)) }, prefs))
        assertEquals(1, store.writes)
    }

    @Test
    fun brokenPayloadIsIgnored() {
        assertTrue(BestLinksCacheCodec.decode("{not json").isEmpty())
        assertTrue(BestLinksCacheCodec.decode("""{"titles":[{"t":"x"},{"t":"y","at":1,"links":[{"k":"u","s":"NOPE"}]}]}""").isEmpty())
    }

    @Test
    fun primedResultsAreShownAndNotProbedAgain() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val clock = { testScheduler.currentTime }
        val finder = LinkFinder(HttpLinkVerifier(fetcher, clock), this, { prefs }, clock)
        finder.startSession()
        finder.prime(
            mapOf(
                "https://cdn.example.com/1.mkv" to LinkHealth(LinkStatus.OK, mbps = 95.0, speedTested = true),
                "https://cdn.example.com/2.mkv" to LinkHealth(LinkStatus.DEAD, reason = "HTTP 404"),
            ),
        )
        finder.submit(listOf(fourK(1), fourK(2), fourK(3)))
        advanceUntilIdle()

        // Only the unknown link is probed (fake server: 80 Mbps); the restored 95 Mbps link ranks first,
        // the restored dead link stays hidden.
        assertEquals(listOf("https://cdn.example.com/3.mkv"), fetcher.requests.map { it.url })
        assertEquals(95.0, finder.health.value["https://cdn.example.com/1.mkv"]?.mbps)
        assertEquals(listOf("s1", "s3"), finder.rankedNow().map { it.candidate.name })
        assertEquals(2, finder.primedCount)
    }

    @Test
    fun primeIsClearedByNextTitle() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val clock = { testScheduler.currentTime }
        val finder = LinkFinder(HttpLinkVerifier(fetcher, clock), this, { prefs }, clock)
        finder.startSession()
        finder.prime(mapOf("https://cdn.example.com/1.mkv" to LinkHealth(LinkStatus.OK, mbps = 77.0)))
        finder.startSession()
        finder.submit(listOf(fourK(1)))
        advanceUntilIdle()
        assertEquals(1, fetcher.requests.size)
    }
}
