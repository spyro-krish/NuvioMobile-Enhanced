package com.nuvio.app.features.linkfinder.app

import com.nuvio.app.features.linkfinder.HttpLinkVerifier
import com.nuvio.app.features.linkfinder.LinkFinder
import com.nuvio.app.features.linkfinder.LinkHealth
import com.nuvio.app.features.linkfinder.RankedLink
import com.nuvio.app.features.linkfinder.monotonicClock
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow

/**
 * App-wide entry point the streams pipeline calls. Hook edits in each app:
 *  - StreamsRepository.load(...)              → LinkFinderRuntime.onStreamsLoadStarted()
 *  - StreamsRepository...publishAddonGroup(g) → LinkFinderRuntime.onGroupPublished(g)
 *  - StreamCardBadgeRow                       → LinkHealthBadge(stream)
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
        )
    }

    val health: StateFlow<Map<String, LinkHealth>> get() = finder.health

    val isEnabled: Boolean get() = LinkFinderSettingsRepository.current().enabled

    fun onStreamsLoadStarted() {
        if (!isEnabled) return
        finder.startSession()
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
}
