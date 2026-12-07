package com.nuvio.app.features.linkfinder.app

import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.linkfinder.BestLinksCache
import com.nuvio.app.features.linkfinder.HttpLinkVerifier
import com.nuvio.app.features.linkfinder.KtorUdpTransport
import com.nuvio.app.features.linkfinder.LinkFinder
import com.nuvio.app.features.linkfinder.LinkHealth
import com.nuvio.app.features.linkfinder.LinkStatus
import com.nuvio.app.features.linkfinder.PlaybackMath
import com.nuvio.app.features.linkfinder.RankedLink
import com.nuvio.app.features.linkfinder.TrackerScraper
import com.nuvio.app.features.linkfinder.monotonicClock
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.ExperimentalTime

/**
 * App-wide entry point the streams pipeline calls. Hook edits in each app:
 *  - StreamsRepository.load(type, videoId, ...) → LinkFinderRuntime.onStreamsLoadStarted("$type:$videoId")
 *  - StreamsRepository...publishAddonGroup(g)  → LinkFinderRuntime.onGroupPublished(g)
 *  - StreamCardBadgeRow                        → LinkHealthBadges(stream)
 *  - StreamList                                → LinkFinderBestLinksSection(...)
 *  - PlaybackStreamSettings                    → LinkFinderSettingsSection(isTablet)
 */
internal object LinkFinderRuntime {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = monotonicClock()

    val finder: LinkFinder by lazy {
        LinkFinder(
            verifier = HttpLinkVerifier(AppRangeFetcher, clock),
            scope = scope,
            preferences = { LinkFinderSettingsRepository.current() },
            clock = clock,
            // Live torrent seeders straight from the public UDP trackers (same check as the old aggregator).
            swarmScraper = TrackerScraper(KtorUdpTransport),
        )
    }

    /** Best 20 direct links + 20 torrents (+ dead ones) per title, remembered on this device for 6 hours. */
    private val bestLinksCache: BestLinksCache by lazy {
        BestLinksCache(
            loadPayload = { LinkFinderSettingsStorage.loadCachePayload() },
            savePayload = { LinkFinderSettingsStorage.saveCachePayload(it) },
            nowEpochMs = ::wallClockMs,
            maxTitles = 25,
            maxBestLinks = 20,
            maxFailedLinks = 60,
        )
    }

    private val currentTitle = MutableStateFlow<String?>(null)
    private val saverStarted = MutableStateFlow(false)
    private val _restoredCount = MutableStateFlow(0)

    /** How many results for the current title were restored from the on-device cache. */
    val restoredCount: StateFlow<Int> = _restoredCount.asStateFlow()

    val health: StateFlow<Map<String, LinkHealth>> get() = finder.health

    val isEnabled: Boolean get() = LinkFinderSettingsRepository.current().enabled

    /** A new title's streams start loading. [titleKey] identifies the title, e.g. "movie:tt6263850". */
    fun onStreamsLoadStarted(titleKey: String) {
        if (!isEnabled) return
        startSaverOnce()
        finder.startSession(runtimeSecondsFor(titleKey))
        currentTitle.value = titleKey
        // Synchronous: the restored results must be in place before the first addon group arrives.
        val restored = runCatching { bestLinksCache.get(titleKey) }.getOrDefault(emptyMap())
        finder.prime(restored)
        _restoredCount.value = restored.size
    }

    fun onGroupPublished(group: AddonStreamGroup) {
        if (!isEnabled) return
        val candidates = group.streams.mapNotNull { it.toLinkCandidate() }
        if (candidates.isNotEmpty()) finder.submit(candidates)
    }

    /** Best kept links right now (for "Play best" and autoplay). */
    fun bestNow(): List<RankedLink> = if (isEnabled) finder.rankedNow() else emptyList()

    /** Which of [streams] is the best ranked one, if any. */
    fun bestStream(streams: List<StreamItem>): StreamItem? {
        val byKey = streams.associateBy { it.linkFinderKey }
        return bestNow().firstNotNullOfOrNull { byKey[it.candidate.key] }
    }

    /** Settings → "Saved best links" → clear. */
    fun clearCache() {
        runCatching { bestLinksCache.clear() }
        _restoredCount.value = 0
    }

    /** Saves the current title's best links whenever all running checks have finished. */
    private fun startSaverOnce() {
        if (!saverStarted.compareAndSet(expect = false, update = true)) return
        scope.launch {
            finder.health.collect { health ->
                val title = currentTitle.value ?: return@collect
                if (health.isEmpty() || health.values.any { it.status == LinkStatus.CHECKING }) return@collect
                runCatching {
                    bestLinksCache.put(title, finder.evaluatedNow(), LinkFinderSettingsRepository.current())
                }
            }
        }
    }

    /**
     * The title's runtime for the "plays without buffering" maths: from the details page that is open ("142 min",
     * "2h 22min"…), else a typical movie / episode length.
     */
    private fun runtimeSecondsFor(titleKey: String): Int {
        val type = titleKey.substringBefore(':')
        val videoId = titleKey.substringAfter(':')
        val meta = runCatching { MetaDetailsRepository.uiState.value.meta }.getOrNull()
        val matches = meta != null && (
            videoId == meta.id || videoId.startsWith(meta.id + ":") ||
                (meta.imdbId != null && videoId.startsWith(meta.imdbId))
            )
        val fromMeta = if (matches) PlaybackMath.parseRuntimeSeconds(meta?.runtime) else null
        return fromMeta ?: PlaybackMath.typicalRuntimeSeconds(type)
    }

    @OptIn(ExperimentalTime::class)
    private fun wallClockMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()
}
