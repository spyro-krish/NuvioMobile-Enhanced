package com.nuvio.app.features.linkfinder

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpLinkVerifierTest {

    private val prefs = LinkFinderPreferences()
    private val uhd = ReleaseInfo(resolution = LfResolution.UHD2160)
    private val fhd = ReleaseInfo(resolution = LfResolution.FHD1080)

    private fun verifier(handler: suspend (ProbeRequest) -> ProbeResponse) =
        HttpLinkVerifier(FakeFetcher(handler), clock = { 0L })

    @Test
    fun fastLinkIsOkWithMeasuredSpeed() = runTest {
        val health = verifier { fastResponse(it, mbps = 80.0) }.verify(http(), uhd, prefs)
        assertEquals(LinkStatus.OK, health.status)
        val mbps = assertNotNull(health.mbps)
        assertTrue(mbps in 79.0..81.0, "mbps=$mbps")
        assertEquals(ContentKind.MATROSKA, health.contentKind)
    }

    @Test
    fun throttledLinkIsSlowNotFast() = runTest {
        // The old JS plugin labelled a ~2 Mbps link "~120 Mbps" because it measured latency, not bytes.
        val health = verifier { fastResponse(it, mbps = 2.0) }.verify(http(), uhd, prefs)
        assertEquals(LinkStatus.SLOW, health.status)
        assertTrue(health.mbps!! < 3.0)
    }

    @Test
    fun deadLink() = runTest {
        val health = verifier { ProbeResponse(statusCode = 404) }.verify(http(), uhd, prefs)
        assertEquals(LinkStatus.DEAD, health.status)
        assertEquals("HTTP 404", health.reason)
    }

    @Test
    fun landingPageIsNotVideo() = runTest {
        val health = verifier {
            ProbeResponse(statusCode = 200, contentType = "text/html", head = ascii("<html>pick a server</html>"), bytesRead = 26)
        }.verify(http(), uhd, prefs)
        assertEquals(LinkStatus.NOT_VIDEO, health.status)
    }

    @Test
    fun zipServedAsOctetStreamIsCaughtBySniffing() = runTest {
        val health = verifier {
            ProbeResponse(
                statusCode = 206,
                contentType = "application/octet-stream",
                totalSizeBytes = 40 * GIB,
                head = byteArrayOf(0x50, 0x4B, 0x03, 0x04),
                bytesRead = it.maxBytes,
                transferMs = 300,
            )
        }.verify(http(), uhd, prefs)
        assertEquals(LinkStatus.NOT_VIDEO, health.status)
        assertEquals(ContentKind.ZIP, health.contentKind)
    }

    @Test
    fun serverIgnoringRangeStillMeasured() = runTest {
        // 200 instead of 206: the fetcher stops at maxBytes anyway.
        val health = verifier { fastResponse(it, mbps = 60.0).let { r ->
            ProbeResponse(200, r.contentType, 58 * GIB, r.head, r.bytesRead, r.ttfbMs, r.transferMs)
        } }.verify(http(), uhd, prefs)
        assertEquals(LinkStatus.OK, health.status)
    }

    @Test
    fun tinyFileIsNotAMovie() = runTest {
        val health = verifier {
            ProbeResponse(206, "video/mp4", totalSizeBytes = 3 * MIB, head = mkvHead(), bytesRead = 3 * MIB, transferMs = 100)
        }.verify(http(), uhd, prefs)
        assertEquals(LinkStatus.NOT_VIDEO, health.status)
    }

    @Test
    fun hlsPlaylistIsOkWithoutSpeed() = runTest {
        val health = verifier {
            ProbeResponse(200, "application/vnd.apple.mpegurl", head = ascii("#EXTM3U\n"), bytesRead = 900, transferMs = 5)
        }.verify(http(), fhd, prefs)
        assertEquals(LinkStatus.OK, health.status)
        assertEquals(ContentKind.HLS, health.contentKind)
        assertNull(health.mbps)
    }

    @Test
    fun slowFirstByteTimesOut() = runTest {
        val health = verifier { delay(20_000); fastResponse(it) }.verify(http(), uhd, prefs.copy(perLinkTimeoutMs = 6_000))
        assertEquals(LinkStatus.TIMEOUT, health.status)
    }

    @Test
    fun transportErrorIsDead() = runTest {
        val health = verifier { throw IllegalStateException("connection reset") }.verify(http(), uhd, prefs)
        assertEquals(LinkStatus.DEAD, health.status)
        assertEquals("connection reset", health.reason)
    }

    @Test
    fun partialTransferBeforeErrorStillCounts() = runTest {
        val health = verifier {
            ProbeResponse(206, "video/x-matroska", 30 * GIB, mkvHead(), bytesRead = 2 * MIB, ttfbMs = 90, transferMs = 400, error = "reset")
        }.verify(http(), uhd, prefs)
        assertEquals(LinkStatus.OK, health.status)
        assertNotNull(health.mbps)
    }

    @Test
    fun bigRemuxNeedsMoreThanTheFixedMinimum() = runTest {
        // 60 GiB over 2 h 20 min ≈ 61 Mbps average → needs ≈ 70 Mbps with headroom. 40 Mbps beats the fixed
        // 25 Mbps 4K floor but would buffer, so it is SLOW.
        val v = verifier { fastResponse(it, mbps = 40.0, total = 60 * GIB) }
        val health = v.verify(http(), uhd, prefs, runtimeSec = 140 * 60)
        assertEquals(LinkStatus.SLOW, health.status)
        val needed = assertNotNull(health.neededMbps)
        assertTrue(needed in 65.0..75.0, "needed=$needed")
        assertTrue(health.reason!!.startsWith("Needs "))
    }

    @Test
    fun smallEncodeOnlyNeedsTheFloor() = runTest {
        val health = verifier { fastResponse(it, mbps = 40.0, total = 15 * GIB) }.verify(http(), uhd, prefs, runtimeSec = 140 * 60)
        assertEquals(LinkStatus.OK, health.status)
        assertEquals(prefs.minMbps4k, health.neededMbps)
    }

    @Test
    fun speedTestIsTimeBoxed() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        HttpLinkVerifier(fetcher, clock = { 0L }).verify(http(), uhd, prefs)
        assertEquals(prefs.speedTestWindowMs, fetcher.requests.single().sampleWindowMs)
        HttpLinkVerifier(fetcher, clock = { 0L }).verify(http(), uhd, prefs, quick = true)
        assertEquals(0L, fetcher.requests.last().sampleWindowMs)
    }

    @Test
    fun quickCheckReadsSmallSampleAndClaimsNoSpeed() = runTest {
        val fetcher = FakeFetcher { fastResponse(it, mbps = 2.0) }
        val health = HttpLinkVerifier(fetcher, clock = { 0L }).verify(http(), uhd, prefs, quick = true)
        assertEquals(prefs.quickCheckBytes, fetcher.requests.single().maxBytes)
        assertEquals(LinkStatus.OK, health.status) // even a slow link is just "alive" after a quick check
        assertNull(health.mbps)
        assertEquals(false, health.speedTested)
    }

    @Test
    fun quickCheckStillCatchesBrokenLinks() = runTest {
        val v = verifier { ProbeResponse(200, "text/html", head = ascii("<html>expired</html>"), bytesRead = 20) }
        assertEquals(LinkStatus.NOT_VIDEO, v.verify(http(), uhd, prefs, quick = true).status)
    }

    @Test
    fun busyHostIsReportedAsBusy() = runTest {
        val health = verifier { ProbeResponse(statusCode = 429) }.verify(http(), uhd, prefs)
        assertTrue(HttpLinkVerifier.isBusy(health))
    }

    @Test
    fun fullTestIsMarkedSpeedTested() = runTest {
        assertTrue(verifier { fastResponse(it) }.verify(http(), uhd, prefs).speedTested)
    }

    @Test
    fun sampleSizeDependsOnResolution() = runTest {
        val fetcher = FakeFetcher { fastResponse(it) }
        val v = HttpLinkVerifier(fetcher, clock = { 0L })
        v.verify(http(), uhd, prefs)
        v.verify(http(), fhd, prefs)
        assertEquals(listOf(prefs.probeBytes4k, prefs.probeBytes1080), fetcher.requests.map { it.maxBytes })
    }
}
