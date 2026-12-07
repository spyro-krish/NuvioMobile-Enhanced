package com.nuvio.app.features.linkfinder

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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

/**
 * Per-title coordinator.
 *
 * - [submit] is called each time an addon/plugin/debrid group of streams arrives (results are incremental).
 * - When verification is on, the best [LinkFinderPreferences.verifyTopK] HTTP links are probed in the background,
 *   at most [LinkFinderPreferences.maxParallelProbes] at a time, within [LinkFinderPreferences.totalBudgetMs].
 *   When a probe finds a dead link, the next best link moves into the top K and is probed (bounded to 2×K probes).
 * - Results are cached per URL for [LinkFinderPreferences.cacheTtlMs] across titles.
 * - [startSession] begins a new title; probes from the previous title are cancelled and can never write into it.
 */
class LinkFinder(
    private val verifier: HttpLinkVerifier,
    private val scope: CoroutineScope,
    private val preferences: () -> LinkFinderPreferences,
    private val clock: () -> Long = monotonicClock(),
    /** Platform gate, e.g. "Verify on Wi-Fi only". Returning false skips probing (ranking still works). */
    private val probingAllowed: () -> Boolean = { true },
) {
    private class Session(val startedAtMs: Long, parallelProbes: Int) {
        val mutex = Mutex()
        val started = HashSet<String>()
        val jobs = ArrayList<Job>()
        val semaphore = Semaphore(parallelProbes.coerceAtLeast(1))
        var probesLaunched = 0
    }

    private val currentSession = MutableStateFlow(Session(clock(), preferences().maxParallelProbes))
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

    /** Kept links, best first; updates as streams arrive and probes finish. */
    val ranked: Flow<List<RankedLink>> = combine(_candidates, _health) { candidates, health ->
        rank(candidates, health, preferences())
    }

    /** Snapshot of [ranked]. */
    fun rankedNow(): List<RankedLink> = rank(_candidates.value, _health.value, preferences())

    /** Every candidate with its verdict, including rejected ones (for "why is this hidden" UI). */
    fun evaluatedNow(): List<RankedLink> {
        val prefs = preferences()
        val health = _health.value
        return _candidates.value.map { (candidate, info) ->
            PreferenceRanker.evaluate(candidate, info, health[candidate.key] ?: LinkHealth.Unchecked, prefs)
        }
    }

    fun startSession() {
        val old = currentSession.value
        currentSession.value = Session(clock(), preferences().maxParallelProbes)
        _candidates.value = emptyList()
        _health.value = emptyMap()
        primed.value = emptyMap()
        scope.launch { old.mutex.withLock { old.jobs.forEach { it.cancel() } } }
    }

    /**
     * Reuse earlier verification results for the current title: [healthByKey] (candidate key → health) is applied
     * to matching candidates as they arrive, and those links are not probed again. Call right after [startSession].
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

    /** Re-evaluate what to probe (e.g. after preferences change or connectivity returns). */
    fun refresh() = requestScheduling()

    /**
     * Suspends until no probe is running or about to start, or until [timeoutMs] passes.
     * Returns true when everything settled in time. Autoplay calls this before picking.
     */
    suspend fun awaitSettled(timeoutMs: Long): Boolean = withTimeoutOrNull(timeoutMs) {
        combine(pendingSchedules, _health) { pending, health ->
            pending == 0 && health.values.none { it.status == LinkStatus.CHECKING }
        }.first { it }
    } ?: false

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

            val targets = rank(_candidates.value, _health.value, prefs).asSequence()
                .filter {
                    it.candidate.kind == LfLinkKind.HTTP && it.candidate.probeAllowed && !it.candidate.url.isNullOrBlank()
                }
                .take(prefs.verifyTopK)
                .filter { it.candidate.key !in session.started }
                // Already known (restored from the cache): counts toward the top K, never re-probed.
                .filter { (_health.value[it.candidate.key]?.status ?: LinkStatus.UNCHECKED) == LinkStatus.UNCHECKED }
                .toList()

            for (target in targets) {
                if (session.probesLaunched >= prefs.verifyTopK * 2) break
                val key = target.candidate.key
                val url = target.candidate.url ?: continue
                session.started += key

                val cached = cacheMutex.withLock { cache[url] }
                    ?.takeIf { clock() - it.checkedAtMs <= prefs.cacheTtlMs }
                if (cached != null) {
                    _health.update { it + (key to cached) }
                    continue
                }

                session.probesLaunched++
                _health.update { it + (key to LinkHealth(LinkStatus.CHECKING)) }
                session.jobs += scope.launch {
                    val result = session.semaphore.withPermit {
                        if (currentSession.value !== session) return@withPermit null
                        if (clock() - session.startedAtMs > prefs.totalBudgetMs) {
                            LinkHealth.Unchecked
                        } else {
                            verifier.verify(target.candidate, target.info, prefs)
                        }
                    } ?: return@launch
                    if (currentSession.value !== session) return@launch
                    _health.update { it + (key to result) }
                    if (result.status != LinkStatus.UNCHECKED) {
                        cacheMutex.withLock { cache[url] = result }
                    }
                    if (result.isFailed) requestScheduling() // let the next best link move up and get checked
                }
            }
        }
    }

    companion object {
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
    }
}

/** Milliseconds from an arbitrary origin, monotonic (not wall-clock). */
fun monotonicClock(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}
