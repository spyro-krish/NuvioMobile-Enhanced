package com.nuvio.app.features.linkfinder

/**
 * Reads a release's quality signals from a [LinkCandidate].
 *
 * Fields are weighed separately, which fixes the old JS plugin's false drops:
 * - Resolution comes from name/title/filename/URL file name first; the description is only consulted when those
 *   say nothing, and then the *highest* resolution mentioned wins ("4K | 1080p | 720p" is a 4K link).
 * - URL directories (e.g. `/2160p/`) can only raise the resolution; they never cause a drop (`/sd/`, `/ts/`).
 * - CAM/TS/screener detection ignores the description and the file extension (`movie.ts` is not a telesync).
 *
 * Matching works on a normalized form: lowercase, every non `[a-z0-9]` run collapsed to one space, padded with
 * spaces, so `" 2160p "` style lookups are exact token matches on every platform (no regex lookbehind needed).
 */
object ReleaseParser {

    private val VIDEO_EXTENSIONS = setOf(
        "mkv", "mp4", "m4v", "ts", "m2ts", "mts", "avi", "webm", "mov", "m3u8", "mpd", "wmv", "flv",
    )
    private val ARCHIVE_SUFFIXES = listOf(".zip", ".rar", ".7z", ".tar", ".gz", ".tgz", ".bz2", ".xz")
    private val SPLIT_RAR = Regex("""\.r\d{2}$""")

    private val UHD_TOKENS = arrayOf("2160p", "4k", "uhd", "3840x2160", "4kuhd", "uhd4k", "2160p60")
    private val FHD_TOKENS = arrayOf("1080p", "1080i", "fhd", "1920x1080", "1080p60")
    private val HD_TOKENS = arrayOf("720p", "1280x720", "720p60")
    private val SD_TOKENS = arrayOf("480p", "576p", "360p", "240p", "480i", "576i", "sd", "dvdrip", "dvd5", "dvd9")

    private val LOW_QUALITY_TOKENS = arrayOf(
        "cam", "camrip", "hdcam", "hqcam", "ts", "hdts", "tsrip", "telesync", "tc", "hdtc", "telecine",
        "scr", "screener", "dvdscr", "bdscr", "r5", "pdvd", "predvd",
    )
    private val GOOD_SOURCE_TOKENS = arrayOf(
        "bluray", "blu ray", "bdrip", "brrip", "remux", "web dl", "webdl", "webrip", "web",
    )

    private val LANGUAGE_TOKENS: Map<String, Array<String>> = mapOf(
        "tamil" to arrayOf("tamil", "tam"),
        "english" to arrayOf("english", "eng"),
        "hindi" to arrayOf("hindi", "hin"),
        "telugu" to arrayOf("telugu"),
        "malayalam" to arrayOf("malayalam"),
        "kannada" to arrayOf("kannada"),
        "bengali" to arrayOf("bengali"),
        "marathi" to arrayOf("marathi"),
        "punjabi" to arrayOf("punjabi"),
        "japanese" to arrayOf("japanese", "jpn"),
        "korean" to arrayOf("korean", "kor"),
        "spanish" to arrayOf("spanish", "spa", "esp"),
        "french" to arrayOf("french", "fre", "fra"),
        "german" to arrayOf("german", "ger", "deu"),
        "italian" to arrayOf("italian", "ita"),
        "russian" to arrayOf("russian", "rus"),
        "chinese" to arrayOf("chinese", "chi", "zho"),
    )

    private val SIZE_REGEX = Regex("""(\d{1,4}(?:[.,]\d{1,3})?)\s*(tib|tb|gib|gb|mib|mb)(?![a-z/])""", RegexOption.IGNORE_CASE)
    private val SEED_EMOJI_REGEX = Regex("""👤\s*(\d{1,6})""")
    private val SEED_WORD_REGEX = Regex("""\bseed(?:er)?s?\b\s*[:=]?\s*(\d{1,6})""", RegexOption.IGNORE_CASE)

    fun parse(candidate: LinkCandidate): ReleaseInfo {
        val urlFile = candidate.url?.let(::urlFileName).orEmpty()
        val fileName = candidate.filename.orEmpty()

        val primary = normalize(
            listOf(candidate.name, candidate.title, stripVideoExtension(fileName), stripVideoExtension(urlFile))
                .joinToString(" "),
        )
        val description = normalize(candidate.description)
        val path = normalize(candidate.url?.let(::urlPathDirectories).orEmpty())
        val all = primary + description

        val resolution = maxResolution(primary).takeIf { it != LfResolution.UNKNOWN }
            ?: maxResolution(description).takeIf { it != LfResolution.UNKNOWN }
            ?: maxResolution(path).takeIf { it == LfResolution.UHD2160 || it == LfResolution.FHD1080 }
            ?: LfResolution.UNKNOWN

        val hdr = when {
            has(all, "hdr10plus") -> LfHdr.HDR10_PLUS
            has(all, "hdr10", "hdr") -> LfHdr.HDR10
            has(all, "hlg") -> LfHdr.HLG
            else -> LfHdr.NONE
        }

        val codec = when {
            has(all, "hevc", "x265", "h265", "h 265") -> LfCodec.HEVC
            has(all, "av1") -> LfCodec.AV1
            has(all, "avc", "x264", "h264", "h 264") -> LfCodec.AVC
            else -> LfCodec.UNKNOWN
        }

        val languages = LANGUAGE_TOKENS.filterValues { tokens -> has(all, *tokens) }.keys

        return ReleaseInfo(
            resolution = resolution,
            imax = has(all, "imax"),
            hdr = hdr,
            dolbyVision = has(all, "dv", "dovi", "dolbyvision", "dolby vision"),
            codec = codec,
            audio = parseAudio(all),
            languages = languages,
            multiAudio = languages.size >= 2 ||
                has(all, "multi", "multi audio", "multiaudio", "dual", "dual audio", "dualaudio"),
            sizeBytes = candidate.videoSizeBytes?.takeIf { it > 0 }
                ?: parseSizeBytes(candidate.description)
                ?: parseSizeBytes(candidate.title)
                ?: parseSizeBytes(candidate.name),
            seeders = parseSeeders(candidate.title) ?: parseSeeders(candidate.description) ?: parseSeeders(candidate.name),
            lowQuality = has(primary, *LOW_QUALITY_TOKENS) && !has(primary, *GOOD_SOURCE_TOKENS),
            archive = isArchive(candidate.url) || isArchive(candidate.filename),
        )
    }

    private fun parseAudio(t: String): Set<LfAudio> {
        val audio = linkedSetOf<LfAudio>()
        if (has(t, "atmos")) audio += LfAudio.ATMOS
        if (has(t, "truehd", "true hd")) audio += LfAudio.TRUEHD
        if (has(t, "dtsx", "dts x")) audio += LfAudio.DTS_X
        when {
            has(t, "dts hd ma", "dtshd ma", "dts hdma", "dtshdma", "dts ma", "dts hd master") -> audio += LfAudio.DTS_HD_MA
            has(t, "dts hd", "dtshd") -> audio += LfAudio.DTS_HD
            has(t, "dts") && LfAudio.DTS_X !in audio -> audio += LfAudio.DTS
        }
        if (has(t, "ddplus", "eac3", "e ac3") || hasPrefix(t, "ddp")) audio += LfAudio.DDP
        if (has(t, "dd", "ac3") || hasPrefix(t, "dd5") || hasPrefix(t, "dd2")) audio += LfAudio.DD
        if (hasPrefix(t, "aac")) audio += LfAudio.AAC
        return audio
    }

    private fun maxResolution(t: String): LfResolution = when {
        has(t, *UHD_TOKENS) -> LfResolution.UHD2160
        has(t, *FHD_TOKENS) -> LfResolution.FHD1080
        has(t, *HD_TOKENS) -> LfResolution.HD720
        has(t, *SD_TOKENS) -> LfResolution.SD
        else -> LfResolution.UNKNOWN
    }

    fun parseSizeBytes(text: String): Long? {
        if (text.isBlank()) return null
        val match = SIZE_REGEX.find(text) ?: return null
        val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val multiplier = when (match.groupValues[2].lowercase()) {
            "tb", "tib" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
            "gb", "gib" -> 1024.0 * 1024.0 * 1024.0
            else -> 1024.0 * 1024.0
        }
        return (number * multiplier).toLong().takeIf { it > 0 }
    }

    fun parseSeeders(text: String): Int? {
        if (text.isBlank()) return null
        val match = SEED_EMOJI_REGEX.find(text) ?: SEED_WORD_REGEX.find(text) ?: return null
        return match.groupValues[1].toIntOrNull()
    }

    private fun isArchive(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val path = value.lowercase().substringBefore('#').substringBefore('?')
        return ARCHIVE_SUFFIXES.any { path.endsWith(it) } || SPLIT_RAR.containsMatchIn(path)
    }

    // ---- text helpers (internal for tests) ----

    internal fun normalize(raw: String): String {
        if (raw.isBlank()) return " "
        val s = raw.lowercase()
            .replace("hdr10+", " hdr10plus ")
            .replace("hdr10 plus", " hdr10plus ")
            .replace("dd+", " ddplus ")
        val out = StringBuilder(s.length + 2).append(' ')
        var lastWasSpace = true
        for (ch in s) {
            if (ch in 'a'..'z' || ch in '0'..'9') {
                out.append(ch)
                lastWasSpace = false
            } else if (!lastWasSpace) {
                out.append(' ')
                lastWasSpace = true
            }
        }
        if (!lastWasSpace) out.append(' ')
        return out.toString()
    }

    private fun has(normalized: String, vararg tokens: String): Boolean =
        tokens.any { normalized.contains(" $it ") }

    private fun hasPrefix(normalized: String, prefix: String): Boolean = normalized.contains(" $prefix")

    internal fun urlFileName(url: String): String {
        val path = url.substringBefore('#').substringBefore('?').trimEnd('/')
        return percentDecode(path.substringAfterLast('/'))
    }

    /** Directory names of the URL path (no scheme, host or file name), decoded. */
    internal fun urlPathDirectories(url: String): String {
        val noQuery = url.substringBefore('#').substringBefore('?')
        val afterScheme = noQuery.substringAfter("://", noQuery)
        val path = afterScheme.substringAfter('/', "")
        val dirs = path.trimEnd('/').substringBeforeLast('/', "")
        return percentDecode(dirs.replace('/', ' '))
    }

    internal fun stripVideoExtension(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return if (ext in VIDEO_EXTENSIONS) name.substringBeforeLast('.') else name
    }

    internal fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val bytes = ArrayList<Byte>(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length) {
                val hex = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    bytes.add(hex.toByte())
                    i += 3
                    continue
                }
            }
            ch.toString().encodeToByteArray().forEach(bytes::add)
            i++
        }
        return bytes.toByteArray().decodeToString()
    }
}
