package com.nuvio.app.features.linkfinder.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.linkfinder.BestLinksTab
import com.nuvio.app.features.linkfinder.DirectCheckProgress
import com.nuvio.app.features.linkfinder.DirectLinkReport
import com.nuvio.app.features.linkfinder.LinkBadges
import com.nuvio.app.features.linkfinder.LinkFinderPreferences
import com.nuvio.app.features.linkfinder.LinkStatus
import com.nuvio.app.features.linkfinder.RankedLink
import com.nuvio.app.features.linkfinder.TorrentCheckProgress
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem

/** How many best links of each kind (direct, torrent) are shown as full cards. */
private const val BEST_PER_KIND = 10

/**
 * Nuvio LF "Best links" block at the top of the stream list:
 *  - the best [BEST_PER_KIND] direct links (every direct link is checked from this device; dead ones are left out),
 *  - the best [BEST_PER_KIND] torrents (ranked by quality, then seeds),
 * each drawn with the app's own full stream card ([card]) under a rank line; plus live check progress,
 * a per-server report of what failed and why, and "Play best".
 *
 * [groups] should be all addon groups (not only the filtered ones) so the ranking is global. [isPlayable] decides
 * which link "Play best" may start.
 */
@Composable
internal fun LinkFinderBestLinksSection(
    groups: List<AddonStreamGroup>,
    isPlayable: (StreamItem) -> Boolean,
    onPlay: (StreamItem) -> Unit,
    modifier: Modifier = Modifier,
    card: @Composable (StreamItem) -> Unit,
) {
    val prefs by LinkFinderSettingsRepository.preferences.collectAsState()
    if (!prefs.enabled) return
    val finder = LinkFinderRuntime.finder
    val ranked by finder.ranked.collectAsState(initial = emptyList())
    val candidates by finder.candidates.collectAsState()
    val health by finder.health.collectAsState()
    val restored by LinkFinderRuntime.restoredCount.collectAsState()
    var expanded by remember { mutableStateOf(true) }
    var showReport by remember { mutableStateOf(false) }

    val streamsByKey = remember(groups) {
        val map = LinkedHashMap<String, StreamItem>()
        groups.forEach { group ->
            group.streams.forEach { stream ->
                val key = stream.linkFinderKey
                if (key != null && key !in map) map[key] = stream
            }
        }
        map
    }
    fun withStreams(links: List<RankedLink>): List<Pair<RankedLink, StreamItem>> =
        links.mapNotNull { link -> streamsByKey[link.candidate.key]?.let { link to it } }

    val visible = ranked.filter { it.candidate.key in streamsByKey }
    val direct = withStreams(DirectLinkReport.bestDirect(visible, BEST_PER_KIND))
    val torrents = if (prefs.includeTorrents) withStreams(DirectLinkReport.bestTorrents(visible, BEST_PER_KIND)) else emptyList()
    if (direct.isEmpty() && torrents.isEmpty()) return

    val progress = remember(candidates, health) { finder.directProgress(candidates, health) }
    val torrentProgress = remember(candidates, health) { finder.torrentProgress(candidates, health) }
    val hostReports = remember(candidates, health, prefs) { DirectLinkReport.byHost(finder.evaluatedNow()) }
    val status = statusLine(prefs, progress, restored)

    // Play best: the best direct link that is confirmed working, else the best torrent, else the best direct link.
    val bestPlayable = direct.firstOrNull { (link, stream) ->
        (link.health.status == LinkStatus.OK || link.health.status == LinkStatus.SLOW) && isPlayable(stream)
    }?.second
        ?: torrents.firstOrNull { (_, stream) -> isPlayable(stream) }?.second
        ?: direct.firstOrNull { (_, stream) -> isPlayable(stream) }?.second

    val tokens = MaterialTheme.nuvio
    val secondary = tokens.colors.textPrimary.copy(alpha = 0.68f)
    val shape = RoundedCornerShape(12.dp)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(tokens.colors.surfacePopover)
                .border(tokens.borders.thin, tokens.colors.borderSubtle, shape)
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Best links · Smart Link Finder",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = tokens.colors.textPrimary,
                )
                Text(text = status, style = MaterialTheme.typography.labelSmall, color = secondary)
            }
            TextButton(onClick = { bestPlayable?.let(onPlay) }, enabled = bestPlayable != null) {
                Text("▶ Play best")
            }
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "Hide" else "Show")
            }
        }
        if (!expanded) return@Column

        val directBlock: @Composable () -> Unit = {
            KindHeader(
                title = "Best ${direct.size} direct link${plural(direct.size)}",
                subtitle = directSubtitle(prefs, progress),
                color = tokens.colors.textPrimary,
                secondary = secondary,
            )
            if (direct.isEmpty()) {
                EmptyLine(
                    text = if (progress.checking > 0) "Still checking direct links…" else "No working direct link for this title.",
                    color = secondary,
                )
            }
            direct.forEachIndexed { index, (link, stream) ->
                key(link.candidate.key) { RankedCard(index + 1, link, stream, prefs, card) }
            }
        }
        val torrentBlock: @Composable () -> Unit = {
            if (prefs.includeTorrents) {
                KindHeader(
                    title = "Best ${torrents.size} torrent${plural(torrents.size)}",
                    subtitle = torrentSubtitle(prefs, torrentProgress),
                    color = tokens.colors.textPrimary,
                    secondary = secondary,
                )
                if (torrents.isEmpty()) EmptyLine(text = "No torrent for this title.", color = secondary)
                torrents.forEachIndexed { index, (link, stream) ->
                    key(link.candidate.key) { RankedCard(index + 1, link, stream, prefs, card) }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        if (prefs.defaultBestLinksTab == BestLinksTab.TORRENTS) {
            torrentBlock(); directBlock()
        } else {
            directBlock(); torrentBlock()
        }

        if (prefs.verifies && hostReports.isNotEmpty()) {
            val failed = hostReports.sumOf { it.failed }
            Text(
                text = "${if (showReport) "▾" else "▸"} Server report · ${hostReports.size} server${plural(hostReports.size)}" +
                    (if (failed > 0) " · $failed link${plural(failed)} with problems" else " · no problems found"),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = tokens.colors.textPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showReport = !showReport }
                    .padding(start = 4.dp, top = 6.dp, bottom = 6.dp),
            )
            if (showReport) {
                hostReports.forEach { report ->
                    Text(
                        text = (if (report.failed > 0 && report.working + report.slow == 0) "✗ " else if (report.failed > 0) "⚠ " else "✓ ") +
                            DirectLinkReport.describe(report),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (report.failed > 0 && report.working + report.slow == 0) secondary.copy(alpha = 0.9f) else secondary,
                        modifier = Modifier.padding(start = 12.dp, bottom = 4.dp),
                    )
                }
            }
        }

        Text(
            text = "All links",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = secondary,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 6.dp),
        )
    }
}

@Composable
private fun KindHeader(title: String, subtitle: String, color: Color, secondary: Color) {
    Column(modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 8.dp)) {
        Text(text = title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = color)
        Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = secondary)
    }
}

@Composable
private fun EmptyLine(text: String, color: Color) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = color,
        modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
    )
}

@Composable
private fun RankedCard(
    rank: Int,
    link: RankedLink,
    stream: StreamItem,
    prefs: LinkFinderPreferences,
    card: @Composable (StreamItem) -> Unit,
) {
    Text(
        text = rankLine(rank, link, prefs.preferredLanguages),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.nuvio.colors.textPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
    )
    card(stream)
    Spacer(modifier = Modifier.height(10.dp))
}

private fun statusLine(prefs: LinkFinderPreferences, p: DirectCheckProgress, restored: Int): String {
    if (!prefs.verifies) return "Ranked by quality (link checks are off in settings)"
    if (p.total == 0) return "No direct links yet · torrents ranked by quality and seeders"
    val head = if (p.checking > 0) "Checking direct links ${p.checked}/${p.total}" else "${p.checked}/${p.total} direct links checked"
    val parts = mutableListOf(head, "${p.working} working")
    if (p.slow > 0) parts += "${p.slow} slow"
    if (p.failed > 0) parts += "${p.failed} failed"
    if (restored > 0) parts += "$restored saved from your last visit"
    return parts.joinToString(" · ")
}

private fun directSubtitle(prefs: LinkFinderPreferences, p: DirectCheckProgress): String = when {
    !prefs.verifies -> "Ranked by quality only"
    prefs.checkAllDirectLinks ->
        "Every direct link is checked from this device; the best ${prefs.verifyTopK} get a speed test " +
            "(${p.speedTested} done) · \"needs\" = speed the file must keep up to play without buffering"
    else -> "The best ${prefs.verifyTopK} are checked and speed-tested from this device"
}

private fun torrentSubtitle(prefs: LinkFinderPreferences, p: TorrentCheckProgress): String = when {
    !prefs.verifies || !prefs.checkTorrentSwarms -> "Ranked by quality, then the seed count the addon listed"
    p.checking > 0 -> "Asking the trackers for live seeders of ${p.checking} torrent${plural(p.checking)}…"
    p.answered > 0 ->
        "Ranked by quality, then live seeders · trackers answered for ${p.answered}/${p.total}" +
            (if (p.weak > 0) " · ${p.weak} with too few seeds moved down" else "")
    else -> "Ranked by quality, then seeders · trackers had no live numbers, addon counts used"
}

/** "#1 · 4K · IMAX · HDR10+ · DV · Tamil+English · Atmos · 45.4 GB · ✓ 48.3 Mbps". */
private fun rankLine(rank: Int, link: RankedLink, preferredLanguages: List<String>): String {
    val parts = mutableListOf("#$rank")
    LinkBadges.features(link.info, preferredLanguages).takeIf { it.isNotBlank() }?.let(parts::add)
    (LinkBadges.health(link.health) ?: LinkBadges.seeds(link.info))?.let(parts::add)
    return parts.joinToString(" · ")
}

private fun plural(count: Int): String = if (count == 1) "" else "s"
