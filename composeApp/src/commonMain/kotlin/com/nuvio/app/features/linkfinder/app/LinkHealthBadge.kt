package com.nuvio.app.features.linkfinder.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.linkfinder.LinkBadges
import com.nuvio.app.features.linkfinder.ReleaseParser
import com.nuvio.app.features.streams.StreamBadgeChipDefaults
import com.nuvio.app.features.streams.StreamBadgeChipSize
import com.nuvio.app.features.streams.StreamItem

/** "🧲 54 seeds" for torrent streams whose addon text lists seeders; parsed once per stream. */
@Composable
private fun rememberSeedsText(stream: StreamItem, key: String): String? = remember(stream) {
    if (!key.startsWith("btih:")) null
    else stream.toLinkCandidate()?.let { LinkBadges.seeds(ReleaseParser.parse(it)) }
}

/**
 * Chip texts for [stream]: health ("✓ 48.3 Mbps · needs 31", "⚠ 6.1 Mbps", "✗ Dead", "🧲 54 live seeds"…) and, for
 * torrents the trackers had no numbers for, the seed count the addon listed.
 */
@Composable
private fun rememberChipTexts(stream: StreamItem, key: String): List<String> {
    val healthByKey by LinkFinderRuntime.health.collectAsState()
    val health = healthByKey[key]
    val listedSeeds = rememberSeedsText(stream, key)
    return listOfNotNull(
        health?.let(LinkBadges::health),
        listedSeeds.takeIf { health?.seeders == null },
    )
}

/**
 * True when [LinkHealthBadges] would draw something. Stream cards only draw their badge row when it has content,
 * so each app ORs this into its `hasBadges` check (computed as its own value first).
 */
@Composable
internal fun rememberHasLinkHealthBadges(stream: StreamItem): Boolean {
    if (!LinkFinderRuntime.isEnabled) return false
    val key = stream.linkFinderKey ?: return false
    return rememberChipTexts(stream, key).isNotEmpty()
}

/**
 * Smart Link Finder chips for a stream card: measured health and, for torrents, seeders. Styled exactly like the
 * app's file-size badge. Drawn inside the card's badge row.
 */
@Composable
internal fun LinkHealthBadges(stream: StreamItem) {
    if (!LinkFinderRuntime.isEnabled) return
    val key = stream.linkFinderKey ?: return
    rememberChipTexts(stream, key).forEach { LinkFinderChip(it) }
}

@Composable
private fun LinkFinderChip(text: String) {
    val tokens = MaterialTheme.nuvio
    val shape = StreamBadgeChipDefaults.shape
    Box(
        modifier = Modifier
            .height(StreamBadgeChipSize.STREAM.containerHeight)
            .clip(shape)
            .background(tokens.colors.surfacePopover)
            .border(tokens.borders.thin, tokens.colors.borderSubtle, shape)
            .padding(horizontal = StreamBadgeChipDefaults.fileSizeHorizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = StreamBadgeChipDefaults.fileSizeFontSize,
                lineHeight = StreamBadgeChipDefaults.fileSizeLineHeight,
                fontWeight = FontWeight.Bold,
                letterSpacing = StreamBadgeChipDefaults.fileSizeLetterSpacing,
            ),
            color = tokens.colors.textPrimary,
        )
    }
}
