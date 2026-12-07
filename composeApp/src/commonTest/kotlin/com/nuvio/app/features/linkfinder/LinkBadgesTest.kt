package com.nuvio.app.features.linkfinder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinkBadgesTest {

    @Test
    fun healthTexts() {
        assertEquals("✓ 48.3 Mbps", LinkBadges.health(LinkHealth(LinkStatus.OK, mbps = 48.27)))
        assertEquals("✓ 120 Mbps", LinkBadges.health(LinkHealth(LinkStatus.OK, mbps = 120.4)))
        assertEquals("⚠ 2.0 Mbps", LinkBadges.health(LinkHealth(LinkStatus.SLOW, mbps = 1.98)))
        assertEquals("✗ Dead", LinkBadges.health(LinkHealth(LinkStatus.DEAD)))
        assertNull(LinkBadges.health(LinkHealth.Unchecked))
    }

    @Test
    fun featureLine() {
        val info = ReleaseParser.parse(http(title = "Movie 2160p IMAX HDR10+ DV Tamil English Atmos 32.1 GB"))
        assertEquals(
            "4K · IMAX · HDR10+ · DV · Tamil+English · Atmos · 32.1 GB",
            LinkBadges.features(info, listOf("tamil", "english")),
        )
    }

    @Test
    fun sizes() {
        assertEquals("850 MB", LinkBadges.formatSize(850 * MIB))
        assertEquals("58.3 GB", LinkBadges.formatSize((58.3 * GIB).toLong()))
    }
}
