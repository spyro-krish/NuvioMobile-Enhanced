package com.nuvio.app.features.linkfinder.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.linkfinder.LinkBadges
import com.nuvio.app.features.linkfinder.LinkStatus
import com.nuvio.app.features.linkfinder.RankedLink
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem

/** How many best links are shown as full cards. */
private const val BEST_LINKS_SHOWN = 10

/**
 * Nuvio LF "Best links" block at the top of the stream list: the best [BEST_LINKS_SHOWN] links (4K first, then
 * IMAX > HDR > DV > preferred audio > size > measured speed), each drawn with the app's own full stream card
 * ([card]: name, description, size, seeds, quality badges, health chip) under a rank line, plus "Play best".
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
    val ranked by LinkFinderRuntime.finder.ranked.collectAsState(initial = emptyList())
    val health by LinkFinderRuntime.health.collectAsState()
    val restored by LinkFinderRuntime.restoredCount.collectAsState()
    var expanded by remember { mutableStateOf(true) }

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
    val top: List<Pair<RankedLink, StreamItem>> = ranked
        .mapNotNull { link -> streamsByKey[link.candidate.key]?.let { link to it } }
        .take(BEST_LINKS_SHOWN)
    if (top.isEmpty()) return

    val checking = health.values.count { it.status == LinkStatus.CHECKING }
    val checked = health.values.count { it.status != LinkStatus.CHECKING && it.status != LinkStatus.UNCHECKED }
    val status = when {
        !prefs.verifies -> "Ranked by quality (link checks off)"
        checking > 0 -> "Checking $checking link${plural(checking)}…"
        restored > 0 -> "$checked link${plural(checked)} checked · $restored saved from your last visit"
        checked > 0 -> "$checked link${plural(checked)} checked from this device · saved for 6 h"
        else -> "Ranked by quality"
    }
    val bestPlayable = top.firstOrNull { (_, stream) -> isPlayable(stream) }?.second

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
                    text = "Best ${top.size} links · Smart Link Finder",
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
        if (expanded) {
            Spacer(modifier = Modifier.height(10.dp))
            top.forEachIndexed { index, (link, stream) ->
                Text(
                    text = rankLine(index + 1, link, prefs.preferredLanguages),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = tokens.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                )
                card(stream)
                Spacer(modifier = Modifier.height(10.dp))
            }
            Text(
                text = "All links",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = secondary,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 6.dp),
            )
        }
    }
}

/** "#1 · 4K · IMAX · HDR10+ · DV · Tamil+English · Atmos · 45.4 GB · ✓ 48.3 Mbps". */
private fun rankLine(rank: Int, link: RankedLink, preferredLanguages: List<String>): String {
    val parts = mutableListOf("#$rank")
    LinkBadges.features(link.info, preferredLanguages).takeIf { it.isNotBlank() }?.let(parts::add)
    (LinkBadges.health(link.health) ?: LinkBadges.seeds(link.info))?.let(parts::add)
    return parts.joinToString(" · ")
}

private fun plural(count: Int): String = if (count == 1) "" else "s"
