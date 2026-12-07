package com.nuvio.app.features.linkfinder

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LinkFinderTest {

    private fun TestScope.finder(
        fetcher: FakeFetcher,
        prefs: LinkFinderPreferences = LinkFinderPreferences(),
        allowed: () -> Boolean = { true },
    ): LinkFinder {
        val clock = { testScheduler.currentTime }
        return LinkFinder(
            verifier = HttpLinkVerifier(fetcher, clock),
            scope = this, // foreground: advanceUntilIdle() drives probes and runTest waits for them
            preferences = { prefs },
            clock = clock,
            probingAllowed = allowed,
        )
    }

    private fun fourK(n: Int, extra: String = "") =
        http(name = "s$n", title = "Movie 2160p $extra".trim(), url = "https://cdn.example.com/$n.mkv")

    @Test
    fun verifiesOnlyTheBestK() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val lf = finder(fetcher, LinkFinderPreferences(verifyTopK = 2, checkAllDirectLinks = false))
        lf.submit(listOf(fourK(1), fourK(2, "IMAX"), fourK(3), fourK(4, "HDR10"), fourK(5)))
        advanceUntilIdle()
        assertEquals(
            setOf("https://cdn.example.com/2.mkv", "https://cdn.example.com/4.mkv"),
            fetcher.requests.map { it.url }.toSet(),
        )
    }

    @Test
    fun respectsParallelProbeLimit() = runTest {
        val fetcher = FakeFetcher { delay(1_000); fastResponse(it) }
        val lf = finder(fetcher, LinkFinderPreferences(verifyTopK = 6, maxParallelProbes = 2))
        lf.submit((1..6).map { fourK(it) })
        advanceUntilIdle()
        assertEquals(6, fetcher.requests.size)
        assertEquals(2, fetcher.maxActive)
    }

    @Test
    fun deadLinkLetsNextBestGetChecked() = runTest {
        val fetcher = FakeFetcher { req ->
            if (req.url.endsWith("/1.mkv")) ProbeResponse(statusCode = 404) else fastResponse(req)
        }
        val lf = finder(fetcher, LinkFinderPreferences(verifyTopK = 1, checkAllDirectLinks = false))
        lf.submit(listOf(fourK(1, "IMAX"), fourK(2)))
        advanceUntilIdle()
        assertEquals(listOf("https://cdn.example.com/1.mkv", "https://cdn.example.com/2.mkv"), fetcher.requests.map { it.url })
        assertEquals(listOf("s2"), lf.rankedNow().map { it.candidate.name })
    }

    @Test
    fun resultsAreCachedAcrossSessions() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val lf = finder(fetcher)
        lf.submit(listOf(fourK(1)))
        advanceUntilIdle()
        lf.startSession()
        lf.submit(listOf(fourK(1)))
        advanceUntilIdle()
        assertEquals(1, fetcher.requests.size)
        assertEquals(LinkStatus.OK, lf.health.value["https://cdn.example.com/1.mkv"]?.status)
    }

    @Test
    fun staleProbeCannotWriteIntoNewTitle() = runTest {
        val fetcher = FakeFetcher { delay(5_000); fastResponse(it) }
        val lf = finder(fetcher)
        lf.submit(listOf(fourK(1)))
        advanceTimeBy(100)
        lf.startSession()
        advanceUntilIdle()
        assertTrue(lf.health.value.isEmpty())
        assertTrue(lf.candidates.value.isEmpty())
    }

    @Test
    fun noProbesAfterBudget() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val lf = finder(fetcher, LinkFinderPreferences(totalBudgetMs = 1_000))
        advanceTimeBy(2_000)
        lf.submit(listOf(fourK(1)))
        advanceUntilIdle()
        assertTrue(fetcher.requests.isEmpty())
    }

    @Test
    fun rankOnlyModeNeverProbes() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val lf = finder(fetcher, LinkFinderPreferences(mode = LinkFinderMode.RANK_ONLY))
        lf.submit(listOf(fourK(1), fourK(2)))
        advanceUntilIdle()
        assertTrue(fetcher.requests.isEmpty())
        assertEquals(2, lf.rankedNow().size)
    }

    @Test
    fun probeNotAllowedCandidatesAreSkipped() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val lf = finder(fetcher)
        lf.submit(listOf(http(name = "resolve", title = "Movie 2160p", url = "https://addon.example.com/resolve/rd/x", probeAllowed = false)))
        advanceUntilIdle()
        assertTrue(fetcher.requests.isEmpty())
    }

    @Test
    fun wifiGateBlocksProbing() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val lf = finder(fetcher, allowed = { false })
        lf.submit(listOf(fourK(1)))
        advanceUntilIdle()
        assertTrue(fetcher.requests.isEmpty())
    }

    @Test
    fun awaitSettledWaitsForRunningProbes() = runTest {
        val fetcher = FakeFetcher { delay(2_000); fastResponse(it) }
        val lf = finder(fetcher)
        lf.submit(listOf(fourK(1), fourK(2)))
        assertTrue(lf.awaitSettled(timeoutMs = 10_000))
        assertEquals(2, lf.health.value.values.count { it.status == LinkStatus.OK })
    }

    @Test
    fun awaitSettledTimesOut() = runTest {
        val fetcher = FakeFetcher { delay(60_000); fastResponse(it) }
        val lf = finder(fetcher, LinkFinderPreferences(perLinkTimeoutMs = 120_000))
        lf.submit(listOf(fourK(1)))
        assertFalse(lf.awaitSettled(timeoutMs = 1_000))
    }

    @Test
    fun duplicateCandidatesAreIgnored() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val lf = finder(fetcher)
        lf.submit(listOf(fourK(1)))
        lf.submit(listOf(fourK(1), fourK(2)))
        advanceUntilIdle()
        assertEquals(2, lf.candidates.value.size)
        assertEquals(2, fetcher.requests.size)
    }
}
