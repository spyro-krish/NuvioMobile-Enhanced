package com.nuvio.app.features.linkfinder

/** Identifies what a server actually returned from the first bytes of the body (magic numbers). */
object ContentSniffer {

    /** Bytes a [RangeFetcher] should keep from the start of the body; enough for an MPEG-TS second sync byte. */
    const val HEAD_BYTES: Int = 512

    fun sniff(head: ByteArray): ContentKind {
        if (head.isEmpty()) return ContentKind.UNKNOWN
        if (startsWith(head, 0x1A, 0x45, 0xDF, 0xA3)) return ContentKind.MATROSKA // MKV / WebM (EBML)
        if (head.size >= 8 && matchesAscii(head, 4, "ftyp")) return ContentKind.MP4
        if (startsWith(head, 0x50, 0x4B, 0x03, 0x04)) return ContentKind.ZIP
        if (matchesAscii(head, 0, "Rar!")) return ContentKind.RAR
        if (startsWith(head, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)) return ContentKind.SEVEN_ZIP
        if (head.size >= 12 && matchesAscii(head, 0, "RIFF") && matchesAscii(head, 8, "AVI ")) return ContentKind.AVI
        if (head.size > 188 && head[0] == 0x47.toByte() && head[188] == 0x47.toByte()) return ContentKind.MPEG_TS

        val text = asciiPrefix(head).trimStart('﻿', ' ', '\t', '\r', '\n')
        return when {
            text.startsWith("#EXTM3U") -> ContentKind.HLS
            text.startsWith("<") -> ContentKind.HTML
            text.startsWith("{") || text.startsWith("[") -> ContentKind.JSON
            else -> ContentKind.UNKNOWN
        }
    }

    /** Fallback when the body could not be sniffed: use the Content-Type header. */
    fun fromContentType(contentType: String?): ContentKind {
        val ct = contentType?.lowercase().orEmpty()
        return when {
            ct.isBlank() -> ContentKind.UNKNOWN
            "mpegurl" in ct -> ContentKind.HLS
            "matroska" in ct || "webm" in ct -> ContentKind.MATROSKA
            "mp4" in ct -> ContentKind.MP4
            "mp2t" in ct -> ContentKind.MPEG_TS
            "x-msvideo" in ct -> ContentKind.AVI
            "text/html" in ct || "xhtml" in ct -> ContentKind.HTML
            "json" in ct -> ContentKind.JSON
            "zip" in ct -> ContentKind.ZIP
            "rar" in ct -> ContentKind.RAR
            "7z" in ct -> ContentKind.SEVEN_ZIP
            else -> ContentKind.UNKNOWN
        }
    }

    private fun startsWith(head: ByteArray, vararg bytes: Int): Boolean =
        head.size >= bytes.size && bytes.indices.all { head[it] == bytes[it].toByte() }

    private fun matchesAscii(head: ByteArray, offset: Int, ascii: String): Boolean =
        head.size >= offset + ascii.length && ascii.indices.all { head[offset + it] == ascii[it].code.toByte() }

    private fun asciiPrefix(head: ByteArray): String {
        val n = minOf(head.size, 64)
        val sb = StringBuilder(n)
        for (i in 0 until n) {
            val b = head[i].toInt() and 0xFF
            sb.append(if (b in 0x09..0x7E) b.toChar() else ' ')
        }
        return sb.toString()
    }
}
