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
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
    val onCollapseRail: (() -> Unit)? = null,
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

/** One unified movable row inside the scrolling Library sidebar or narrow pull-down picker. */
internal data class SidebarRowItem(
    val listKey: String,
    val arrangeKey: String?,
    val name: String,
    val games: Long?,
    val selected: Boolean,
    val accentKey: String?,
    val onMore: (() -> Unit)?,
    val onClick: () -> Unit,
)

/**
 * Returns the exact ordered list of currently visible movable keys in the scrolling sidebar
 * (both non-platform utility buttons and console platforms) so reorder menus stay 1:1 with the UI.
 */
internal fun sidebarShownArrangeKeys(
    data: LibraryPlatformPanelData,
    actions: LibraryPlatformPanelActions,
    hasNativePorts: Boolean = actions.onOpenNativePorts != null,
    hasTheHop: Boolean = true,
): List<String> {
    val choiceView = data.choiceView
    val hidView = PlatformLibraryView(LibraryBrowseScope.LOCAL_HIDDEN, null, choiceView.collection)
    val androidProviderKey = LibraryPages.providerKey(GameProviderKind.ANDROID)
    val keys = mutableListOf<String>()
    if (data.hiddenCount == null || data.hiddenCount != 0L || choiceView == hidView) {
        keys.add(SidebarMenuKeys.HIDDEN)
    }
    keys.add(SidebarMenuKeys.ALL)
    if (hasTheHop) keys.add(SidebarMenuKeys.THE_HOP)
    if (actions.onDeviceSetup != null) keys.add(SidebarMenuKeys.DEVICE_SETUP)
    if (actions.onRandomGame != null) keys.add(SidebarMenuKeys.RANDOM)
    if (actions.onAndroidGames != null) keys.add(SidebarMenuKeys.ANDROID)
    if (hasNativePorts) keys.add(SidebarMenuKeys.NATIVE_PORTS)
    if ((actions.onOpenPcSteam ?: actions.onShortcuts) != null) keys.add(SidebarMenuKeys.PC_STEAM)
    if (actions.onCollections != null) keys.add(SidebarMenuKeys.COLLECTIONS)
    if (actions.onDiscover != null) keys.add(SidebarMenuKeys.DISCOVER)
    val list = data.platformsList
    if (list != null || data.platformsUnavailable) {
        for (entry in list.orEmpty()) {
            entry.platformId?.let { keys.add(it) }
        }
        for ((key, _) in data.providerRows) {
            if (key == androidProviderKey && actions.onAndroidGames != null) continue
            keys.add(key)
        }
    }
    return PlatformArrangement.arrange(keys, { it }, data.arrangement).shown
}

/**
 * Platforms sidebar (wide) and pull-down picker (narrow, [sheet] = true).
 * Favorites stays pinned above the scrolling list (INV-610); every other button — All platforms, Hidden,
 * utility shelves, and console platforms — scrolls together and can move up/down in one unified order.
 */
@Composable
internal fun LibraryPlatformPanel(
    theme: Theme,
    data: LibraryPlatformPanelData,
    actions: LibraryPlatformPanelActions,
    modifier: Modifier,
    sheet: Boolean = false,
    dismissSheet: () -> Unit = {},
    expandFocusRequester: FocusRequester? = null,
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
        rowModifier: Modifier = Modifier,
        onMore: (() -> Unit)? = null,
        onClick: () -> Unit,
    ) {
        PlatformRow(
            theme, name, games, selected,
            modifier = rowModifier,
            naturalHeights = if (sheet) null else naturalHeights,
            accentKey = accentKey,
            onMore = onMore?.let { action -> { if (current()) action() } },
        ) {
            if (current()) onClick()
        }
    }

    val choiceView = data.choiceView
    val inlineShelfActive = data.nativePortsSelected || data.pcSteamSelected
    val openNativePorts = actions.onOpenNativePorts ?: LocalOpenNativePorts.current
    val openHopTrack = com.goldenageretro.launcher.hop.LocalOpenHopForTrack.current
    val openTheHop: (() -> Unit)? = openHopTrack?.let { fn -> { dismissSheet(); fn(null) } }
    fun destination(open: (() -> Unit)?): (() -> Unit)? = open?.let { action -> { dismissSheet(); action() } }
    val sheetActions = if (sheet) actions.copy(
        onRandomGame = destination(actions.onRandomGame),
        onDiscover = destination(actions.onDiscover),
        onCollections = destination(actions.onCollections),
        onAndroidGames = destination(actions.onAndroidGames),
        onDeviceSetup = destination(actions.onDeviceSetup),
    ) else actions
    val allRows = buildSidebarRows(theme, data, sheetActions, openNativePorts, openTheHop)
    val baseArranged = PlatformArrangement.arrange(allRows, { it.arrangeKey }, data.arrangement)
    // Ensure newly added "The Hop" sidebar entry is immediately visible under Library even on devices with a
    // pre-existing saved platform order (until the user explicitly reorders or hides `SidebarMenuKeys.THE_HOP`).
    val arranged = if (SidebarMenuKeys.THE_HOP !in data.arrangement.order && SidebarMenuKeys.THE_HOP !in data.arrangement.hidden) {
        val hopRow = baseArranged.shown.firstOrNull { it.arrangeKey == SidebarMenuKeys.THE_HOP }
        if (hopRow != null) {
            val rest = baseArranged.shown.filterNot { it.arrangeKey == SidebarMenuKeys.THE_HOP }
            val allIdx = rest.indexOfFirst { it.arrangeKey == SidebarMenuKeys.ALL }
            val insertAt = if (allIdx >= 0) allIdx + 1 else 0
            baseArranged.copy(shown = rest.take(insertAt) + hopRow + rest.drop(insertAt))
        } else baseArranged
    } else baseArranged
    Column(
        modifier.background(
            if (sheet) theme.ink(ColorRole.SURFACE).copy(alpha = SHEET_GLASS) else theme.glass(),
            RoundedCornerShape(theme.metric(MetricRole.CORNER).dp),
        ).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (sheet) Copy(stringResource(R.string.browser_platforms), theme, weight = 700)
        val favView = PlatformLibraryView(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null, choiceView.collection)
        EntryRow(
            theme.label(ThemeLabel.FAVORITES) ?: stringResource(R.string.browser_favorites_row),
            data.favorites,
            !inlineShelfActive && choiceView == favView,
            accentKey = "favorites",
            naturalHeights = data.sidebarPinnedHeights,
            rowModifier = expandFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier,
            onMore = actions.onOpenFavoriteJobs,
        ) { actions.onPick(favView) }
        val platformList = rememberLazyListState()
        LazyColumn(
            Modifier.weight(1f).clipToBounds().fadeWhenMoreBelow(platformList),
            state = platformList,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            item(key = ROW_PLACES) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    LibraryPanels(theme) { label, onClick ->
                        EntryRow(label, null, false, label) { dismissSheet(); onClick() }
                    }
                }
            }
            items(arranged.shown, key = { it.listKey }) { row ->
                EntryRow(row.name, row.games, row.selected, accentKey = row.accentKey, onMore = row.onMore, onClick = row.onClick)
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
                    items(arranged.hidden, key = { ROW_ARRANGED_HIDDEN + it.listKey }) { row ->
                        EntryRow(row.name, row.games, row.selected, accentKey = row.accentKey, onMore = row.onMore, onClick = row.onClick)
                    }
                }
            }
        }
        if (!sheet) {
            LibrarySidebarCountFooter(theme, data, actions.onCollapseRail)
        }
    }
}

@Composable
private fun buildSidebarRows(
    theme: Theme,
    data: LibraryPlatformPanelData,
    actions: LibraryPlatformPanelActions,
    openNativePorts: (() -> Unit)?,
    openTheHop: (() -> Unit)?,
): List<SidebarRowItem> {
    val choiceView = data.choiceView
    val inlineShelfActive = data.nativePortsSelected || data.pcSteamSelected
    val hidView = PlatformLibraryView(LibraryBrowseScope.LOCAL_HIDDEN, null, choiceView.collection)
    val androidProviderKey = LibraryPages.providerKey(GameProviderKind.ANDROID)
    val androidProviderCount = data.providerRows.firstOrNull { it.first == androidProviderKey }?.second
    val androidCardView = PlatformLibraryView(
        LibraryBrowseScope.LIBRARY_VISIBLE,
        LibraryPlatformFilter(androidProviderKey),
        choiceView.collection,
    )
    val rows = mutableListOf<SidebarRowItem>()
    if (data.hiddenCount == null || data.hiddenCount != 0L || choiceView == hidView) {
        rows.add(
            SidebarRowItem(
                listKey = ROW_VIEWS + SidebarMenuKeys.HIDDEN,
                arrangeKey = SidebarMenuKeys.HIDDEN,
                name = stringResource(R.string.browser_hidden_row),
                games = data.hiddenCount,
                selected = !inlineShelfActive && choiceView == hidView,
                accentKey = "hidden",
                onMore = { actions.onOpenPlatformMenu(SidebarMenuKeys.HIDDEN) },
                onClick = { actions.onPick(hidView) },
            ),
        )
    }
    rows.add(
        SidebarRowItem(
            listKey = ROW_VIEWS + SidebarMenuKeys.ALL,
            arrangeKey = SidebarMenuKeys.ALL,
            name = theme.label(ThemeLabel.ALL_PLATFORMS) ?: stringResource(R.string.browser_all_platforms),
            games = data.unifiedAll.takeIf { data.ordinary },
            selected = !inlineShelfActive && data.view == null,
            accentKey = "all",
            onMore = actions.onOpenAllMenu,
            onClick = { actions.onPick(null) },
        ),
    )
    openTheHop?.let { open ->
        rows.add(
            SidebarRowItem(
                listKey = ROW_PLACES + SidebarMenuKeys.THE_HOP,
                arrangeKey = SidebarMenuKeys.THE_HOP,
                name = stringResource(R.string.hop_title),
                games = null,
                selected = false,
                accentKey = "the-hop",
                onMore = { actions.onOpenPlatformMenu(SidebarMenuKeys.THE_HOP) },
                onClick = open,
            ),
        )
    }
    actions.onDeviceSetup?.let { open ->
        rows.add(
            SidebarRowItem(
                listKey = ROW_VIEWS + SidebarMenuKeys.DEVICE_SETUP,
                arrangeKey = SidebarMenuKeys.DEVICE_SETUP,
                name = stringResource(R.string.device_setup_title),
                games = null,
                selected = false,
                accentKey = "device-setup",
                onMore = { actions.onOpenPlatformMenu(SidebarMenuKeys.DEVICE_SETUP) },
                onClick = open,
            ),
        )
    }
    actions.onRandomGame?.let { open ->
        rows.add(
            SidebarRowItem(
                listKey = ROW_PLACES + SidebarMenuKeys.RANDOM,
                arrangeKey = SidebarMenuKeys.RANDOM,
                name = stringResource(R.string.reel_title),
                games = null,
                selected = false,
                accentKey = "random",
                onMore = { actions.onOpenPlatformMenu(SidebarMenuKeys.RANDOM) },
                onClick = open,
            ),
        )
    }
    actions.onAndroidGames?.let { open ->
        val hasAndroidCards = androidProviderCount != null && androidProviderCount > 0L
        rows.add(
            SidebarRowItem(
                listKey = ROW_PLACES + SidebarMenuKeys.ANDROID,
                arrangeKey = SidebarMenuKeys.ANDROID,
                name = stringResource(R.string.android_games_title),
                games = androidProviderCount.takeIf { hasAndroidCards },
                selected = !inlineShelfActive && choiceView == androidCardView,
                accentKey = "android",
                onMore = { actions.onOpenPlatformMenu(SidebarMenuKeys.ANDROID) },
                onClick = { if (hasAndroidCards) actions.onPick(androidCardView) else open() },
            ),
        )
    }
    openNativePorts?.let { open ->
        rows.add(
            SidebarRowItem(
                listKey = ROW_PLACES + SidebarMenuKeys.NATIVE_PORTS,
                arrangeKey = SidebarMenuKeys.NATIVE_PORTS,
                name = stringResource(R.string.native_ports_title),
                games = data.nativePortsCount?.takeIf { it > 0L },
                selected = data.nativePortsSelected,
                accentKey = "native-ports",
                onMore = { actions.onOpenPlatformMenu(SidebarMenuKeys.NATIVE_PORTS) },
                onClick = open,
            ),
        )
    }
    (actions.onOpenPcSteam ?: actions.onShortcuts)?.let { open ->
        rows.add(
            SidebarRowItem(
                listKey = ROW_PLACES + SidebarMenuKeys.PC_STEAM,
                arrangeKey = SidebarMenuKeys.PC_STEAM,
                name = stringResource(R.string.shortcuts_title),
                games = data.pcSteamCount?.takeIf { it > 0L },
                selected = data.pcSteamSelected,
                accentKey = "pc-steam",
                onMore = { actions.onOpenPlatformMenu(SidebarMenuKeys.PC_STEAM) },
                onClick = open,
            ),
        )
    }
    actions.onCollections?.let { open ->
        rows.add(
            SidebarRowItem(
                listKey = ROW_PLACES + SidebarMenuKeys.COLLECTIONS,
                arrangeKey = SidebarMenuKeys.COLLECTIONS,
                name = stringResource(R.string.collections_title),
                games = null,
                selected = false,
                accentKey = "collections",
                onMore = { actions.onOpenPlatformMenu(SidebarMenuKeys.COLLECTIONS) },
                onClick = open,
            ),
        )
    }
    actions.onDiscover?.let { open ->
        rows.add(
            SidebarRowItem(
                listKey = ROW_PLACES + SidebarMenuKeys.DISCOVER,
                arrangeKey = SidebarMenuKeys.DISCOVER,
                name = stringResource(R.string.discover_title),
                games = null,
                selected = false,
                accentKey = "discover",
                onMore = { actions.onOpenPlatformMenu(SidebarMenuKeys.DISCOVER) },
                onClick = open,
            ),
        )
    }
    rows.addAll(buildPlatformAndProviderRows(data, actions, choiceView, inlineShelfActive, androidProviderKey))
    return rows
}

@Composable
private fun buildPlatformAndProviderRows(
    data: LibraryPlatformPanelData,
    actions: LibraryPlatformPanelActions,
    choiceView: PlatformLibraryView,
    inlineShelfActive: Boolean,
    androidProviderKey: String,
): List<SidebarRowItem> {
    val list = data.platformsList
    if (list == null && !data.platformsUnavailable) return emptyList()
    val rows = mutableListOf<SidebarRowItem>()
    for (entry in list.orEmpty()) {
        val rowView = PlatformLibraryView(
            LibraryBrowseScope.LIBRARY_VISIBLE,
            LibraryPlatformFilter(entry.platformId),
            choiceView.collection,
        )
        rows.add(
            SidebarRowItem(
                listKey = entry.platformId?.let { ROW_PLATFORM + it } ?: ROW_UNCLASSIFIED,
                arrangeKey = entry.platformId,
                name = platformViewName(rowView),
                games = entry.games.takeIf { data.platformsKnown },
                selected = !inlineShelfActive && choiceView == rowView,
                accentKey = entry.platformId ?: "unclassified",
                onMore = entry.platformId?.let { pid -> { actions.onOpenPlatformMenu(pid) } },
                onClick = { if (actions.canPickLocalPlatform()) actions.onPick(rowView) },
            ),
        )
    }
    val remainingProviderRows = data.providerRows.filterNot { (key, _) ->
        key == androidProviderKey && actions.onAndroidGames != null
    }
    for ((key, count) in remainingProviderRows) {
        val rowView = PlatformLibraryView(
            LibraryBrowseScope.LIBRARY_VISIBLE,
            LibraryPlatformFilter(key),
            choiceView.collection,
        )
        rows.add(
            SidebarRowItem(
                listKey = ROW_PROVIDER + key,
                arrangeKey = key,
                name = platformViewName(rowView),
                games = count,
                selected = !inlineShelfActive && choiceView == rowView,
                accentKey = key,
                onMore = { actions.onOpenPlatformMenu(key) },
                onClick = { actions.onPick(rowView) },
            ),
        )
    }
    return rows
}

@Composable
private fun LibrarySidebarCountFooter(
    theme: Theme,
    data: LibraryPlatformPanelData,
    onCollapseRail: (() -> Unit)? = null,
) {
    LibraryNaturalHeight(data.sidebarCountHeights, "sidebar-footer") {
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp)
                .background(theme.ink(ColorRole.INSET).copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                LibraryResultCount(
                    theme, data.matchedCount, data.searching, data.shownGamesCount,
                    data.viewTotal, data.numbers, null,
                )
            }
            if (onCollapseRail != null) {
                LibraryRailCollapseButton(theme = theme, onCollapse = onCollapseRail)
            }
        }
    }
}
