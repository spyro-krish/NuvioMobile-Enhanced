package com.nuvio.app.features.linkfinder

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Verification results saved for one title (candidate key → health). */
data class CachedTitle(val savedAtEpochMs: Long, val healthByKey: Map<String, LinkHealth>)

/**
 * On-device cache of each title's best links.
 *
 * When a title's checks settle, the app [put]s the measured health of its best [maxBestLinks] kept HTTP links, its
 * best [maxBestLinks] torrents with live tracker numbers, plus up to [maxFailedLinks] links found dead / not a video. Reopening the title [get]s them back (via
 * [LinkFinder.prime]) so the best links, their badges and order appear immediately without probing again.
 * Entries expire after [ttlMs]; at most [maxTitles] titles are kept, most recently saved first.
 *
 * Thread-safe: state is an immutable map swapped atomically.
 */
class BestLinksCache(
    private val loadPayload: () -> String?,
    private val savePayload: (String) -> Unit,
    private val nowEpochMs: () -> Long,
    val ttlMs: Long = 6L * 60L * 60L * 1000L,
    val maxTitles: Int = 40,
    val maxBestLinks: Int = 10,
    val maxFailedLinks: Int = 40,
) {
    private val state = MutableStateFlow<Map<String, CachedTitle>?>(null)

    private fun current(): Map<String, CachedTitle> =
        state.value ?: state.updateAndGet { it ?: BestLinksCacheCodec.decode(runCatching { loadPayload() }.getOrNull()) }!!

    /** Fresh saved results for [titleKey], or an empty map when nothing (fresh) is saved. */
    fun get(titleKey: String): Map<String, LinkHealth> {
        val entry = current()[titleKey] ?: return emptyMap()
        return if (nowEpochMs() - entry.savedAtEpochMs <= ttlMs) entry.healthByKey else emptyMap()
    }

    /** Saves the verdicts in [evaluated] (all candidates of the title). Returns true when something new was written. */
    fun put(titleKey: String, evaluated: List<RankedLink>, prefs: LinkFinderPreferences): Boolean {
        val checked = evaluated.filter {
            it.health.status != LinkStatus.UNCHECKED &&
                it.health.status != LinkStatus.CHECKING &&
                (it.candidate.kind == LfLinkKind.HTTP || it.health.seeders != null)
        }
        if (checked.isEmpty()) return false
        val http = checked.filter { it.candidate.kind == LfLinkKind.HTTP }
        val torrents = checked.filter { it.candidate.kind == LfLinkKind.TORRENT }
        val best = PreferenceRanker.rank(http, prefs).take(maxBestLinks) +
            PreferenceRanker.rank(torrents, prefs).take(maxBestLinks)
        val failed = http.filter { it.health.isFailed }.take(maxFailedLinks)
        val health = LinkedHashMap<String, LinkHealth>()
        (best + failed).forEach { health[it.candidate.key] = it.health.copy(checkedAtMs = 0L) }

        val previous = current()[titleKey]
        val now = nowEpochMs()
        if (previous != null && previous.healthByKey == health && now - previous.savedAtEpochMs <= ttlMs / 2) {
            return false
        }
        val updated = state.updateAndGet { existing ->
            val base = existing ?: emptyMap()
            val next = LinkedHashMap<String, CachedTitle>()
            next[titleKey] = CachedTitle(now, health)
            base.forEach { (key, value) ->
                if (key != titleKey && next.size < maxTitles && now - value.savedAtEpochMs <= ttlMs) next[key] = value
            }
            next
        }!!
        runCatching { savePayload(BestLinksCacheCodec.encode(updated)) }
        return true
    }

    /** Forget everything (settings "clear cache"). */
    fun clear() {
        state.value = emptyMap()
        runCatching { savePayload(BestLinksCacheCodec.encode(emptyMap())) }
    }
}

/** Compact JSON for [BestLinksCache]; tolerant of unknown or broken data (returns what it can read). */
object BestLinksCacheCodec {

    fun encode(titles: Map<String, CachedTitle>): String = buildJsonObject {
        put("v", 1)
        put("titles", buildJsonArray {
            titles.forEach { (titleKey, title) ->
                add(buildJsonObject {
                    put("t", titleKey)
                    put("at", title.savedAtEpochMs)
                    put("links", buildJsonArray {
                        title.healthByKey.forEach { (key, health) ->
                            add(buildJsonObject {
                                put("k", key)
                                put("s", health.status.name)
                                health.mbps?.let { put("m", it) }
                                health.ttfbMs?.let { put("f", it) }
                                put("c", health.contentKind.name)
                                health.totalSizeBytes?.let { put("z", it) }
                                health.reason?.let { put("r", it) }
                                if (health.speedTested) put("st", 1)
                                health.neededMbps?.let { put("n", it) }
                                health.seeders?.let { put("sd", it) }
                                health.leechers?.let { put("lc", it) }
                            })
                        }
                    })
                })
            }
        })
    }.toString()

    fun decode(payload: String?): Map<String, CachedTitle> {
        if (payload.isNullOrBlank()) return emptyMap()
        return runCatching {
            val out = LinkedHashMap<String, CachedTitle>()
            val titles = Json.parseToJsonElement(payload).jsonObject["titles"]?.jsonArray ?: return@runCatching out
            for (titleElement in titles) {
                val title = runCatching { titleElement.jsonObject }.getOrNull() ?: continue
                val titleKey = title["t"]?.jsonPrimitive?.contentOrNull ?: continue
                val savedAt = title["at"]?.jsonPrimitive?.longOrNull ?: continue
                val links = LinkedHashMap<String, LinkHealth>()
                for (linkElement in title["links"]?.jsonArray.orEmpty()) {
                    val link = runCatching { linkElement.jsonObject }.getOrNull() ?: continue
                    val key = link["k"]?.jsonPrimitive?.contentOrNull ?: continue
                    val status = link["s"]?.jsonPrimitive?.contentOrNull
                        ?.let { name -> LinkStatus.entries.firstOrNull { it.name == name } } ?: continue
                    links[key] = LinkHealth(
                        status = status,
                        mbps = link["m"]?.jsonPrimitive?.doubleOrNull,
                        ttfbMs = link["f"]?.jsonPrimitive?.longOrNull,
                        contentKind = link["c"]?.jsonPrimitive?.contentOrNull
                            ?.let { name -> ContentKind.entries.firstOrNull { it.name == name } } ?: ContentKind.UNKNOWN,
                        totalSizeBytes = link["z"]?.jsonPrimitive?.longOrNull,
                        reason = (link["r"] as? JsonPrimitive)?.contentOrNull,
                        speedTested = link["st"]?.jsonPrimitive?.longOrNull == 1L,
                        neededMbps = link["n"]?.jsonPrimitive?.doubleOrNull,
                        seeders = link["sd"]?.jsonPrimitive?.longOrNull?.toInt(),
                        leechers = link["lc"]?.jsonPrimitive?.longOrNull?.toInt(),
                    )
                }
                if (links.isNotEmpty()) out[titleKey] = CachedTitle(savedAt, links)
            }
            out
        }.getOrDefault(emptyMap())
    }
}
