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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.OnboardingStatus
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryFolderReadiness
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryPages
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.ShelfPlatform
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeLabel
import java.text.NumberFormat

/** Opens the Native Ports & Recomps shelf from the Library sidebar when provided by the shell. */
internal val LocalOpenNativePorts = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Snapshot of sidebar & pull-down platform counts and visibility flags. */
internal data class LibraryPlatformPanelData(
    val view: PlatformLibraryView?,
    val choiceView: PlatformLibraryView,
    val ordinary: Boolean,
    val favorites: Long?,
    val hiddenCount: Long?,
    val unifiedAll: Long?,
    val platformsList: List<ShelfPlatform>?,
    val platformsUnavailable: Boolean,
    val platformsKnown: Boolean,
    val providerRows: List<Pair<String, Long>>,
    val arrangement: PlatformArrangement.State,
    val hiddenPlatformsOpen: Boolean,
    val matchedCount: Int?,
    val searching: Boolean,
    val shownGamesCount: Int,
    val viewTotal: Long?,
    val numbers: NumberFormat,
    val sidebarPinnedHeights: HeaderUnits,
    val sidebarRowHeights: HeaderUnits,
    val sidebarCountHeights: HeaderUnits,
    val pickerEpoch: PickerEpochToken,
    val livePicking: () -> Boolean,
    val livePickerEpoch: () -> PickerEpochToken,
    val liveStartedFlag: () -> Boolean,
    val lifecycle: Lifecycle,
    val nativePortsSelected: Boolean = false,
    val nativePortsCount: Long? = null,
    val pcSteamSelected: Boolean = false,
    val pcSteamCount: Long? = null,
)

/** Callbacks triggered from platform sidebar / pull-down rows. */
@Stable
internal data class LibraryPlatformPanelActions(
    val onPick: (PlatformLibraryView?) -> Unit,
    val canPickLocalPlatform: () -> Boolean,
    val onOpenFavoriteJobs: () -> Unit,
    val onOpenAllMenu: () -> Unit,
    val onOpenPlatformMenu: (String) -> Unit,
    val onToggleHiddenPlatforms: () -> Unit,
    val onRandomGame: (() -> Unit)?,
    val onAndroidGames: (() -> Unit)?,
    val onCollections: (() -> Unit)?,
    val onDiscover: (() -> Unit)?,
    val onShortcuts: (() -> Unit)?,
    val onOpenNativePorts: (() -> Unit)? = null,
    val onOpenPcSteam: (() -> Unit)? = null,
    val onDeviceSetup: (() -> Unit)? = null,
)

/** A root insertion advances the registry even if the folder is later removed. */
internal fun androidOnlySetupCandidate(
    stamp: LibraryChangeStamp,
    total: Long?,
    providers: List<Pair<String, Long>>,
): Boolean {
    if (stamp.browseId != null || stamp.roots != 0L || total == null || total <= 0L) return false
    val (provider, count) = providers.singleOrNull() ?: return false
    return provider == LibraryPages.providerKey(GameProviderKind.ANDROID) && count == total
}

internal fun allowAndroidSetupLink(folders: LibraryFolderReadiness, status: OnboardingStatus?): Boolean =
    folders == LibraryFolderReadiness.NoFolders && (status == null || status == OnboardingStatus.NOT_STARTED)

/** Keep discovered games usable. Offer a regular scrolling destination only after both local checks agree. */
@Composable
internal fun androidSetupLink(
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    meta: LibraryMetadataSnapshot,
    changes: LibraryChangeWatch,
    ordinary: Boolean,
): (() -> Unit)? {
    if (!ordinary || !ui.started || ui.selecting || s.localOnly || meta.readFailed ||
        meta.platforms?.first != 0L || meta.hiddenCount != 0L || changes.unavailable || changes.uncertain != null
    ) return null
    val open = LocalOpenDeviceSetup.current ?: return null
    val stamp = changes.checkpoint.stamp ?: return null
    if (!androidOnlySetupCandidate(stamp, meta.unifiedAll, meta.providerRows)) return null
    val key = stamp.generation to ui.reload
    val context = s.context
    val allowed by rememberLibraryRead(key) {
        allowAndroidSetupLink(LibraryFolderSelection.open(context).readiness(),
            DeviceSetupStore(context).onboardingStatus())
    }
    if (allowed.readyFor(key) != true) return null
    return {
        val live = vm.current
        if (live.started && !live.selecting && live.reload == ui.reload &&
            !changes.unavailable && changes.checkpoint.stamp == stamp
        ) {
            vm.setPicking(false)
            open()
        }
    }
}

/** Result/shown count caption displayed beneath the sidebar (wide) or in the footer (narrow). */
@Composable
internal fun LibraryResultCount(
    theme: Theme,
    matchedCount: Int?,
    searching: Boolean,
    shownGamesCount: Int,
    viewTotal: Long?,
    numbers: NumberFormat,
    naturalHeights: HeaderUnits? = null,
) {
    when {
        matchedCount != null -> LibraryNaturalHeight(naturalHeights, "result-count") {
            Copy(
                pluralStringResource(R.plurals.browser_found, matchedCount, numbers.format(matchedCount)),
                theme, MetricRole.CAPTION, ColorRole.FOCUS,
            )
        }
        !searching && viewTotal != null -> LibraryNaturalHeight(naturalHeights, "result-count") {
            Copy(
                stringResource(R.string.browser_shown, numbers.format(shownGamesCount), numbers.format(viewTotal)),
                theme, MetricRole.CAPTION, ColorRole.FOCUS,
            )
        }
    }
}

/**
 * Platforms sidebar (wide) and pull-down picker (narrow, [sheet] = true).
 * Favorites stays pinned above the scrolling list (INV-610); Hidden, All platforms, and optional places
 * scroll at the head of the LazyColumn so platforms always keep viewport height.
 */
@Composable
internal fun LibraryPlatformPanel(
    theme: Theme,
    data: LibraryPlatformPanelData,
    actions: LibraryPlatformPanelActions,
    modifier: Modifier,
    sheet: Boolean = false,
) {
    val epoch = data.pickerEpoch
    val panelWindow = LocalView.current
    fun current(): Boolean = !sheet || data.livePicking() && data.livePickerEpoch() === epoch &&
        data.liveStartedFlag() && liveStarted(data.lifecycle) && panelWindow.hasWindowFocus()

    @Composable
    fun EntryRow(
        name: String,
        games: Long?,
        selected: Boolean,
        accentKey: String? = null,
        naturalHeights: HeaderUnits = data.sidebarRowHeights,
        onMore: (() -> Unit)? = null,
        onClick: () -> Unit,
    ) {
        PlatformRow(
            theme, name, games, selected,
            naturalHeights = if (sheet) null else naturalHeights,
            accentKey = accentKey,
            onMore = onMore?.let { action -> { if (current()) action() } },
        ) {
            if (current()) onClick()
        }
    }

        val choiceView = data.choiceView
        val unifiedAll = data.unifiedAll
        val ordinary = data.ordinary
        val inlineShelfActive = data.nativePortsSelected || data.pcSteamSelected
        val androidProviderKey = LibraryPages.providerKey(GameProviderKind.ANDROID)
        val androidProviderCount = data.providerRows.firstOrNull { it.first == androidProviderKey }?.second
        val androidCardView = PlatformLibraryView(
            LibraryBrowseScope.LIBRARY_VISIBLE,
            LibraryPlatformFilter(androidProviderKey),
            choiceView.collection,
        )
    Column(
        modifier.background(
            if (sheet) theme.ink(ColorRole.SURFACE).copy(alpha = SHEET_GLASS) else theme.glass(),
            RoundedCornerShape(theme.metric(MetricRole.CORNER).dp),
        ).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (sheet) Copy(stringResource(R.string.browser_platforms), theme, weight = 700)
        val favView = PlatformLibraryView(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null, choiceView.collection)
        val hidView = PlatformLibraryView(LibraryBrowseScope.LOCAL_HIDDEN, null, choiceView.collection)
        EntryRow(
            theme.label(ThemeLabel.FAVORITES) ?: stringResource(R.string.browser_favorites_row),
            data.favorites,
            !inlineShelfActive && choiceView == favView,
            accentKey = "favorites",
            naturalHeights = data.sidebarPinnedHeights,
            onMore = actions.onOpenFavoriteJobs,
        ) { actions.onPick(favView) }
        val platformList = rememberLazyListState()
        LazyColumn(
            Modifier.weight(1f).clipToBounds().fadeWhenMoreBelow(platformList),
            state = platformList,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            item(key = ROW_VIEWS) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (data.hiddenCount == null || data.hiddenCount != 0L || choiceView == hidView) {
                        EntryRow(
                            stringResource(R.string.browser_hidden_row), data.hiddenCount,
                            !inlineShelfActive && choiceView == hidView,
                            accentKey = "hidden",
                        ) { actions.onPick(hidView) }
                    }
                    EntryRow(
                        theme.label(ThemeLabel.ALL_PLATFORMS) ?: stringResource(R.string.browser_all_platforms),
                        unifiedAll.takeIf { ordinary },
                        !inlineShelfActive && data.view == null,
                        accentKey = "all",
                        onMore = actions.onOpenAllMenu,
                    ) { actions.onPick(null) }
                    actions.onDeviceSetup?.let { open ->
                        EntryRow(stringResource(R.string.device_setup_title), null, false, accentKey = "device-setup") {
                            open()
                        }
                    }
                }
            }
            item(key = ROW_PLACES) {
                LibraryPlatformPlacesColumn(
                    theme = theme,
                    data = data,
                    actions = actions,
                    inlineShelfActive = inlineShelfActive,
                    choiceView = choiceView,
                    androidCardView = androidCardView,
                    androidProviderCount = androidProviderCount,
                    entryRow = { name, games, selected, accentKey, onClick ->
                        EntryRow(name, games, selected, accentKey = accentKey, onClick = onClick)
                    },
                )
            }
            val list = data.platformsList
            if (list != null || data.platformsUnavailable) {
                val arranged = PlatformArrangement.arrange(list.orEmpty(), { it.platformId }, data.arrangement)
                items(
                    arranged.shown,
                    key = { entry -> entry.platformId?.let { ROW_PLATFORM + it } ?: ROW_UNCLASSIFIED },
                ) { entry ->
                    val rowView = PlatformLibraryView(
                        LibraryBrowseScope.LIBRARY_VISIBLE,
                        LibraryPlatformFilter(entry.platformId),
                        choiceView.collection,
                    )
                    EntryRow(
                        platformViewName(rowView),
                        entry.games.takeIf { data.platformsKnown },
                        !inlineShelfActive && choiceView == rowView,
                        accentKey = entry.platformId ?: "unclassified",
                        onMore = entry.platformId?.let { pid -> { actions.onOpenPlatformMenu(pid) } },
                    ) {
                        if (actions.canPickLocalPlatform()) actions.onPick(rowView)
                    }
                }
                val remainingProviderRows = data.providerRows.filterNot { (key, _) ->
                    key == androidProviderKey && actions.onAndroidGames != null
                }
                items(remainingProviderRows, key = { (key, _) -> ROW_PROVIDER + key }) { (key, count) ->
                    val rowView = PlatformLibraryView(
                        LibraryBrowseScope.LIBRARY_VISIBLE,
                        LibraryPlatformFilter(key),
                        choiceView.collection,
                    )
                    EntryRow(
                        platformViewName(rowView), count,
                        !inlineShelfActive && choiceView == rowView,
                        accentKey = key,
                    ) { actions.onPick(rowView) }
                }
                if (arranged.hidden.isNotEmpty()) {
                    item(key = ROW_ARRANGED_HIDDEN) {
                        EntryRow(
                            stringResource(
                                if (data.hiddenPlatformsOpen) R.string.arrange_hidden_row_open
                                else R.string.arrange_hidden_row,
                            ),
                            arranged.hidden.size.toLong(),
                            false,
                            accentKey = "hidden",
                        ) { actions.onToggleHiddenPlatforms() }
                    }
                    if (data.hiddenPlatformsOpen) {
                        items(
                            arranged.hidden,
                            key = { entry -> ROW_ARRANGED_HIDDEN + entry.platformId },
                        ) { entry ->
                            val rowView = PlatformLibraryView(
                                LibraryBrowseScope.LIBRARY_VISIBLE,
                                LibraryPlatformFilter(entry.platformId),
                                choiceView.collection,
                            )
                            EntryRow(
                                platformViewName(rowView),
                                entry.games.takeIf { data.platformsKnown },
                                !inlineShelfActive && choiceView == rowView,
                                accentKey = entry.platformId ?: "unclassified",
                                onMore = entry.platformId?.let { pid -> { actions.onOpenPlatformMenu(pid) } },
                            ) { actions.onPick(rowView) }
                        }
                    }
                }
            }
        }
        if (!sheet) {
            LibrarySidebarCountFooter(theme, data)
        }
    }
}

@Composable
private fun LibraryPlatformPlacesColumn(
    theme: Theme,
    data: LibraryPlatformPanelData,
    actions: LibraryPlatformPanelActions,
    inlineShelfActive: Boolean,
    choiceView: PlatformLibraryView,
    androidCardView: PlatformLibraryView,
    androidProviderCount: Long?,
    entryRow: @Composable (String, Long?, Boolean, String?, () -> Unit) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        LibraryPanels(theme) { label, onClick -> entryRow(label, null, false, label, onClick) }
        actions.onRandomGame?.let { open -> entryRow(stringResource(R.string.reel_title), null, false, "random", open) }
        actions.onAndroidGames?.let { open ->
            val hasAndroidCards = androidProviderCount != null && androidProviderCount > 0L
            entryRow(
                stringResource(R.string.android_games_title),
                androidProviderCount.takeIf { hasAndroidCards },
                !inlineShelfActive && choiceView == androidCardView,
                "android",
            ) { if (hasAndroidCards) actions.onPick(androidCardView) else open() }
        }
        val openNativePorts = actions.onOpenNativePorts ?: LocalOpenNativePorts.current
        openNativePorts?.let { open ->
            entryRow(
                stringResource(R.string.native_ports_title),
                data.nativePortsCount?.takeIf { it > 0L },
                data.nativePortsSelected,
                "native-ports",
                open,
            )
        }
        val openPcSteam = actions.onOpenPcSteam ?: actions.onShortcuts
        openPcSteam?.let { open ->
            entryRow(
                stringResource(R.string.shortcuts_title),
                data.pcSteamCount?.takeIf { it > 0L },
                data.pcSteamSelected,
                "pc-steam",
                open,
            )
        }
        actions.onCollections?.let { open ->
            entryRow(stringResource(R.string.collections_title), null, false, "collections", open)
        }
        actions.onDiscover?.let { open ->
            entryRow(stringResource(R.string.discover_title), null, false, "discover", open)
        }
    }
}

@Composable
private fun LibrarySidebarCountFooter(theme: Theme, data: LibraryPlatformPanelData) {
    Box(
        Modifier.fillMaxWidth().padding(top = 4.dp)
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.65f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        LibraryResultCount(
            theme, data.matchedCount, data.searching, data.shownGamesCount,
            data.viewTotal, data.numbers, data.sidebarCountHeights,
        )
    }
}
