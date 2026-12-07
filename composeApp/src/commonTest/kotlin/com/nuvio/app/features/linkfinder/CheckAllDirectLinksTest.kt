package com.nuvio.app.features.linkfinder

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CheckAllDirectLinksTest {

    private fun TestScope.finder(fetcher: FakeFetcher, prefs: LinkFinderPreferences): LinkFinder {
        val clock = { testScheduler.currentTime }
        return LinkFinder(HttpLinkVerifier(fetcher, clock), this, { prefs }, clock)
    }

    private fun link(n: Int, extra: String = "", host: String = "cdn.example.com") =
        http(name = "s$n", title = "Movie 2160p $extra".trim(), url = "https://$host/$n.mkv")

    @Test
    fun everyDirectLinkIsQuickCheckedAndTheBestAreSpeedTested() = runTest {
        val prefs = LinkFinderPreferences(verifyTopK = 2)
        val fetcher = FakeFetcher { fastResponse(it) }
        val lf = finder(fetcher, prefs)
        lf.submit(listOf(link(1), link(2, "IMAX"), link(3), link(4, "HDR10"), link(5), link(6)))
        advanceUntilIdle()

        val bytesByUrl = fetcher.requests.groupBy({ it.url }, { it.maxBytes })
        assertEquals(6, bytesByUrl.size)
        // best two (IMAX, HDR10): full 4K sample; the other four: quick 64 KB check only
        assertEquals(listOf(prefs.probeBytes4k), bytesByUrl["https://cdn.example.com/2.mkv"])
        assertEquals(listOf(prefs.probeBytes4k), bytesByUrl["https://cdn.example.com/4.mkv"])
        assertEquals(listOf(prefs.quickCheckBytes), bytesByUrl["https://cdn.example.com/1.mkv"])

        val health = lf.health.value
        assertTrue(health.getValue("https://cdn.example.com/2.mkv").speedTested)
        assertFalse(health.getValue("https://cdn.example.com/1.mkv").speedTested)
        assertNull(health.getValue("https://cdn.example.com/1.mkv").mbps)
        assertEquals(DirectCheckProgress(6, 6, 6, 0, 0, 0, 2), lf.directProgress())
    }

    @Test
    fun deadTopLinkLetsQuickCheckedLinkMoveUpAndGetSpeedTested() = runTest {
        val prefs = LinkFinderPreferences(verifyTopK = 1)
        val fetcher = FakeFetcher { req ->
            if (req.url.endsWith("/1.mkv")) ProbeResponse(statusCode = 404) else fastResponse(req)
        }
        val lf = finder(fetcher, prefs)
        lf.submit(listOf(link(1, "IMAX"), link(2)))
        advanceUntilIdle()

        val forLink2 = fetcher.requests.filter { it.url.endsWith("/2.mkv") }.map { it.maxBytes }
        assertEquals(listOf(prefs.quickCheckBytes, prefs.probeBytes4k), forLink2)
        assertTrue(lf.health.value.getValue("https://cdn.example.com/2.mkv").speedTested)
        assertEquals(listOf("s2"), lf.rankedNow().map { it.candidate.name })
    }

    @Test
    fun perHostLimitKeepsOneHostFromBeingFlooded() = runTest {
        val prefs = LinkFinderPreferences(verifyTopK = 6, maxParallelProbes = 6, maxPerHost = 1)
        val fetcher = FakeFetcher { delay(1_000); fastResponse(it) }
        val lf = finder(fetcher, prefs)
        lf.submit((1..6).map { n -> link(n, host = listOf("a.example.com", "b.example.com", "c.example.com")[n % 3]) })
        advanceUntilIdle()
        assertEquals(6, fetcher.requests.size)
        assertEquals(3, fetcher.maxActive) // one per host, three hosts
    }

    @Test
    fun busyHostIsRetriedThenSucceeds() = runTest {
        var calls = 0
        val fetcher = FakeFetcher { req ->
            calls++
            if (calls <= 2) ProbeResponse(statusCode = 429) else fastResponse(req)
        }
        val lf = finder(fetcher, LinkFinderPreferences())
        lf.submit(listOf(link(1)))
        advanceUntilIdle()
        assertEquals(3, fetcher.requests.size)
        assertEquals(LinkStatus.OK, lf.health.value["https://cdn.example.com/1.mkv"]?.status)
    }

    @Test
    fun busyHostGivesUpAfterRetries() = runTest {
        val fetcher = FakeFetcher { ProbeResponse(statusCode = 429) }
        val lf = finder(fetcher, LinkFinderPreferences())
        lf.submit(listOf(link(1)))
        advanceUntilIdle()
        assertEquals(3, fetcher.requests.size)
        val health = lf.health.value.getValue("https://cdn.example.com/1.mkv")
        assertTrue(HttpLinkVerifier.isBusy(health))
        assertTrue(lf.rankedNow().isEmpty())
    }

    @Test
    fun checksStopAtThePerTitleCap() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val lf = finder(fetcher, LinkFinderPreferences(verifyTopK = 2, maxChecksPerTitle = 5))
        lf.submit((1..20).map { link(it) })
        advanceUntilIdle()
        assertEquals(5, fetcher.requests.size)
    }

    @Test
    fun torrentsAreNeverProbed() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val lf = finder(fetcher, LinkFinderPreferences())
        lf.submit(listOf(torrent("Movie 2160p 👤 50"), link(1)))
        advanceUntilIdle()
        assertEquals(listOf("https://cdn.example.com/1.mkv"), fetcher.requests.map { it.url })
        assertEquals(1, lf.directProgress().total)
    }
}
