/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.unit.Dp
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
import com.goldenageretro.launcher.setup.DeviceSetupPanel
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

/** Optional responsive pill sizing provided by [ShellHeaderBar] when polished sprite tabs fill the top bar. */
internal data class HeaderTabLayout(val pillWidth: Dp, val pillHeight: Dp)

internal val LocalHeaderTabLayout = compositionLocalOf<HeaderTabLayout?> { null }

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
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val view = LocalView.current
    val context = LocalContext.current
    val polished = rememberPolishedButtons()
    val style = theme.element(ThemeElement.TAB)
    val customLabel = theme.label(themeLabel)
    val shown = customLabel ?: label
    val ink = if (current || focused) theme.color(ColorRole.FOCUS) else style.content ?: theme.color(ColorRole.TEXT)
    val barWidth by rememberAnimatedDp(MotionTokens.tabUnderlineTarget(current || focused))
    val unit = rememberHeaderUnit(role)
    val allowSprite = useButtonArtwork(theme) && customLabel == null && !theme.hasElementOverride(ThemeElement.TAB)
    val sprite = rememberPlatformButtonSprite("tab-${role.name.lowercase()}", enabled = allowSprite)
    val tabLayout = LocalHeaderTabLayout.current
    Column(
        Modifier.onSizeChanged { unit(it.height) }.onFocusChanged { focused = it.isFocused }
            .tactileButtonMotion(pressed = pressed, focused = focused, polished = polished)
            .semantics {
                selected = current
                if (sprite != null) text = androidx.compose.ui.text.AnnotatedString(label)
                else if (shown != label) contentDescription = label
            }
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Tab) {
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                onClick()
            }
            .defaultMinSize(minHeight = maxOf(48.dp, style.height?.dp ?: theme.metric(MetricRole.COMPACT).dp))
            .then(
                if (sprite == null) {
                    style.fill?.let { Modifier.background(Color(it), elementShape(theme, style.round)) } ?: Modifier
                } else Modifier,
            )
            .padding(horizontal = if (sprite != null) 0.dp else if (narrow) 4.dp else theme.tight() / 3),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (sprite != null) {
            val pillHeight = tabLayout?.pillHeight ?: if (narrow) 24.dp else 32.dp
            val pillWidth = tabLayout?.pillWidth ?: if (narrow) 64.dp else 88.dp
            val pillShape = RoundedCornerShape(9.dp)
            Box(
                Modifier.width(pillWidth)
                    .height(pillHeight)
                    .clip(pillShape)
                    .then(
                        if (current || focused) {
                            Modifier.border(
                                if (focused) 2.dp else 1.5.dp,
                                theme.ink(ColorRole.FOCUS),
                                pillShape,
                            )
                        } else Modifier,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = sprite,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize().alpha(if (current || focused) 1f else 0.90f),
                )
            }
        } else {
            Copy(shown, theme, ink = ink, weight = if (current) 600 else null, maxLines = 1,
                scale = if (narrow) NARROW_TAB else 1f)
        }
        Box(Modifier.padding(top = 2.dp).height(3.dp).width(barWidth).background(theme.ink(ColorRole.FOCUS)))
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
        "keyboard" -> com.goldenageretro.launcher.typewriter.TypewriterSettingsPanel(theme) { onSection("") }
        "share" -> SharePage(theme)
        "device-setup" -> DeviceSetupPanel(
            theme = theme,
            onOpenFolders = { onSection("folders") },
            onOpenBios = { onSection("bios") },
            onOpenEmulators = { onSection("emulators") },
            onFinishToLibrary = { onSection("") },
        )
        else -> SettingsPanel(theme, openHomeSettings, section = section, embedded = true)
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
    onTyping: (Boolean) -> Unit = {},
    onOpenTopic: (String?) -> Unit = {},
) = ManualSearchPane(theme, reading, request, onRequestTaken, embedded, onOpenTopicTitle, onTyping, onOpenTopic)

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
    embedded: Boolean = false,
) {
    val body: @Composable () -> Unit = {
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
    if (embedded) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { body() }
    } else {
        Panel(theme) { body() }
    }
}

/** Routes every Settings section cleanly out of [FoundationShell] using [ShellRouterState] and [ShellSettingsDeps]. */
@Composable
internal fun ShellSettingsHost(
    theme: Theme,
    router: ShellRouterState,
    deps: ShellSettingsDeps,
    voiceReturn: VoiceReturn?,
    voiceHooks: VoiceShellHooks?,
) {
    val section = router.section
    when (section) {
        "" -> SettingsTiles(
            theme, deps.openHomeSettings, deps.review, artworkFirst = router.artFirst, highlight = router.highlight,
            accountLookup = router.highlight == null, returnTile = router.settingsTile,
            onOpened = { router.settingsTile = it }, group = router.settingsGroup,
            groupNonce = router.settingsGroupNonce,
            onGroup = router::selectSettingsGroup, onSection = { router.section = it },
        )
        "scraper" -> ScraperPage(theme, standalone = true)
        "cover-style" -> CoverStylePage(theme)
        "updates" -> UpdatePage(theme)
        "emulators" -> EmulatorsHubPage(theme, onOpenBios = { router.section = "bios" })
        "keyboard" -> com.goldenageretro.launcher.typewriter.TypewriterSettingsPanel(theme) { router.section = "" }
        "history" -> PlayHistoryPage(theme)
        "graphics" -> GraphicsPage(theme)
        "panels" -> PanelsPage(theme)
        "retroachievements" -> RetroAchievementsPage(theme)
        "steam" -> SteamPage(theme)
        "storage" -> StoragePage(theme)
        "bios" -> BiosPage(theme)
        "share" -> SharePage(theme)
        "arrange" -> SetupScreenQuestion(theme, router)
        "device-setup" -> if (!checkingSetupScreens(theme, router)) DeviceSetupPanel(
            theme = theme,
            onOpenFolders = { router.openFromDeviceSetup("folders") },
            onOpenBios = { router.openFromDeviceSetup("bios") },
            onOpenEmulators = { router.openFromDeviceSetup("emulators") },
            onFinishToLibrary = { router.selectTab(Page.LIBRARY) },
        )
        "custom-source" -> CustomProviderPage(theme)
        "appearance" -> AppearancePage(theme)
        "backup" -> BackupPage(theme)
        "recordings" -> RecordingsPage(theme)
        "transfer" -> TransferScreen(theme)
        "voice" -> if (deps.libraryPaused) PausedLibrary(theme) else VoiceScreen(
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
                ?: router.handedBack?.takeIf { it.page == Page.SETTINGS.name && it.section == "voice" }?.query,
            restoreScope = router.handedBack?.takeIf { it.page == Page.SETTINGS.name && it.section == "voice" }?.scope,
            restoreRequest = router.handedBack?.takeIf { it.page == Page.SETTINGS.name && it.section == "voice" },
            onRestoreTaken = router::consumeHandedBack,
            onLookUpDetails = router::lookUpDetails,
        )
        "folders" -> if (deps.libraryPaused) PausedLibrary(theme) else LibraryScreen(
            theme, deps.folders, deps.scans, openLibrary = { router.selectTab(Page.LIBRARY) },
        ) { router.section = "review" }
        "advanced" -> SettingsPanel(
            theme, deps.openHomeSettings, deps.review, deps.scans, section,
            reviewRead880 = deps.reviewRead880,
            onLibrary880 = { router.selectTab(Page.LIBRARY) },
            onSection = { router.section = it },
        )
        else -> Column(Modifier.verticalScroll(rememberScrollState())) {
            SettingsPanel(
                theme, deps.openHomeSettings, deps.review, deps.scans, section,
                reviewRead880 = deps.reviewRead880,
                onLibrary880 = { router.selectTab(Page.LIBRARY) },
                onSection = { router.section = it },
            )
        }
    }
}
