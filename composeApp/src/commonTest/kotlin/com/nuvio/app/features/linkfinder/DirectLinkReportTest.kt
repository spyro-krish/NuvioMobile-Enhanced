package com.nuvio.app.features.linkfinder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DirectLinkReportTest {

    private fun evaluated(candidate: LinkCandidate, health: LinkHealth = LinkHealth.Unchecked): RankedLink =
        PreferenceRanker.evaluate(candidate, ReleaseParser.parse(candidate), health, LinkFinderPreferences())

    @Test
    fun splitsIntoTenDirectAndTenTorrents() {
        val links = (1..14).map { evaluated(http(name = "h$it", title = "Movie 2160p", url = "https://cdn.example.com/$it.mkv")) } +
            (1..14).map { evaluated(torrent("Movie 2160p 👤 ${100 + it}", hash = "hash$it")) }
        val ranked = PreferenceRanker.rank(links, LinkFinderPreferences())
        val direct = DirectLinkReport.bestDirect(ranked)
        val torrents = DirectLinkReport.bestTorrents(ranked)
        assertEquals(10, direct.size)
        assertEquals(10, torrents.size)
        assertTrue(direct.all { it.candidate.kind == LfLinkKind.HTTP })
        assertTrue(torrents.all { it.candidate.kind == LfLinkKind.TORRENT })
        // torrents of equal quality are ordered by seeds
        assertEquals(114, torrents.first().info.seeders)
    }

    @Test
    fun deadLinksNeverAppearInTheBestList() {
        val alive = evaluated(http(name = "a", title = "Movie 1080p", url = "https://a.example.com/1.mkv"), LinkHealth(LinkStatus.OK))
        val dead = evaluated(http(name = "d", title = "Movie 2160p IMAX", url = "https://d.example.com/1.mkv"), LinkHealth(LinkStatus.DEAD, reason = "HTTP 404"))
        val ranked = PreferenceRanker.rank(listOf(alive, dead), LinkFinderPreferences())
        assertEquals(listOf("a"), DirectLinkReport.bestDirect(ranked).map { it.candidate.name })
    }

    @Test
    fun reportGroupsByServerWithReasons() {
        val all = listOf(
            evaluated(http(name = "1", url = "https://bad.example.com/1.mkv"), LinkHealth(LinkStatus.DEAD, reason = "HTTP 400")),
            evaluated(http(name = "2", url = "https://bad.example.com/2.mkv"), LinkHealth(LinkStatus.DEAD, reason = "HTTP 400")),
            evaluated(http(name = "3", url = "https://bad.example.com/3.mkv"), LinkHealth(LinkStatus.NOT_VIDEO, reason = "Web page, not a video")),
            evaluated(http(name = "4", url = "https://good.example.com/4.mkv"), LinkHealth(LinkStatus.OK, mbps = 41.0, speedTested = true)),
            evaluated(http(name = "5", url = "https://good.example.com/5.mkv"), LinkHealth(LinkStatus.OK)),
            evaluated(http(name = "6", url = "https://good.example.com/6.mkv")),
            evaluated(torrent("Movie 2160p 👤 50")),
        )
        val report = DirectLinkReport.byHost(all)
        assertEquals(listOf("bad.example.com", "good.example.com"), report.map { it.host })
        val bad = report.first()
        assertEquals(3, bad.failed)
        assertEquals(listOf("HTTP 400" to 2, "Web page, not a video" to 1), bad.reasons)
        assertEquals(
            "bad.example.com · 3 links · 3 failed (HTTP 400 ×2, Web page, not a video)",
            DirectLinkReport.describe(bad),
        )
        assertEquals(
            "good.example.com · 3 links · 2 working (best 41.0 Mbps) · 1 not checked",
            DirectLinkReport.describe(report[1]),
        )
    }

    @Test
    fun reasonsNeverShowUrls() {
        val health = LinkHealth(LinkStatus.DEAD, reason = "Failed to connect to https://x.example.com/secret?token=abc")
        assertEquals("Connection failed", DirectLinkReport.shortReason(health))
        assertEquals("Busy (429)", DirectLinkReport.shortReason(LinkHealth(LinkStatus.DEAD, reason = HttpLinkVerifier.BUSY_PREFIX + "429")))
        assertEquals("No answer", DirectLinkReport.shortReason(LinkHealth(LinkStatus.TIMEOUT, reason = "No answer within 8s")))
    }
}
