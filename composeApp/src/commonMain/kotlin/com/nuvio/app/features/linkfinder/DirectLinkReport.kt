package com.nuvio.app.features.linkfinder

/** What the checks found on one server (host) for the current title. */
data class HostReport(
    val host: String,
    val total: Int,
    val working: Int,
    val slow: Int,
    val failed: Int,
    val unchecked: Int,
    val bestMbps: Double?,
    /** Why links failed, most frequent first: short reason text → count. */
    val reasons: List<Pair<String, Int>>,
)

/**
 * Splits ranked links into the two "Best links" lists and summarises problems per server.
 * Pure functions so both apps show the same thing.
 */
object DirectLinkReport {

    /** Best [limit] kept direct (HTTP) links, best first. Links found dead are never in [ranked]. */
    fun bestDirect(ranked: List<RankedLink>, limit: Int = 10): List<RankedLink> =
        ranked.filter { it.isKept && it.candidate.kind == LfLinkKind.HTTP }.take(limit)

    /** Best [limit] kept torrents, best first (ranked by quality, then seeds). */
    fun bestTorrents(ranked: List<RankedLink>, limit: Int = 10): List<RankedLink> =
        ranked.filter { it.isKept && it.candidate.kind == LfLinkKind.TORRENT }.take(limit)

    /**
     * One [HostReport] per server among the direct links in [evaluated] (all candidates, rejected ones included).
     * Servers with failures come first, then the busiest ones.
     */
    fun byHost(evaluated: List<RankedLink>): List<HostReport> {
        val direct = evaluated.filter { it.candidate.kind == LfLinkKind.HTTP && !it.candidate.url.isNullOrBlank() }
        return direct
            .groupBy { LinkFinder.hostOf(it.candidate.url!!) }
            .map { (host, links) ->
                var working = 0; var slow = 0; var failed = 0; var unchecked = 0
                val reasons = LinkedHashMap<String, Int>()
                var best: Double? = null
                for (link in links) {
                    val h = link.health
                    when (h.status) {
                        LinkStatus.OK -> working++
                        LinkStatus.SLOW -> slow++
                        LinkStatus.DEAD, LinkStatus.NOT_VIDEO, LinkStatus.TIMEOUT -> {
                            failed++
                            val reason = shortReason(h)
                            reasons[reason] = (reasons[reason] ?: 0) + 1
                        }
                        LinkStatus.UNCHECKED, LinkStatus.CHECKING -> unchecked++
                    }
                    val mbps = h.mbps
                    val currentBest = best
                    if (mbps != null && (currentBest == null || mbps > currentBest)) best = mbps
                }
                HostReport(
                    host = host,
                    total = links.size,
                    working = working,
                    slow = slow,
                    failed = failed,
                    unchecked = unchecked,
                    bestMbps = best,
                    reasons = reasons.entries.sortedByDescending { it.value }.map { it.key to it.value },
                )
            }
            .sortedWith(compareByDescending<HostReport> { it.failed > 0 }.thenByDescending { it.total }.thenBy { it.host })
    }

    /** "hubcloud.mov · 12 links · 3 working · 9 failed (HTTP 400 ×7, Not a video ×2)". */
    fun describe(report: HostReport): String {
        val parts = mutableListOf(report.host, "${report.total} link${plural(report.total)}")
        if (report.working > 0) {
            parts += "${report.working} working" + (report.bestMbps?.let { " (best ${LinkBadges.formatMbps(it)} Mbps)" } ?: "")
        }
        if (report.slow > 0) parts += "${report.slow} slow"
        if (report.failed > 0) {
            parts += "${report.failed} failed (" +
                report.reasons.take(3).joinToString(", ") { (reason, count) -> if (count > 1) "$reason ×$count" else reason } +
                ")"
        }
        if (report.unchecked > 0) parts += "${report.unchecked} not checked"
        return parts.joinToString(" · ")
    }

    /** A short, URL-free reason for a failed link. */
    fun shortReason(health: LinkHealth): String {
        val raw = health.reason?.trim().orEmpty()
        val fallback = when (health.status) {
            LinkStatus.NOT_VIDEO -> "Not a video"
            LinkStatus.TIMEOUT -> "No answer"
            else -> "Dead"
        }
        return when {
            raw.isEmpty() -> fallback
            HttpLinkVerifier.BUSY_PREFIX in raw -> "Busy (" + raw.substringAfter(HttpLinkVerifier.BUSY_PREFIX).trim() + ")"
            health.status == LinkStatus.TIMEOUT -> "No answer"
            raw.startsWith("File too small") -> "File too small"
            raw.contains("://") || raw.length > 40 -> if (health.status == LinkStatus.DEAD) "Connection failed" else fallback
            else -> raw
        }
    }

    private fun plural(count: Int) = if (count == 1) "" else "s"
}
