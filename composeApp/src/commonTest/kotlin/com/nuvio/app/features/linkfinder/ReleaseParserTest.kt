package com.nuvio.app.features.linkfinder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseParserTest {

    private fun parse(c: LinkCandidate) = ReleaseParser.parse(c)

    @Test
    fun fullReleaseNameIsParsed() {
        val info = parse(http(title = "Dune.Part.Two.2024.2160p.UHD.BluRay.REMUX.HDR10+.DV.TrueHD.Atmos.7.1-FGT 58.3 GB"))
        assertEquals(LfResolution.UHD2160, info.resolution)
        assertEquals(LfHdr.HDR10_PLUS, info.hdr)
        assertTrue(info.dolbyVision)
        assertTrue(LfAudio.TRUEHD in info.audio && LfAudio.ATMOS in info.audio)
        assertEquals((58.3 * GIB).toLong(), info.sizeBytes)
        assertFalse(info.lowQuality)
        assertFalse(info.archive)
    }

    @Test
    fun fourKOnlyInUrlFileName() {
        val info = parse(http(name = "Server 1", title = "Movie WEB-DL", url = "https://cdn.example.com/x/Movie.2160p.mkv"))
        assertEquals(LfResolution.UHD2160, info.resolution)
    }

    @Test
    fun fourKOnlyInDescription() {
        val info = parse(http(name = "S8", description = "4K HDR10 Hindi+English 28 GB"))
        assertEquals(LfResolution.UHD2160, info.resolution)
        assertEquals(LfHdr.HDR10, info.hdr)
        assertEquals(setOf("hindi", "english"), info.languages)
        assertTrue(info.multiAudio)
        assertEquals(28 * GIB, info.sizeBytes)
    }

    @Test
    fun mixedResolutionDescriptionTakesHighestInsteadOfDropping() {
        val info = parse(http(name = "Pack", description = "Available: 4K | 1080p | 720p all included"))
        assertEquals(LfResolution.UHD2160, info.resolution)
    }

    @Test
    fun primaryFieldsBeatDescription() {
        val info = parse(http(title = "Movie 1080p WEB-DL", description = "Also available in 4K"))
        assertEquals(LfResolution.FHD1080, info.resolution)
    }

    @Test
    fun tsFileExtensionIsNotTelesync() {
        val info = parse(http(title = "Movie 2160p", url = "https://cdn.example.com/hls/seg.ts"))
        assertFalse(info.lowQuality)
        assertEquals(LfResolution.UHD2160, info.resolution)
    }

    @Test
    fun urlDirectoriesNeverLowerOrDrop() {
        assertEquals(
            LfResolution.UHD2160,
            parse(http(title = "2160p", url = "https://cdn.example.com/sd/a.mkv")).resolution,
        )
        assertEquals(
            LfResolution.UNKNOWN,
            parse(http(title = "Movie", url = "https://cdn.example.com/720p/a.mkv")).resolution,
        )
        assertEquals(
            LfResolution.UHD2160,
            parse(http(title = "Movie", url = "https://cdn.example.com/2160p/a.mkv")).resolution,
        )
    }

    @Test
    fun camAndTelesyncAreLowQuality() {
        assertTrue(parse(http(title = "Movie 2024 HDCAM x264")).lowQuality)
        assertTrue(parse(http(title = "Movie.2024.HDTS.720p")).lowQuality)
        assertTrue(parse(http(title = "Movie 2024 DVDScr")).lowQuality)
        assertFalse(parse(http(title = "Movie 2024 1080p WEB-DL TS group")).lowQuality)
    }

    @Test
    fun archivesAreDetected() {
        assertTrue(parse(http(title = "Movie 2160p", url = "https://h.example.com/pack.zip")).archive)
        assertTrue(parse(http(title = "Movie 2160p", url = "https://h.example.com/a.mkv", filename = "Movie.part1.rar")).archive)
        assertTrue(parse(http(title = "Movie 2160p", url = "https://h.example.com/Movie.r01")).archive)
        assertFalse(parse(http(title = "Movie 2160p", url = "https://h.example.com/a.mkv?x=.zip")).archive)
    }

    @Test
    fun imaxAndAudioFormats() {
        val info = parse(http(title = "Movie 2160p IMAX Enhanced DTS-HD MA 7.1 DDP5.1"))
        assertTrue(info.imax)
        assertTrue(LfAudio.DTS_HD_MA in info.audio)
        assertTrue(LfAudio.DDP in info.audio)
        assertTrue(LfAudio.DTS_X in parse(http(title = "Movie 2160p DTS:X")).audio)
        assertTrue(LfAudio.DDP in parse(http(title = "Movie 1080p DD+ 5.1")).audio)
    }

    @Test
    fun torrentioStyleSeedersAndSize() {
        val info = parse(torrent(title = "Movie.2160p.WEB-DL.DV\n👤 54 💾 58.3 GB ⚙️ ThePirateBay"))
        assertEquals(54, info.seeders)
        assertEquals((58.3 * GIB).toLong(), info.sizeBytes)
        assertEquals(120, parse(torrent(title = "Movie 1080p", description = "Seeders: 120")).seeders)
    }

    @Test
    fun sizeParsing() {
        assertEquals(32_000_000_000L, parse(http(title = "Movie 2160p", videoSizeBytes = 32_000_000_000L)).sizeBytes)
        assertEquals(850 * MIB, ReleaseParser.parseSizeBytes("Movie 1080p 850 MB"))
        assertNull(ReleaseParser.parseSizeBytes("⚡ 45 MB/s"))
        assertNull(ReleaseParser.parseSizeBytes("⚡ ~120 Mbps"))
    }

    @Test
    fun unknownResolutionStaysUnknown() {
        assertEquals(LfResolution.UNKNOWN, parse(http(title = "Movie 2024", url = "https://h.example.com/video.mp4")).resolution)
    }

    @Test
    fun percentEncodedUrlFileName() {
        val info = parse(http(name = "S", url = "https://h.example.com/files/Movie%202160p%20HDR.mkv"))
        assertEquals(LfResolution.UHD2160, info.resolution)
        assertEquals(LfHdr.HDR10, info.hdr)
    }

    @Test
    fun indianLanguages() {
        val info = parse(http(title = "Movie 1080p", description = "Tamil + Telugu + Hindi"))
        assertEquals(setOf("tamil", "telugu", "hindi"), info.languages)
        assertTrue(info.multiAudio)
    }

    @Test
    fun hdr10PlusSurvivesConcatenation() {
        assertEquals(LfHdr.HDR10_PLUS, parse(http(title = "Movie 2160p HDR10+HDR DV")).hdr)
    }
}
