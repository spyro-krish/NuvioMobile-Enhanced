package com.nuvio.app.features.linkfinder.app

import com.nuvio.app.features.linkfinder.BestLinksTab
import com.nuvio.app.features.linkfinder.LfResolution
import com.nuvio.app.features.linkfinder.LinkFinderMode
import com.nuvio.app.features.linkfinder.LinkFinderPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Per-device storage (one actual per platform): the Smart Link Finder settings, and the best-links cache
 * (see BestLinksCache), each as one JSON payload.
 */
internal expect object LinkFinderSettingsStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    fun loadCachePayload(): String?
    fun saveCachePayload(payload: String)
}

/** Current Smart Link Finder preferences; defaults come from [LinkFinderPreferences]. */
internal object LinkFinderSettingsRepository {

    private val _preferences = MutableStateFlow(load())
    val preferences: StateFlow<LinkFinderPreferences> = _preferences.asStateFlow()

    fun current(): LinkFinderPreferences = _preferences.value

    fun update(transform: (LinkFinderPreferences) -> LinkFinderPreferences) {
        val updated = transform(_preferences.value)
        _preferences.value = updated
        LinkFinderSettingsStorage.savePayload(encode(updated))
    }

    /** Profile switches re-read the profile-scoped payload. */
    fun reload() {
        _preferences.value = load()
    }

    private fun load(): LinkFinderPreferences =
        LinkFinderSettingsStorage.loadPayload()?.let(::decode) ?: LinkFinderPreferences()

    /** Bump when defaults change so old saved values of [MIGRATED_KEYS] give way to the new defaults. */
    private const val VERSION = 2
    private val MIGRATED_KEYS = setOf("verifyTopK", "maxParallelProbes")

    internal fun encode(p: LinkFinderPreferences): String = buildJsonObject {
        put("v", VERSION)
        put("mode", p.mode.name)
        put("minResolution", p.minResolution.name)
        put("dropUnknownResolution", p.dropUnknownResolution)
        put("preferredLanguages", buildJsonArray { p.preferredLanguages.forEach { add(JsonPrimitive(it)) } })
        put("minMbps4k", p.minMbps4k)
        put("minMbps1080", p.minMbps1080)
        put("includeTorrents", p.includeTorrents)
        put("minSeeds4k", p.minSeeds4k)
        put("minSeeds1080", p.minSeeds1080)
        put("verifyTopK", p.verifyTopK)
        put("maxParallelProbes", p.maxParallelProbes)
        put("verifyOnWifiOnly", p.verifyOnWifiOnly)
        put("checkAllDirectLinks", p.checkAllDirectLinks)
        put("checkTorrentSwarms", p.checkTorrentSwarms)
        put("defaultBestLinksTab", p.defaultBestLinksTab.name)
    }.toString()

    internal fun decode(payload: String): LinkFinderPreferences? = runCatching {
        val o: JsonObject = Json.parseToJsonElement(payload).jsonObject
        val d = LinkFinderPreferences()
        val version = o["v"]?.jsonPrimitive?.intOrNull ?: 1
        fun bool(key: String) = o[key]?.jsonPrimitive?.booleanOrNull
        fun int(key: String) = if (version < VERSION && key in MIGRATED_KEYS) null else o[key]?.jsonPrimitive?.intOrNull
        fun double(key: String) = o[key]?.jsonPrimitive?.doubleOrNull
        fun string(key: String) = o[key]?.jsonPrimitive?.content
        d.copy(
            mode = string("mode")?.let { name -> LinkFinderMode.entries.firstOrNull { it.name == name } } ?: d.mode,
            minResolution = string("minResolution")?.let { name -> LfResolution.entries.firstOrNull { it.name == name } }
                ?: d.minResolution,
            dropUnknownResolution = bool("dropUnknownResolution") ?: d.dropUnknownResolution,
            preferredLanguages = o["preferredLanguages"]?.jsonArray?.map { it.jsonPrimitive.content } ?: d.preferredLanguages,
            minMbps4k = double("minMbps4k") ?: d.minMbps4k,
            minMbps1080 = double("minMbps1080") ?: d.minMbps1080,
            includeTorrents = bool("includeTorrents") ?: d.includeTorrents,
            minSeeds4k = int("minSeeds4k") ?: d.minSeeds4k,
            minSeeds1080 = int("minSeeds1080") ?: d.minSeeds1080,
            verifyTopK = (int("verifyTopK") ?: d.verifyTopK).coerceIn(1, 50),
            maxParallelProbes = (int("maxParallelProbes") ?: d.maxParallelProbes).coerceIn(1, 8),
            verifyOnWifiOnly = bool("verifyOnWifiOnly") ?: d.verifyOnWifiOnly,
            checkAllDirectLinks = bool("checkAllDirectLinks") ?: d.checkAllDirectLinks,
            checkTorrentSwarms = bool("checkTorrentSwarms") ?: d.checkTorrentSwarms,
            defaultBestLinksTab = string("defaultBestLinksTab")
                ?.let { name -> BestLinksTab.entries.firstOrNull { it.name == name } } ?: d.defaultBestLinksTab,
        )
    }.getOrNull()
}
