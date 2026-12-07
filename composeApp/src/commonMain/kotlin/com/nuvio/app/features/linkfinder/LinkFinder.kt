package com.nuvio.app.features.linkfinder

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** A candidate with its release info parsed once. */
data class ParsedCandidate(val candidate: LinkCandidate, val info: ReleaseInfo)

/** Live progress of the direct-link checks for the current title. */
data class DirectCheckProgress(
    val total: Int,
    val checked: Int,
    val working: Int,
    val slow: Int,
    val failed: Int,
    val checking: Int,
    val speedTested: Int,
)

/** Live progress of the torrent swarm checks (tracker scrapes) for the current title. */
data class TorrentCheckProgress(
    val total: Int,
    /** Torrents a tracker answered for. */
    val answered: Int,
    val healthy: Int,
    val weak: Int,
    val checking: Int,
    /** Asked, but no tracker had numbers for it (the addon's seed count is used). */
    val noAnswer: Int,
)

/**
 * Per-title coordinator.
 *
 * - [submit] is called each time an addon/plugin/debrid group of streams arrives (results are incremental).
 * - Verification has two phases (see [LinkFinderPreferences]):
 *   1. speed test — the best [LinkFinderPreferences.verifyTopK] working direct links get a full sample;
 *   2. quick check — with [LinkFinderPreferences.checkAllDirectLinks], every other direct link gets a tiny request
 *      that proves it is alive and a real video (best-ranked first).
 *   When a check finds a dead link, the next best link moves up and gets speed-tested.
 * - At most [LinkFinderPreferences.maxParallelProbes] checks run at once, and at most
 *   [LinkFinderPreferences.maxPerHost] against one host; HTTP 429/503 ("busy") is retried twice with backoff.
 * - Results are cached per URL for [LinkFinderPreferences.cacheTtlMs] across titles; [prime] restores results saved
 *   on the device (see [BestLinksCache]).
 * - [startSession] begins a new title; checks from the previous title are cancelled and can never write into it.
 */
class LinkFinder(
    private val verifier: HttpLinkVerifier,
    private val scope: CoroutineScope,
    private val preferences: () -> LinkFinderPreferences,
    private val clock: () -> Long = monotonicClock(),
    /** Platform gate, e.g. "Verify on Wi-Fi only". Returning false skips probing (ranking still works). */
    private val probingAllowed: () -> Boolean = { true },
    /** Live torrent swarm check (UDP trackers). Null = torrents are ranked by the addon's seed count only. */
    private val swarmScraper: TrackerScraper? = null,
) {
    private class Session(
        val startedAtMs: Long,
        parallelProbes: Int,
        val perHost: Int,
        val runtimeSec: Int?,
    ) {
        val mutex = Mutex()
        val quickStarted = HashSet<String>()
        val speedStarted = HashSet<String>()
        val swarmStarted = HashSet<String>()
        val jobs = ArrayList<Job>()
        val semaphore = Semaphore(parallelProbes.coerceAtLeast(1))
        val hostSemaphores = HashMap<String, Semaphore>()
        var probesLaunched = 0

        fun hostSemaphore(host: String): Semaphore =
            hostSemaphores.getOrPut(host) { Semaphore(perHost.coerceAtLeast(1)) }
    }

    private val currentSession = MutableStateFlow(newSession(null))
    private val _candidates = MutableStateFlow<List<ParsedCandidate>>(emptyList())
    private val _health = MutableStateFlow<Map<String, LinkHealth>>(emptyMap())
    private val pendingSchedules = MutableStateFlow(0)
    private val cacheMutex = Mutex()
    private val cache = HashMap<String, LinkHealth>()

    /** Results restored for the current title (e.g. from [BestLinksCache]), keyed by candidate key. */
    private val primed = MutableStateFlow<Map<String, LinkHealth>>(emptyMap())

    val candidates: StateFlow<List<ParsedCandidate>> = _candidates.asStateFlow()

    /** Verification state per candidate key. Missing key = not checked. */
    val health: StateFlow<Map<String, LinkHealth>> = _health.asStateFlow()

    /** Kept links, best first; updates as streams arrive and checks finish. */
    val ranked: Flow<List<RankedLink>> = combine(_candidates, _health) { candidates, health ->
        rank(candidates, health, preferences())
    }

    /** Snapshot of [ranked]. */
    fun rankedNow(): List<RankedLink> = rank(_candidates.value, _health.value, preferences())

    /** Every candidate with its verdict, including rejected ones (for the issues report). */
    fun evaluatedNow(): List<RankedLink> {
        val prefs = preferences()
        val health = _health.value
        return _candidates.value.map { (candidate, info) ->
            PreferenceRanker.evaluate(candidate, info, health[candidate.key] ?: LinkHealth.Unchecked, prefs)
        }
    }

    /** Progress of the direct-link checks (counts over probe-able HTTP candidates). */
    fun directProgress(
        candidates: List<ParsedCandidate> = _candidates.value,
        health: Map<String, LinkHealth> = _health.value,
    ): DirectCheckProgress {
        val direct = candidates.filter { it.candidate.kind == LfLinkKind.HTTP && it.candidate.probeAllowed }
        var checked = 0; var working = 0; var slow = 0; var failed = 0; var checking = 0; var speed = 0
        for (parsed in direct) {
            val h = health[parsed.candidate.key] ?: continue
            when (h.status) {
                LinkStatus.CHECKING -> checking++
                LinkStatus.UNCHECKED -> Unit
                LinkStatus.OK -> { checked++; working++ }
                LinkStatus.SLOW -> { checked++; slow++ }
                LinkStatus.DEAD, LinkStatus.NOT_VIDEO, LinkStatus.TIMEOUT -> { checked++; failed++ }
            }
            if (h.speedTested && (h.status == LinkStatus.OK || h.status == LinkStatus.SLOW)) speed++
        }
        return DirectCheckProgress(direct.size, checked, working, slow, failed, checking, speed)
    }

    /** Progress of the torrent swarm checks. */
    fun torrentProgress(
        candidates: List<ParsedCandidate> = _candidates.value,
        health: Map<String, LinkHealth> = _health.value,
    ): TorrentCheckProgress {
        val torrents = candidates.filter { it.candidate.kind == LfLinkKind.TORRENT }
        var answered = 0; var healthy = 0; var weak = 0; var checking = 0; var noAnswer = 0
        for (parsed in torrents) {
            val h = health[parsed.candidate.key] ?: continue
            when {
                h.status == LinkStatus.CHECKING -> checking++
                h.seeders != null -> {
                    answered++
                    if (h.status == LinkStatus.SLOW) weak++ else healthy++
                }
                h.reason == NO_TRACKER_ANSWER -> noAnswer++
            }
        }
        return TorrentCheckProgress(torrents.size, answered, healthy, weak, checking, noAnswer)
    }

    /** [runtimeSec] = the title's runtime, used to work out the speed each file needs (see [PlaybackMath]). */
    fun startSession(runtimeSec: Int? = null) {
        val old = currentSession.value
        currentSession.value = newSession(runtimeSec)
        _candidates.value = emptyList()
        _health.value = emptyMap()
        primed.value = emptyMap()
        scope.launch { old.mutex.withLock { old.jobs.forEach { it.cancel() } } }
    }

    /**
     * Reuse earlier verification results for the current title: [healthByKey] (candidate key → health) is applied
     * to matching candidates as they arrive, and those links are not checked again. Call right after [startSession].
     */
    fun prime(healthByKey: Map<String, LinkHealth>) {
        val now = clock()
        val restored = healthByKey
            .filterValues { it.status != LinkStatus.UNCHECKED && it.status != LinkStatus.CHECKING }
            .mapValues { (_, health) -> health.copy(checkedAtMs = now) }
        primed.value = restored
        if (restored.isEmpty()) return
        val present = _candidates.value.mapNotNull { parsed ->
            restored[parsed.candidate.key]?.let { parsed.candidate.key to it }
        }
        if (present.isNotEmpty()) _health.update { current -> current + present.filter { (key, _) -> key !in current } }
    }

    /** How many results were restored for the current title. */
    val primedCount: Int get() = primed.value.size

    fun submit(newCandidates: List<LinkCandidate>) {
        if (newCandidates.isEmpty()) return
        _candidates.update { existing ->
            val keys = existing.mapTo(HashSet()) { it.candidate.key }
            existing + newCandidates.filter { keys.add(it.key) }.map { ParsedCandidate(it, ReleaseParser.parse(it)) }
        }
        val restored = primed.value
        if (restored.isNotEmpty()) {
            val hits = newCandidates.mapNotNull { candidate -> restored[candidate.key]?.let { candidate.key to it } }
            if (hits.isNotEmpty()) _health.update { current -> current + hits.filter { (key, _) -> key !in current } }
        }
        requestScheduling()
    }

    /** Re-evaluate what to check (e.g. after preferences change or connectivity returns). */
    fun refresh() = requestScheduling()

    /**
     * Suspends until no check is running or about to start, or until [timeoutMs] passes.
     * Returns true when everything settled in time. Autoplay calls this before picking.
     */
    suspend fun awaitSettled(timeoutMs: Long): Boolean = withTimeoutOrNull(timeoutMs) {
        combine(pendingSchedules, _health) { pending, health ->
            pending == 0 && health.values.none { it.status == LinkStatus.CHECKING }
        }.first { it }
    } ?: false

    private fun newSession(runtimeSec: Int?): Session {
        val prefs = preferences()
        return Session(clock(), prefs.maxParallelProbes, prefs.maxPerHost, runtimeSec)
    }

    private fun requestScheduling() {
        val prefs = preferences()
        if (!prefs.verifies) return
        val session = currentSession.value
        pendingSchedules.update { it + 1 }
        scope.launch {
            try {
                scheduleProbes(session, prefs)
            } finally {
                pendingSchedules.update { it - 1 }
            }
        }
    }

    private suspend fun scheduleProbes(session: Session, prefs: LinkFinderPreferences) {
        session.mutex.withLock {
            if (currentSession.value !== session) return
            if (!probingAllowed()) return
            if (clock() - session.startedAtMs > prefs.totalBudgetMs) return

            val health = _health.value
            val direct = rank(_candidates.value, health, prefs).filter {
                it.candidate.kind == LfLinkKind.HTTP && it.candidate.probeAllowed && !it.candidate.url.isNullOrBlank()
            }

            // Phase 2 first: the best K kept direct links that are unchecked or only quick-checked get a speed test.
            val speedTargets = direct.take(prefs.verifyTopK).filter { link ->
                val h = health[link.candidate.key]
                val needsSpeed = h == null || h.status == LinkStatus.UNCHECKED ||
                    (h.status == LinkStatus.OK && !h.speedTested)
                needsSpeed && link.candidate.key !in session.speedStarted
            }
            // Phase 1: every other kept direct link that nobody has looked at yet gets a quick check.
            val speedKeys = speedTargets.mapTo(HashSet()) { it.candidate.key }
            val quickTargets = if (prefs.checkAllDirectLinks) {
                direct.filter { link ->
                    val key = link.candidate.key
                    key !in speedKeys && key !in session.quickStarted && key !in session.speedStarted &&
                        (health[key]?.status ?: LinkStatus.UNCHECKED) == LinkStatus.UNCHECKED
                }
            } else {
                emptyList()
            }

            for ((target, quick) in speedTargets.map { it to false } + quickTargets.map { it to true }) {
                if (session.probesLaunched >= prefs.maxChecksPerTitle) break
                val key = target.candidate.key
                val url = target.candidate.url ?: continue
                if (quick) session.quickStarted += key else session.speedStarted += key

                val cached = cacheMutex.withLock { cache[url] }
                    ?.takeIf { clock() - it.checkedAtMs <= prefs.cacheTtlMs }
                    ?.takeIf { quick || it.speedTested || it.isFailed }
                if (cached != null) {
                    _health.update { it + (key to cached) }
                    continue
                }

                session.probesLaunched++
                val previous = health[key]
                if (previous == null || previous.status == LinkStatus.UNCHECKED) {
                    _health.update { it + (key to LinkHealth(LinkStatus.CHECKING)) }
                }
                val hostSemaphore = session.hostSemaphore(hostOf(url))
                session.jobs += scope.launch {
                    val result = hostSemaphore.withPermit {
                        session.semaphore.withPermit {
                            if (currentSession.value !== session) return@withPermit null
                            if (clock() - session.startedAtMs > prefs.totalBudgetMs) {
                                previous ?: LinkHealth.Unchecked
                            } else {
                                verifyWithRetry(target, prefs, quick)
                            }
                        }
                    } ?: return@launch
                    if (currentSession.value !== session) return@launch
                    _health.update { it + (key to result) }
                    if (result.status != LinkStatus.UNCHECKED) {
                        cacheMutex.withLock { cache[url] = result }
                    }
                    requestScheduling() // re-plan: a dead link lets the next best move up; a quick OK may need speed
                }
            }

            scheduleSwarmCheck(session, prefs, health)
        }
    }

    /**
     * Torrents: one batched tracker scrape for every torrent not asked yet (all trackers in parallel, up to 70
     * hashes per request). Must be called with the session lock held.
     */
    private suspend fun scheduleSwarmCheck(session: Session, prefs: LinkFinderPreferences, health: Map<String, LinkHealth>) {
        val scraper = swarmScraper ?: return
        if (!prefs.checkTorrentSwarms || !prefs.includeTorrents) return
        val targets = _candidates.value.filter { (candidate, _) ->
            candidate.kind == LfLinkKind.TORRENT &&
                candidate.key !in session.swarmStarted &&
                (health[candidate.key]?.status ?: LinkStatus.UNCHECKED) == LinkStatus.UNCHECKED &&
                UdpTrackerProtocol.hexToBytes(candidate.infoHash.orEmpty()) != null
        }
        if (targets.isEmpty()) return
        targets.forEach { session.swarmStarted += it.candidate.key }

        // Reuse answers from the last 30 minutes (same torrent on another title/episode).
        val now = clock()
        val fromCache = cacheMutex.withLock {
            targets.mapNotNull { parsed ->
                cache[swarmCacheKey(parsed.candidate.infoHash!!)]
                    ?.takeIf { now - it.checkedAtMs <= prefs.cacheTtlMs }
                    ?.let { parsed.candidate.key to withSeedVerdict(it, parsed.info, prefs) }
            }
        }
        if (fromCache.isNotEmpty()) _health.update { it + fromCache }
        val cachedKeys = fromCache.mapTo(HashSet()) { it.first }
        val toAsk = targets.filter { it.candidate.key !in cachedKeys }
        if (toAsk.isEmpty()) return

        _health.update { current -> current + toAsk.map { it.candidate.key to LinkHealth(LinkStatus.CHECKING) } }
        val trackers = (TrackerScraper.DEFAULT_TRACKERS + mostListedTrackers(toAsk, limit = 4)).distinct()
        session.jobs += scope.launch {
            val stats = try {
                scraper.scrape(toAsk.map { it.candidate.infoHash!! }, trackers)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Throwable) {
                emptyMap()
            }
            if (currentSession.value !== session) return@launch
            val checkedAt = clock()
            val results = toAsk.associate { parsed ->
                val hash = parsed.candidate.infoHash!!.lowercase()
                val swarm = stats[hash]?.takeIf { it.seeders > 0 }
                val result = if (swarm != null) {
                    withSeedVerdict(
                        LinkHealth(LinkStatus.OK, seeders = swarm.seeders, leechers = swarm.leechers, checkedAtMs = checkedAt),
                        parsed.info,
                        prefs,
                    )
                } else {
                    // Like the old aggregator: no tracker numbers (or only zeros) → keep the addon's seed count.
                    LinkHealth(LinkStatus.UNCHECKED, reason = NO_TRACKER_ANSWER, checkedAtMs = checkedAt)
                }
                parsed.candidate.key to result
            }
            _health.update { it + results }
            cacheMutex.withLock {
                toAsk.forEach { parsed ->
                    val result = results[parsed.candidate.key]
                    if (result?.seeders != null) cache[swarmCacheKey(parsed.candidate.infoHash!!)] = result
                }
            }
        }
    }

    private fun withSeedVerdict(health: LinkHealth, info: ReleaseInfo, prefs: LinkFinderPreferences): LinkHealth {
        val seeders = health.seeders ?: return health
        val minimum = if (info.resolution == LfResolution.UHD2160) prefs.minSeeds4k else prefs.minSeeds1080
        return if (seeders >= minimum) {
            health.copy(status = LinkStatus.OK, reason = null)
        } else {
            health.copy(status = LinkStatus.SLOW, reason = "Only $seeders live seed${if (seeders == 1) "" else "s"} (needs $minimum)")
        }
    }

    private fun mostListedTrackers(torrents: List<ParsedCandidate>, limit: Int): List<String> =
        torrents.flatMap { it.candidate.trackers }
            .filter { UdpTrackerProtocol.parseUdpTracker(it) != null }
            .groupingBy { it.trim().removePrefix("tracker:") }
            .eachCount()
            .entries.sortedByDescending { it.value }
            .take(limit)
            .map { it.key }

    private suspend fun verifyWithRetry(target: RankedLink, prefs: LinkFinderPreferences, quick: Boolean): LinkHealth {
        var attempt = 0
        val runtimeSec = currentSession.value.runtimeSec
        while (true) {
            val result = verifier.verify(target.candidate, target.info, prefs, quick, runtimeSec)
            if (!HttpLinkVerifier.isBusy(result) || attempt >= MAX_BUSY_RETRIES) return result
            attempt++
            delay(BUSY_BACKOFF_MS * attempt)
        }
    }

    companion object {
        private const val MAX_BUSY_RETRIES = 2
        private const val BUSY_BACKOFF_MS = 2_500L

        /** Reason on a torrent whose trackers had no numbers (its listed seed count is used instead). */
        const val NO_TRACKER_ANSWER = "Trackers had no live numbers"

        private fun swarmCacheKey(infoHash: String) = "swarm:" + infoHash.lowercase()

        fun rank(
            candidates: List<ParsedCandidate>,
            health: Map<String, LinkHealth>,
            prefs: LinkFinderPreferences,
        ): List<RankedLink> = PreferenceRanker.rank(
            candidates.map { (candidate, info) ->
                PreferenceRanker.evaluate(candidate, info, health[candidate.key] ?: LinkHealth.Unchecked, prefs)
            },
            prefs,
        )

        /** "https://a.b.example.com:8443/x" → "a.b.example.com". */
        fun hostOf(url: String): String =
            url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':').lowercase()
    }
}

/** Milliseconds from an arbitrary origin, monotonic (not wall-clock). */
fun monotonicClock(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}
