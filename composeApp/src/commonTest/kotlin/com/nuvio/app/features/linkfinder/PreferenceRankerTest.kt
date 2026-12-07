package com.nuvio.app.features.linkfinder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PreferenceRankerTest {

    private val prefs = LinkFinderPreferences()

    private fun ranked(
        vararg items: Pair<LinkCandidate, LinkHealth>,
        p: LinkFinderPreferences = prefs,
    ): List<String> = PreferenceRanker.rank(
        items.map { (c, h) -> PreferenceRanker.evaluate(c, ReleaseParser.parse(c), h, p) },
        p,
    ).map { it.candidate.name }

    private fun ok(mbps: Double? = null) = LinkHealth(LinkStatus.OK, mbps = mbps)
    private val slow = LinkHealth(LinkStatus.SLOW, mbps = 4.0)
    private val unchecked = LinkHealth.Unchecked

    @Test
    fun fourKAlwaysBeatsBestPossible1080p() {
        val order = ranked(
            http(name = "1080-everything", title = "Movie 1080p IMAX HDR10+ DV Tamil English Atmos", url = "https://a/1") to ok(400.0),
            http(name = "4k-plain-slow", title = "Movie 2160p", url = "https://a/2") to slow,
        )
        assertEquals(listOf("4k-plain-slow", "1080-everything"), order)
    }

    @Test
    fun preferenceOrderImaxHdrDvAudioSize() {
        val order = ranked(
            http(name = "plain", title = "Movie 2160p 80 GB", url = "https://a/1") to unchecked,
            http(name = "size", title = "Movie 2160p 30 GB", url = "https://a/2") to unchecked,
            http(name = "audio", title = "Movie 2160p Tamil English 80 GB", url = "https://a/3") to unchecked,
            http(name = "dv", title = "Movie 2160p DV 80 GB", url = "https://a/4") to unchecked,
            http(name = "hdr", title = "Movie 2160p HDR10 80 GB", url = "https://a/5") to unchecked,
            http(name = "imax", title = "Movie 2160p IMAX 80 GB", url = "https://a/6") to unchecked,
        )
        assertEquals(listOf("imax", "hdr", "dv", "audio", "size", "plain"), order)
    }

    @Test
    fun slowLinkDemotedBelowHealthyInSameTier() {
        val order = ranked(
            http(name = "imax-slow", title = "Movie 2160p IMAX", url = "https://a/1") to slow,
            http(name = "plain-ok", title = "Movie 2160p", url = "https://a/2") to ok(50.0),
        )
        assertEquals(listOf("plain-ok", "imax-slow"), order)
    }

    @Test
    fun fasterVerifiedFirstThenUnverified() {
        val order = ranked(
            http(name = "unverified", title = "Movie 2160p", url = "https://a/1") to unchecked,
            http(name = "40", title = "Movie 2160p", url = "https://a/2") to ok(40.0),
            http(name = "90", title = "Movie 2160p", url = "https://a/3") to ok(90.0),
        )
        assertEquals(listOf("90", "40", "unverified"), order)
    }

    @Test
    fun rejections() {
        fun reason(c: LinkCandidate, h: LinkHealth = unchecked, p: LinkFinderPreferences = prefs) =
            PreferenceRanker.evaluate(c, ReleaseParser.parse(c), h, p).rejectReason

        assertEquals(RejectReason.LOW_RESOLUTION, reason(http(title = "Movie 720p")))
        assertEquals(RejectReason.LOW_QUALITY_SOURCE, reason(http(title = "Movie 2160p HDCAM")))
        assertEquals(RejectReason.ARCHIVE, reason(http(title = "Movie 2160p", url = "https://a/p.zip")))
        assertEquals(RejectReason.DEAD, reason(http(title = "Movie 2160p"), LinkHealth(LinkStatus.DEAD)))
        assertEquals(RejectReason.NOT_VIDEO, reason(http(title = "Movie 2160p"), LinkHealth(LinkStatus.NOT_VIDEO)))
        assertEquals(RejectReason.TIMEOUT, reason(http(title = "Movie 2160p"), LinkHealth(LinkStatus.TIMEOUT)))
        assertEquals(
            RejectReason.TORRENTS_DISABLED,
            reason(torrent("Movie 2160p 👤 90"), p = prefs.copy(includeTorrents = false)),
        )
        assertNull(reason(http(title = "Movie 2024")))
        assertEquals(
            RejectReason.UNKNOWN_RESOLUTION,
            reason(http(title = "Movie 2024"), p = prefs.copy(dropUnknownResolution = true)),
        )
    }

    @Test
    fun unknownResolutionRanksBelow1080p() {
        val order = ranked(
            http(name = "unknown", title = "Movie 2024 IMAX", url = "https://a/1") to ok(90.0),
            http(name = "1080", title = "Movie 1080p", url = "https://a/2") to unchecked,
        )
        assertEquals(listOf("1080", "unknown"), order)
    }

    @Test
    fun torrentsCompeteBySeeds() {
        val order = ranked(
            torrent("Movie 2160p DV 👤 3", hash = "1".repeat(40)).copy(name = "weak-torrent-dv") to unchecked,
            http(name = "http-plain", title = "Movie 2160p", url = "https://a/1") to ok(40.0),
            torrent("Movie 2160p 👤 80", hash = "2".repeat(40)).copy(name = "healthy-torrent") to unchecked,
        )
        // weak torrent is demoted below both, despite DV; healthy torrent ties http on features, http wins on speed.
        assertEquals(listOf("http-plain", "healthy-torrent", "weak-torrent-dv"), order)
    }

    @Test
    fun debridInstantBreaksFeatureTies() {
        val order = ranked(
            http(name = "normal", title = "Movie 2160p", url = "https://a/1") to unchecked,
            http(name = "instant", title = "Movie 2160p", url = "https://a/2", instant = true) to unchecked,
        )
        assertEquals(listOf("instant", "normal"), order)
    }

    @Test
    fun exactTiesKeepSourceOrder() {
        val order = ranked(
            http(name = "first", title = "Movie 2160p", url = "https://a/1") to unchecked,
            http(name = "second", title = "Movie 2160p", url = "https://a/2") to unchecked,
        )
        assertEquals(listOf("first", "second"), order)
    }
}
