package com.nuvio.app.features.linkfinder

import kotlin.test.Test
import kotlin.test.assertEquals

class ContentSnifferTest {

    @Test
    fun recognisesVideoContainers() {
        assertEquals(ContentKind.MATROSKA, ContentSniffer.sniff(mkvHead()))
        assertEquals(ContentKind.MP4, ContentSniffer.sniff(byteArrayOf(0, 0, 0, 0x18) + ascii("ftypisom")))
        val ts = ByteArray(200).also { it[0] = 0x47; it[188] = 0x47 }
        assertEquals(ContentKind.MPEG_TS, ContentSniffer.sniff(ts))
        assertEquals(ContentKind.HLS, ContentSniffer.sniff(ascii("#EXTM3U\n#EXT-X-VERSION:3")))
        assertEquals(ContentKind.AVI, ContentSniffer.sniff(ascii("RIFF") + byteArrayOf(0, 0, 0, 0) + ascii("AVI LIST")))
    }

    @Test
    fun recognisesNonVideo() {
        assertEquals(ContentKind.HTML, ContentSniffer.sniff(ascii("\n  <!DOCTYPE html><html>")))
        assertEquals(ContentKind.JSON, ContentSniffer.sniff(ascii("{\"error\":\"expired\"}")))
        assertEquals(ContentKind.ZIP, ContentSniffer.sniff(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14)))
        assertEquals(ContentKind.RAR, ContentSniffer.sniff(ascii("Rar!") + byteArrayOf(0x1A, 0x07)))
        assertEquals(
            ContentKind.SEVEN_ZIP,
            ContentSniffer.sniff(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)),
        )
    }

    @Test
    fun shortTextStartingWithGIsNotTransportStream() {
        assertEquals(ContentKind.UNKNOWN, ContentSniffer.sniff(ascii("GET lost")))
    }

    @Test
    fun contentTypeFallback() {
        assertEquals(ContentKind.HLS, ContentSniffer.fromContentType("application/vnd.apple.mpegurl"))
        assertEquals(ContentKind.HTML, ContentSniffer.fromContentType("text/html; charset=utf-8"))
        assertEquals(ContentKind.ZIP, ContentSniffer.fromContentType("application/zip"))
        assertEquals(ContentKind.UNKNOWN, ContentSniffer.fromContentType("application/octet-stream"))
    }
}
