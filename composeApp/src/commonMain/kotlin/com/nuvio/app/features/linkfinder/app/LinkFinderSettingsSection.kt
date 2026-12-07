package com.nuvio.app.features.linkfinder.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.linkfinder.BestLinksTab
import com.nuvio.app.features.linkfinder.LinkFinderMode
import com.nuvio.app.features.settings.SettingsChoiceDialog
import com.nuvio.app.features.settings.SettingsGroup
import com.nuvio.app.features.settings.SettingsGroupDivider
import com.nuvio.app.features.settings.SettingsNavigationRow
import com.nuvio.app.features.settings.SettingsSection
import com.nuvio.app.features.settings.SettingsSwitchRow

/** Language choices offered in settings (lowercase names, matched against release info). */
private val LANGUAGE_CHOICES: List<List<String>> = listOf(
    listOf("tamil", "english"),
    listOf("tamil"),
    listOf("english"),
    listOf("hindi", "english"),
    listOf("telugu", "english"),
    listOf("malayalam", "english"),
    listOf("kannada", "english"),
    emptyList(),
)

/** Modes offered now; RANK_VERIFY_AUTOPLAY appears once autoplay is wired in. */
private val MODE_CHOICES = listOf(LinkFinderMode.RANK_AND_VERIFY, LinkFinderMode.RANK_ONLY, LinkFinderMode.OFF)

private fun modeLabel(mode: LinkFinderMode): String = when (mode) {
    LinkFinderMode.OFF -> "Off"
    LinkFinderMode.RANK_ONLY -> "Rank only"
    LinkFinderMode.RANK_AND_VERIFY -> "Rank + check links"
    LinkFinderMode.RANK_VERIFY_AUTOPLAY -> "Rank + check + autoplay best"
}

private fun modeDescription(mode: LinkFinderMode): String = when (mode) {
    LinkFinderMode.OFF -> "Nuvio behaves exactly as before."
    LinkFinderMode.RANK_ONLY -> "Ranks links by 4K > IMAX > HDR > Dolby Vision > audio > size. No network checks."
    LinkFinderMode.RANK_AND_VERIFY ->
        "Also checks every direct link from this device (dead ones disappear), speed-tests the best against the " +
            "speed each file needs to play without buffering, and asks the torrent trackers for live seeders."
    LinkFinderMode.RANK_VERIFY_AUTOPLAY -> "Also starts the best checked link automatically."
}

private fun languagesLabel(languages: List<String>): String =
    if (languages.isEmpty()) "No preference" else languages.joinToString(" + ") { it.replaceFirstChar(Char::uppercaseChar) }

private fun mbpsLabel(value: Double): String = "${value.toInt()} Mbps"

/** Nuvio LF settings block, shown at the top of Settings → Playback → Stream selection. */
@Composable
internal fun LinkFinderSettingsSection(isTablet: Boolean) {
    val prefs by LinkFinderSettingsRepository.preferences.collectAsState()
    var showMode by remember { mutableStateOf(false) }
    var showLanguages by remember { mutableStateOf(false) }
    var show4kSpeed by remember { mutableStateOf(false) }
    var show1080Speed by remember { mutableStateOf(false) }
    var showTopK by remember { mutableStateOf(false) }
    var showFirst by remember { mutableStateOf(false) }
    val active = prefs.enabled

    SettingsSection(title = "Smart Link Finder (Nuvio LF)", isTablet = isTablet) {
        SettingsGroup(isTablet = isTablet) {
            SettingsNavigationRow(
                title = "Mode",
                description = "${modeLabel(prefs.mode)} — ${modeDescription(prefs.mode)}",
                isTablet = isTablet,
                onClick = { showMode = true },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsNavigationRow(
                title = "Preferred audio languages",
                description = languagesLabel(prefs.preferredLanguages),
                enabled = active,
                isTablet = isTablet,
                onClick = { showLanguages = true },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = "Include torrent links",
                description = "Rank P2P links by seeders next to direct links. Torrents below the seed minimum go to the bottom.",
                checked = prefs.includeTorrents,
                enabled = active,
                isTablet = isTablet,
                onCheckedChange = { value -> LinkFinderSettingsRepository.update { it.copy(includeTorrents = value) } },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = "Hide links with unknown quality",
                description = "Drop links whose name, description, file name and URL don't say 4K or 1080p.",
                checked = prefs.dropUnknownResolution,
                enabled = active,
                isTablet = isTablet,
                onCheckedChange = { value -> LinkFinderSettingsRepository.update { it.copy(dropUnknownResolution = value) } },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsNavigationRow(
                title = "Minimum speed for 4K",
                description = "${mbpsLabel(prefs.minMbps4k)} — slower 4K links are marked ⚠ and moved down",
                enabled = active && prefs.verifies,
                isTablet = isTablet,
                onClick = { show4kSpeed = true },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsNavigationRow(
                title = "Minimum speed for 1080p",
                description = mbpsLabel(prefs.minMbps1080),
                enabled = active && prefs.verifies,
                isTablet = isTablet,
                onClick = { show1080Speed = true },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = "Check every direct link",
                description = "A tiny 64 KB request per link (${prefs.maxParallelProbes} at a time, at most " +
                    "${prefs.maxPerHost} per server) proves it is alive and a real video. Dead links disappear and " +
                    "the next best moves up. Off: only the best are checked.",
                checked = prefs.checkAllDirectLinks,
                enabled = active && prefs.verifies,
                isTablet = isTablet,
                onCheckedChange = { value -> LinkFinderSettingsRepository.update { it.copy(checkAllDirectLinks = value) } },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsNavigationRow(
                title = "Speed-test the best",
                description = "Best ${prefs.verifyTopK} working direct links: up to " +
                    "${prefs.probeBytes4k / (1024 * 1024)} MB (4K) / ${prefs.probeBytes1080 / (1024 * 1024)} MB (1080p) " +
                    "or ${prefs.speedTestWindowMs / 1000} s each, compared with the speed the file needs to play " +
                    "without buffering (its bitrate + 15 %)",
                enabled = active && prefs.verifies,
                isTablet = isTablet,
                onClick = { showTopK = true },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = "Check torrents live",
                description = "Ask the public torrent trackers how many seeders each torrent has right now, instead " +
                    "of trusting the number the addon printed. Torrents under ${prefs.minSeeds4k} live seeds (4K) / " +
                    "${prefs.minSeeds1080} (1080p) move down.",
                checked = prefs.checkTorrentSwarms,
                enabled = active && prefs.verifies && prefs.includeTorrents,
                isTablet = isTablet,
                onCheckedChange = { value -> LinkFinderSettingsRepository.update { it.copy(checkTorrentSwarms = value) } },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsNavigationRow(
                title = "Show first in Best links",
                description = if (prefs.defaultBestLinksTab == BestLinksTab.TORRENTS) "Best 10 torrents" else "Best 10 direct links",
                enabled = active && prefs.includeTorrents,
                isTablet = isTablet,
                onClick = { showFirst = true },
            )
            SettingsGroupDivider(isTablet = isTablet)
            var cacheCleared by remember { mutableStateOf(false) }
            SettingsNavigationRow(
                title = "Saved best links",
                description = if (cacheCleared) {
                    "Cleared. Titles will be checked again next time you open them."
                } else {
                    "The best 20 direct links and 20 torrents of each title are remembered on this device for 6 hours, " +
                        "so reopening a title is instant and doesn't re-download samples. Tap to clear."
                },
                enabled = active,
                isTablet = isTablet,
                onClick = {
                    LinkFinderRuntime.clearCache()
                    cacheCleared = true
                },
            )
        }
    }

    if (showMode) {
        SettingsChoiceDialog(
            title = "Smart Link Finder mode",
            options = MODE_CHOICES,
            selected = prefs.mode,
            label = { modeLabel(it) },
            description = { modeDescription(it) },
            onSelect = { mode ->
                LinkFinderSettingsRepository.update { it.copy(mode = mode) }
                showMode = false
            },
            onDismiss = { showMode = false },
        )
    }
    if (showLanguages) {
        SettingsChoiceDialog(
            title = "Preferred audio languages",
            options = LANGUAGE_CHOICES,
            selected = LANGUAGE_CHOICES.firstOrNull { it == prefs.preferredLanguages } ?: prefs.preferredLanguages,
            label = { languagesLabel(it) },
            onSelect = { languages ->
                LinkFinderSettingsRepository.update { it.copy(preferredLanguages = languages) }
                showLanguages = false
            },
            onDismiss = { showLanguages = false },
        )
    }
    if (show4kSpeed) {
        SettingsChoiceDialog(
            title = "Minimum speed for 4K",
            options = listOf(15.0, 25.0, 35.0, 50.0, 80.0),
            selected = prefs.minMbps4k,
            label = { mbpsLabel(it) },
            onSelect = { value ->
                LinkFinderSettingsRepository.update { it.copy(minMbps4k = value) }
                show4kSpeed = false
            },
            onDismiss = { show4kSpeed = false },
        )
    }
    if (show1080Speed) {
        SettingsChoiceDialog(
            title = "Minimum speed for 1080p",
            options = listOf(4.0, 8.0, 12.0, 20.0),
            selected = prefs.minMbps1080,
            label = { mbpsLabel(it) },
            onSelect = { value ->
                LinkFinderSettingsRepository.update { it.copy(minMbps1080 = value) }
                show1080Speed = false
            },
            onDismiss = { show1080Speed = false },
        )
    }
    if (showTopK) {
        SettingsChoiceDialog(
            title = "Speed-test the best",
            options = listOf(10, 15, 25, 50),
            selected = prefs.verifyTopK,
            label = { "Best $it direct links" },
            description = { count ->
                val mb = count * prefs.probeBytes4k / (1024 * 1024)
                "Up to about $mb MB per 4K title" + if (count >= 25) " · more data, more accurate order" else ""
            },
            onSelect = { count ->
                LinkFinderSettingsRepository.update { it.copy(verifyTopK = count) }
                showTopK = false
            },
            onDismiss = { showTopK = false },
        )
    }
    if (showFirst) {
        SettingsChoiceDialog(
            title = "Show first in Best links",
            options = listOf(BestLinksTab.DIRECT, BestLinksTab.TORRENTS),
            selected = if (prefs.defaultBestLinksTab == BestLinksTab.TORRENTS) BestLinksTab.TORRENTS else BestLinksTab.DIRECT,
            label = { if (it == BestLinksTab.TORRENTS) "Best 10 torrents" else "Best 10 direct links" },
            onSelect = { tab ->
                LinkFinderSettingsRepository.update { it.copy(defaultBestLinksTab = tab) }
                showFirst = false
            },
            onDismiss = { showFirst = false },
        )
    }
}
