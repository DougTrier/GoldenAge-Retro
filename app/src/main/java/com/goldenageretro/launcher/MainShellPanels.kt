/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.goldenageretro.launcher.appearance.AppearancePage
import com.goldenageretro.launcher.backup.BackupPage
import com.goldenageretro.launcher.bios.BiosPage
import com.goldenageretro.launcher.capture.RecordingsPage
import com.goldenageretro.launcher.custom.CustomProviderPage
import com.goldenageretro.launcher.graphics.GraphicsPage
import com.goldenageretro.launcher.keys.RetroAchievementsPage
import com.goldenageretro.launcher.keys.SteamPage
import com.goldenageretro.launcher.launch.EmulatorsHubPage
import com.goldenageretro.launcher.scrape.ScraperPage
import com.goldenageretro.launcher.share.SharePage
import com.goldenageretro.launcher.storage.StoragePage
import com.goldenageretro.launcher.transfer.TransferScreen
import com.goldenageretro.launcher.update.UpdatePage
import com.goldenageretro.persistence.LibraryClear
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import com.goldenageretro.launcher.bios.BiosPage
import com.goldenageretro.launcher.graphics.GraphicsPage
import com.goldenageretro.launcher.keys.RetroAchievementsPage
import com.goldenageretro.launcher.keys.SteamPage
import com.goldenageretro.launcher.launch.EmulatorsHubPage
import com.goldenageretro.launcher.scrape.ScraperPage
import com.goldenageretro.launcher.share.SharePage
import com.goldenageretro.launcher.storage.StoragePage

/** Header navigation tab shared across the top launcher bar. */
@Composable
internal fun HeaderTab(
    label: String,
    theme: Theme,
    role: Page,
    page: Page,
    narrow: Boolean,
    themeLabel: ThemeLabel,
    onClick: () -> Unit,
) {
    val current = role == page
    var focused by remember { mutableStateOf(false) }
    val style = theme.element(ThemeElement.TAB)
    val shown = theme.label(themeLabel) ?: label
    val ink = if (current || focused) theme.color(ColorRole.FOCUS) else style.content ?: theme.color(ColorRole.TEXT)
    val unit = rememberHeaderUnit(role)
    Column(
        Modifier.onSizeChanged { unit(it.height) }.onFocusChanged { focused = it.isFocused }
            .semantics { selected = current; if (shown != label) contentDescription = label }
            .clickable(role = Role.Tab, onClick = onClick)
            .defaultMinSize(minHeight = style.height?.dp ?: theme.metric(MetricRole.COMPACT).dp)
            .then(if (style.fill != null) Modifier.background(Color(style.fill!!), elementShape(theme,
                style.round)) else Modifier)
            .padding(horizontal = if (narrow) 4.dp else theme.tight() / 3),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Copy(shown, theme, ink = ink, weight = if (current) 600 else null, maxLines = 1,
            scale = if (narrow) NARROW_TAB else 1f)
        Box(Modifier.padding(top = 2.dp).height(3.dp).width(if (current ||
            focused) 32.dp else 0.dp).background(theme.ink(ColorRole.FOCUS)))
    }
}

/** One Settings section shown in place in the Manual workspace's Settings pane. */
@Composable
internal fun WorkspaceSection(
    theme: Theme,
    section: String,
    openHomeSettings: () -> Boolean,
    onSection: (String) -> Unit = {},
) {
    when (section) {
        "scraper" -> ScraperPage(theme)
        "cover-style" -> CoverStylePage(theme)
        "history" -> PlayHistoryPage(theme)
        "graphics" -> GraphicsPage(theme)
        "panels" -> PanelsPage(theme)
        "retroachievements" -> RetroAchievementsPage(theme)
        "steam" -> SteamPage(theme)
        "storage" -> StoragePage(theme)
        "bios" -> BiosPage(theme)
        "emulators" -> EmulatorsHubPage(theme, onOpenBios = { onSection("bios") })
        "share" -> SharePage(theme)
        else -> SettingsPanel(theme, openHomeSettings, section = section)
    }
}

/** The Manual pane, with a topic local navigation asked for, if any. */
@Composable
internal fun ManualPanel(
    theme: Theme,
    reading: ManualReading,
    request: ManualTopicRequest?,
    onRequestTaken: (ManualTopicRequest) -> Unit,
    embedded: Boolean = false,
    onOpenTopicTitle: (String?) -> Unit = {},
    onOpenTopic: (String?) -> Unit = {},
) = ManualSearchPane(theme, reading, request, onRequestTaken, embedded, onOpenTopicTitle, onOpenTopic)

/** Glass Settings companion panel inside the Manual workspace (preserves ManualWideSettingsTest labels). */
@Composable
internal fun ManualWorkspaceSettingsPanel(
    theme: Theme,
    openHomeSettings: () -> Boolean,
    onSection: (String) -> Unit,
) {
    var unavailable by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Copy(stringResource(R.string.settings), theme, MetricRole.TITLE)
        Copy(stringResource(R.string.settings_message), theme, MetricRole.CAPTION, ColorRole.MUTED)
        ManualGlassSettingsTile(theme, "⌂", stringResource(R.string.system_home)) {
            unavailable = !openHomeSettings()
        }
        if (unavailable) Copy(stringResource(R.string.home_unavailable), theme, color = ColorRole.ACCENT)
        ManualGlassSettingsTile(theme, "⊞", stringResource(R.string.arrange_title)) { onSection("arrange") }
        ManualGlassSettingsTile(theme, "◎", stringResource(R.string.voice_title)) { onSection("voice") }
        ManualGlassSettingsTile(theme, "⚙", stringResource(R.string.advanced)) { onSection("advanced") }
        GamepadHintBar(theme, stringResource(R.string.hint_manual_bar))
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
internal fun SettingsPanel(
    theme: Theme,
    openHomeSettings: () -> Boolean,
    review: NeedsReviewService? = null,
    scans: LibraryScanController? = null,
    section: String = "",
    reviewRead880: (suspend () -> NeedsReviewService.Load)? = null,
    onLibrary880: (() -> Unit)? = null,
    onSection: (String) -> Unit = {},
) = Panel(theme) {
    if (section == "arrange") {
        ScreenSetupPanel(theme)
    } else if (section == "advanced") {
        val context = LocalContext.current
        val clear = remember { LibraryClear.open(context).choices() }
        ClearDatabasePanel(theme, clear) {
            scans?.let { if (!ScanSession.running.value) it.recover(); it.stop() }
        }
    } else if (section.isNotEmpty() && review != null) {
        NeedsReviewPanel(
            theme,
            review,
            scans,
            ignoredOnly = section == "ignored",
            readReview = reviewRead880 ?: { review.load(groupIgnored = section == "ignored") },
            onLibrary880 = onLibrary880,
        )
    } else {
        ManualWorkspaceSettingsPanel(theme, openHomeSettings, onSection)
    }
}

/** Routes every Settings section cleanly out of [FoundationShell] so [MainActivity] stays focused on shell chrome. */
@Composable
internal fun ShellSettingsHost(
    theme: Theme,
    section: String,
    openHomeSettings: () -> Boolean,
    review: NeedsReviewService?,
    folders: LibraryFolderSelection?,
    scans: LibraryScanController?,
    libraryPaused: Boolean,
    artFirst: Boolean,
    highlight: String?,
    settingsTile: String?,
    settingsGroup: String?,
    voiceReturn: VoiceReturn?,
    voiceHooks: VoiceShellHooks?,
    handedBack: LocalReturn?,
    reviewRead880: (suspend () -> NeedsReviewService.Load)?,
    onSettingsTile: (String?) -> Unit,
    onSettingsGroup: (String?) -> Unit,
    onSection: (String) -> Unit,
    onSelectLibrary: () -> Unit,
    onConsumeHandedBack: (LocalReturn) -> Unit,
    onLookUpDetails: () -> Unit,
) {
    when (section) {
        "" -> SettingsTiles(
            theme, openHomeSettings, review, artworkFirst = artFirst, highlight = highlight,
            accountLookup = highlight == null, returnTile = settingsTile, onOpened = onSettingsTile,
            group = settingsGroup, onGroup = onSettingsGroup, onSection = onSection,
        )
        "scraper" -> ScraperPage(theme, standalone = true)
        "cover-style" -> CoverStylePage(theme)
        "updates" -> UpdatePage(theme)
        "emulators" -> EmulatorsHubPage(theme, onOpenBios = { onSection("bios") })
        "history" -> PlayHistoryPage(theme)
        "graphics" -> GraphicsPage(theme)
        "panels" -> PanelsPage(theme)
        "retroachievements" -> RetroAchievementsPage(theme)
        "steam" -> SteamPage(theme)
        "storage" -> StoragePage(theme)
        "bios" -> BiosPage(theme)
        "share" -> SharePage(theme)
        "custom-source" -> CustomProviderPage(theme)
        "appearance" -> AppearancePage(theme)
        "backup" -> BackupPage(theme)
        "recordings" -> RecordingsPage(theme)
        "transfer" -> TransferScreen(theme)
        "voice" -> if (libraryPaused) PausedLibrary(theme) else VoiceScreen(
            theme,
            returned = voiceReturn,
            permittedCheck = voiceHooks?.talk?.permitted,
            recognizerCheck = voiceHooks?.talk?.recognizer,
            inputCheck = voiceHooks?.talk?.input,
            effects = voiceHooks?.talk?.effects,
            onController = voiceHooks?.talk?.onController,
            library = voiceHooks?.library,
            onChosen = voiceHooks?.onChosen,
            restoreQuery = voiceHooks?.restoreQuery
                ?: handedBack?.takeIf { it.page == Page.SETTINGS.name && it.section == "voice" }?.query,
            restoreScope = handedBack?.takeIf { it.page == Page.SETTINGS.name && it.section == "voice" }?.scope,
            restoreRequest = handedBack?.takeIf { it.page == Page.SETTINGS.name && it.section == "voice" },
            onRestoreTaken = onConsumeHandedBack,
            onLookUpDetails = onLookUpDetails,
        )
        "folders" -> if (libraryPaused) PausedLibrary(theme) else LibraryScreen(
            theme, folders, scans, openLibrary = onSelectLibrary,
        ) { onSection("review") }
        "advanced" -> SettingsPanel(
            theme, openHomeSettings, review, scans, section,
            reviewRead880 = reviewRead880, onLibrary880 = onSelectLibrary, onSection = onSection,
        )
        else -> Column(Modifier.verticalScroll(rememberScrollState())) {
            SettingsPanel(
                theme, openHomeSettings, review, scans, section,
                reviewRead880 = reviewRead880, onLibrary880 = onSelectLibrary, onSection = onSection,
            )
        }
    }
}
