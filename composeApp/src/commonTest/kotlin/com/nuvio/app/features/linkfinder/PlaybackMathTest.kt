package com.nuvio.app.features.linkfinder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackMathTest {

    @Test
    fun bitrateFromSizeAndRuntime() {
        // 45 GB (decimal) over 2 h = 50 Mbps
        assertEquals(50.0, PlaybackMath.bitrateMbps(45_000_000_000L, 7_200))
        assertNull(PlaybackMath.bitrateMbps(null, 7_200))
        assertNull(PlaybackMath.bitrateMbps(45_000_000_000L, null))
    }

    @Test
    fun firstMinuteTime() {
        // 50 Mbps file on a 100 Mbps link: the first minute arrives in 30 s (no buffering);
        // on a 40 Mbps link it takes 75 s (buffers).
        assertEquals(30, PlaybackMath.secondsForFirstMinute(45_000_000_000L, 7_200, 100.0))
        assertEquals(75, PlaybackMath.secondsForFirstMinute(45_000_000_000L, 7_200, 40.0))
    }

    @Test
    fun neededNeverBelowTheFloor() {
        val prefs = LinkFinderPreferences()
        val uhd = ReleaseInfo(resolution = LfResolution.UHD2160)
        assertEquals(prefs.minMbps4k, PlaybackMath.neededMbps(uhd, 5_000_000_000L, 7_200, prefs))
        assertTrue(PlaybackMath.neededMbps(uhd, 70_000_000_000L, 7_200, prefs) > 77.0)
    }

    @Test
    fun parsesRuntimeTexts() {
        assertEquals(142 * 60, PlaybackMath.parseRuntimeSeconds("142 min"))
        assertEquals(142 * 60, PlaybackMath.parseRuntimeSeconds("2h 22min"))
        assertEquals(120 * 60, PlaybackMath.parseRuntimeSeconds("2h"))
        assertEquals(45 * 60, PlaybackMath.parseRuntimeSeconds("45"))
        assertEquals(7_080, PlaybackMath.parseRuntimeSeconds("1:58:00"))
        assertNull(PlaybackMath.parseRuntimeSeconds("N/A"))
        assertNull(PlaybackMath.parseRuntimeSeconds(null))
    }
}
