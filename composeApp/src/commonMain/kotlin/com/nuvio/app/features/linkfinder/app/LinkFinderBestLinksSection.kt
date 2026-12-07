package com.nuvio.app.features.linkfinder.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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

private const val BEST_LINKS_SHOWN = 3

/**
 * Nuvio LF "Best links" block shown above the stream list: the top ranked links (4K first, then IMAX > HDR > DV >
 * preferred audio > size > measured speed), their checked health, and a "Play best" button.
 * [groups] should be all addon groups (not only the filtered ones) so the ranking is global.
 */
@Composable
internal fun LinkFinderBestLinksSection(
    groups: List<AddonStreamGroup>,
    onPlay: (StreamItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val prefs by LinkFinderSettingsRepository.preferences.collectAsState()
    if (!prefs.enabled) return
    val ranked by LinkFinderRuntime.finder.ranked.collectAsState(initial = emptyList())
    val health by LinkFinderRuntime.health.collectAsState()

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
        checking > 0 -> "Checking $checking link${if (checking == 1) "" else "s"}…"
        checked > 0 -> "$checked link${if (checked == 1) "" else "s"} checked from this device"
        else -> "Ranked by quality"
    }

    val tokens = MaterialTheme.nuvio
    val shape = RoundedCornerShape(12.dp)
    val secondary = tokens.colors.textPrimary.copy(alpha = 0.68f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.colors.surfacePopover)
            .border(tokens.borders.thin, tokens.colors.borderSubtle, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Best links · Smart Link Finder",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = tokens.colors.textPrimary,
                )
                Text(text = status, style = MaterialTheme.typography.labelSmall, color = secondary)
            }
            TextButton(onClick = { onPlay(top.first().second) }) {
                Text("▶ Play best")
            }
        }
        top.forEachIndexed { index, (link, stream) ->
            BestLinkRow(
                rank = index + 1,
                link = link,
                stream = stream,
                preferredLanguages = prefs.preferredLanguages,
                secondary = secondary,
                onClick = { onPlay(stream) },
            )
        }
    }
}

@Composable
private fun BestLinkRow(
    rank: Int,
    link: RankedLink,
    stream: StreamItem,
    preferredLanguages: List<String>,
    secondary: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val features = LinkBadges.features(link.info, preferredLanguages).ifBlank { "Unknown quality" }
    val health = LinkBadges.health(link.health) ?: LinkBadges.seeds(link.info)
    val source = listOfNotNull(
        stream.addonName.takeIf { it.isNotBlank() },
        stream.behaviorHints.filename?.takeIf { it.isNotBlank() }
            ?: stream.title?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: stream.name?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "#$rank",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = tokens.colors.textPrimary,
            modifier = Modifier.width(32.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = features,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (source.isNotBlank()) {
                Text(
                    text = source,
                    style = MaterialTheme.typography.labelSmall,
                    color = secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (health != null) {
            Text(
                text = health,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = tokens.colors.textPrimary,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}
