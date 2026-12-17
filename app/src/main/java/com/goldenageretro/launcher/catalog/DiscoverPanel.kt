/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog

import com.goldenageretro.launcher.themedSurface
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.LocalThorDeckBus
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.ThorDiscoverDeckState
import com.goldenageretro.launcher.ink
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.goldenageretro.launcher.GamepadHintBar

/** What Discover shows of a platform's catalog. */
private enum class CatalogFilter { All, NotInLibrary, InLibrary, Uncertain, Rated }

/**
 * Discover (IMP-18.01 to IMP-18.04; DISCOVERY-CATALOG.md): every release Wikidata lists for a platform, whether or not
 * it is in the Library, each with a text status (In Library, Not in Library, Storage offline, Match uncertain,
 * Checking library), its year and any review score with its reviewer, or "No rating" when none is sourced. Platforms
 * are in a labelled Starter order, never claimed as most played. A platform's catalog is read only when the person
 * asks,
 * kept on the device with its date, and browsed offline afterwards with filters, a decade choice and a letter jump.
 * Discovery-only releases have no Play; a catalog favorite links to the Library's Favorite once the game is there.
 * Nothing is ever downloaded or acquired.
 */
private data class CatalogReadProgress(val done: Int, val total: Int)

@Composable
internal fun DiscoverPanel(
    theme: Theme,
    initialLaunch: com.goldenageretro.launcher.catalog.timemachine.TimeMachineLaunchRequest? = null,
    onClearInitialLaunch: () -> Unit = {},
    onClose: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val tmCfg = com.goldenageretro.launcher.catalog.timemachine.TimeMachineSettingsStore.rememberConfig()
    var keepTimeMachineOpen by rememberSaveable { mutableStateOf(initialLaunch != null) }
    LaunchedEffect(initialLaunch?.requestId) {
        if (initialLaunch != null) keepTimeMachineOpen = true
    }
    if (initialLaunch != null ||
        keepTimeMachineOpen ||
        tmCfg.discoverMode == com.goldenageretro.launcher.catalog.timemachine.DiscoverPresentationMode.TIME_MACHINE
    ) {
        com.goldenageretro.launcher.catalog.timemachine.TimeMachineDiscoverDialog(
            theme = theme,
            initialLaunch = initialLaunch,
            onSwitchToClassic = {
                keepTimeMachineOpen = false
                onClearInitialLaunch()
                com.goldenageretro.launcher.catalog.timemachine.TimeMachineSettingsStore.update(context) {
                    it.copy(discoverMode = com.goldenageretro.launcher.catalog.timemachine.DiscoverPresentationMode.CLASSIC_DISCOVER)
                }
            },
            onClose = {
                keepTimeMachineOpen = false
                onClose()
            },
        )
        return
    }
    ClassicDiscoverPanel(theme, com.goldenageretro.launcher.catalog.timemachine.LocalReturnToHop.current ?: onClose)
}

@Composable
private fun ClassicDiscoverPanel(theme: Theme, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val cache = remember { CatalogCache(context) }
    val favorites = remember { CatalogFavorites(context) }
    var platform by remember { mutableStateOf<String?>(null) }
    var list by remember { mutableStateOf<CatalogList?>(null) }
    var matcher by remember { mutableStateOf<LibraryMatcher?>(null) }
    var reading by remember { mutableStateOf<CatalogReadProgress?>(null) }
    var filter by remember { mutableStateOf(CatalogFilter.All) }
    var decade by remember { mutableStateOf<Int?>(null) }
    var faved by remember { mutableStateOf(favorites.read()) }
    var status by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var activeEra by remember { mutableStateOf(DiscoverEra.ALL) }
    val eras = DiscoverEra.entries
    val eraLabels = eras.map { resources.getString(it.labelRes) }
    val activeEraLabel = resources.getString(activeEra.labelRes)
    val listState = rememberLazyListState()
    val deckBus = LocalThorDeckBus.current
    SideEffect {
        deckBus?.discover = ThorDiscoverDeckState(
            selectedPlatformName = platform?.let(SearchLibrary::systemName),
            activeEra = activeEraLabel,
            eras = eraLabels,
            onSelectEra = { picked ->
                val idx = eraLabels.indexOf(picked)
                if (idx >= 0) activeEra = eras[idx]
            },
            onAllPlatforms = { platform = null; list = null; refresh++ },
            onClose = onClose,
        )
    }
    DisposableEffect(deckBus) { onDispose { deckBus?.discover = null } }
    LaunchedEffect(Unit) {
        matcher = withContext(Dispatchers.IO) {
            try { LibraryMatcher.load(context) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        }
    }
    LaunchedEffect(platform, refresh) { list = platform?.let { p -> withContext(Dispatchers.IO) { cache.read(p) } } }
    fun read(p: String) {
        if (reading != null) return
        reading = CatalogReadProgress(0, 0); status = null
        scope.launch {
            val fetched = withContext(Dispatchers.IO) {
                try { WikidataCatalog.fetch(AppProviderPauses.client(context), p) { done,
                    total -> reading = CatalogReadProgress(done, total) } }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            }
            reading = null
            if (fetched == null) status = resources.getString(R.string.discover_unreachable)
            else { withContext(Dispatchers.IO) { cache.save(fetched) }; list = fetched }
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        RegisterLocalCompanionInput()
        LibraryDialogInput()
        Column(Modifier.widthIn(max = 880.dp).fillMaxWidth().padding(16.dp)
            .themedSurface(theme)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT),
                RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val chosen = platform
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Copy(stringResource(R.string.discover_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
                Action("Time Machine", theme, compact = true) {
                    com.goldenageretro.launcher.catalog.timemachine.TimeMachineSettingsStore.update(context) {
                        it.copy(discoverMode = com.goldenageretro.launcher.catalog.timemachine.DiscoverPresentationMode.TIME_MACHINE)
                    }
                }
            }
            if (chosen == null) {
                DiscoverPlatformGrid(
                    theme = theme, eras = eras, activeEra = activeEra,
                    onSelectEra = { activeEra = it },
                    onPickPlatform = { p -> platform = p; filter = CatalogFilter.All; decade = null },
                )
            } else {
                DiscoverCatalogView(
                    theme = theme, context = context, resources = resources, scope = scope, chosen = chosen,
                    shown = list, matcher = matcher, filter = filter, decade = decade, faved = faved,
                    favorites = favorites, listState = listState, reading = reading,
                    onFilterChange = { filter = it }, onDecadeChange = { decade = it },
                    onRead = ::read, onFavedChange = { faved = it }, onStatus = { status = it },
                    onMatcherReloaded = { matcher = it },
                    onBackToPlatforms = { platform = null; list = null; refresh++ },
                )
            }
            status?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
            GamepadHintBar(theme, stringResource(R.string.hint_discover_bar))
            Action(stringResource(R.string.reel_close), theme, Modifier.fillMaxWidth(), action = onClose)
        }
    }
}

@Composable
private fun DiscoverPlatformGrid(
    theme: Theme,
    eras: List<DiscoverEra>,
    activeEra: DiscoverEra,
    onSelectEra: (DiscoverEra) -> Unit,
    onPickPlatform: (String) -> Unit,
) {
    Copy(stringResource(R.string.discover_starter_order), theme, MetricRole.CAPTION, ColorRole.MUTED)
    FlowRow(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        eras.forEach { era ->
            Action(stringResource(era.labelRes), theme, compact = true, primary = era == activeEra) {
                onSelectEra(era)
            }
        }
    }
    val filteredPlatforms = WikidataCatalog.PLATFORMS.keys.toList().filter { p ->
        activeEra == DiscoverEra.ALL || discoverPlatformEra(p) == activeEra
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cols = when {
            maxWidth >= 660.dp -> 3
            maxWidth >= 420.dp -> 2
            else -> 1
        }
        val rows = filteredPlatforms.chunked(cols)
        LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(rows) { _, row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { p ->
                        val era = discoverPlatformEra(p)
                        var cardFocused by remember { mutableStateOf(false) }
                        val cardBg = if (cardFocused) theme.ink(ColorRole.FOCUS).copy(alpha = 0.16f)
                        else theme.ink(ColorRole.INSET).copy(alpha = 0.85f)
                        val cardEdge = if (cardFocused) theme.ink(ColorRole.FOCUS)
                        else theme.ink(ColorRole.MUTED).copy(alpha = 0.35f)
                        Column(
                            Modifier.weight(1f).onFocusChanged { cardFocused = it.isFocused }
                                .background(cardBg, RoundedCornerShape(12.dp))
                                .border(if (cardFocused) 2.dp else 1.dp, cardEdge, RoundedCornerShape(12.dp))
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) { onPickPlatform(p) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Copy(
                                SearchLibrary.systemName(p), theme, MetricRole.CAPTION,
                                if (cardFocused) ColorRole.FOCUS else ColorRole.TEXT, weight = 700, maxLines = 1,
                            )
                            Copy(
                                stringResource(era.labelRes), theme, MetricRole.CAPTION, ColorRole.FOCUS,
                                maxLines = 1, scale = 0.82f,
                            )
                        }
                    }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun DiscoverCatalogView(
    theme: Theme,
    context: android.content.Context,
    resources: android.content.res.Resources,
    scope: kotlinx.coroutines.CoroutineScope,
    chosen: String,
    shown: CatalogList?,
    matcher: LibraryMatcher?,
    filter: CatalogFilter,
    decade: Int?,
    faved: Set<String>,
    favorites: CatalogFavorites,
    listState: androidx.compose.foundation.lazy.LazyListState,
    reading: CatalogReadProgress?,
    onFilterChange: (CatalogFilter) -> Unit,
    onDecadeChange: (Int?) -> Unit,
    onRead: (String) -> Unit,
    onFavedChange: (Set<String>) -> Unit,
    onStatus: (String?) -> Unit,
    onMatcherReloaded: (LibraryMatcher?) -> Unit,
    onBackToPlatforms: () -> Unit,
) {
    if (shown == null) {
        Copy(stringResource(R.string.discover_not_read), theme, MetricRole.CAPTION)
        Action(
            stringResource(R.string.discover_read), theme, Modifier.fillMaxWidth(), primary = true,
        ) { onRead(chosen) }
    } else {
        Copy(
            stringResource(
                R.string.discover_source, shown.releases.size, shown.total,
                DateUtils.getRelativeTimeSpanString(shown.fetchedAt),
            ),
            theme, MetricRole.CAPTION, ColorRole.MUTED,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CatalogFilter.entries.forEach { f ->
                Action(
                    stringResource(filterName(f)), theme, compact = true, primary = f == filter,
                ) { onFilterChange(f) }
            }
            Action(
                decade?.let { stringResource(R.string.discover_decade, it) }
                    ?: stringResource(R.string.discover_any_decade),
                theme, compact = true,
            ) {
                val decades = shown.releases.mapNotNull { it.year?.div(10)?.times(10) }.distinct().sorted()
                onDecadeChange(if (decades.isEmpty()) null else decades.getOrNull(decades.indexOf(decade ?: -1) + 1))
            }
        }
        val rows = shown.releases.filter { r -> decade == null || r.year?.div(10)?.times(10) == decade }
            .map { r -> r to (matcher?.match(shown.platform, r) ?: (MatchState.Checking to null)) }
            .filter { (r, s) ->
                when (filter) {
                    CatalogFilter.All -> true
                    CatalogFilter.NotInLibrary -> s.first == MatchState.NotInLibrary
                    CatalogFilter.InLibrary -> s.first == MatchState.InLibrary || s.first == MatchState.StorageOffline
                    CatalogFilter.Uncertain -> s.first == MatchState.Uncertain
                    CatalogFilter.Rated -> r.scores.isNotEmpty()
                }
            }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ('A'..'Z').forEach { letter ->
                Action(letter.toString(), theme, compact = true) {
                    val at = rows.indexOfFirst { it.first.title.uppercase().startsWith(letter) }
                    if (at >= 0) scope.launch { listState.scrollToItem(at) }
                }
            }
        }
        Copy(stringResource(R.string.discover_count, rows.size), theme, MetricRole.CAPTION)
        LazyColumn(Modifier.heightIn(max = 420.dp), state = listState) {
            itemsIndexed(rows, key = { _, row -> row.first.qid }) { _, (release, match) ->
                val (state, local) = match
                val score = release.scores.firstOrNull()?.let { (value, by) ->
                    stringResource(R.string.discover_score, value, by)
                } ?: stringResource(R.string.discover_no_rating)
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Copy(release.title + (release.year?.let { " ($it)" } ?: ""), theme, maxLines = 2)
                    Copy(
                        "${stringResource(stateName(state))} · $score", theme, MetricRole.CAPTION,
                        if (state == MatchState.InLibrary) ColorRole.ACCENT else ColorRole.MUTED,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val isFav = release.qid in faved
                        Action(
                            stringResource(if (isFav) R.string.discover_unfavorite else R.string.discover_favorite),
                            theme, compact = true,
                        ) { if (favorites.set(release.qid, !isFav)) onFavedChange(favorites.read()) }
                        if (isFav && local != null && state == MatchState.InLibrary && local.favorite != true) {
                            Action(stringResource(R.string.discover_link_favorite), theme, compact = true) {
                                scope.launch {
                                    val write = withContext(Dispatchers.IO) {
                                        try { LibraryShelf.open(context).favorite(local, true) }
                                        catch (cancelled: CancellationException) { throw cancelled }
                                        catch (_: Exception) { null }
                                    }
                                    onStatus(
                                        resources.getString(
                                            if (write == ShelfWrite.Saved) R.string.discover_linked
                                            else R.string.discover_not_linked,
                                        ),
                                    )
                                    onMatcherReloaded(
                                        withContext(Dispatchers.IO) {
                                            try { LibraryMatcher.load(context) }
                                            catch (cancelled: CancellationException) { throw cancelled }
                                            catch (_: Exception) { null }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Action(stringResource(R.string.discover_refresh), theme, compact = true) { onRead(chosen) }
    }
    reading?.let { (done, total) ->
        Copy(stringResource(R.string.discover_reading, done, total), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
    Action(stringResource(R.string.discover_platforms), theme, compact = true, action = onBackToPlatforms)
}

private fun filterName(filter: CatalogFilter): Int = when (filter) {
    CatalogFilter.All -> R.string.discover_all
    CatalogFilter.NotInLibrary -> R.string.discover_not_in_library
    CatalogFilter.InLibrary -> R.string.discover_in_library
    CatalogFilter.Uncertain -> R.string.discover_uncertain
    CatalogFilter.Rated -> R.string.discover_rated
}

private fun stateName(state: MatchState): Int = when (state) {
    MatchState.InLibrary -> R.string.discover_in_library
    MatchState.NotInLibrary -> R.string.discover_not_in_library
    MatchState.StorageOffline -> R.string.discover_offline
    MatchState.Uncertain -> R.string.discover_uncertain
    MatchState.Checking -> R.string.discover_checking
}

private enum class DiscoverEra(@param:androidx.annotation.StringRes val labelRes: Int) {
    ALL(R.string.discover_era_all),
    BIT_8(R.string.discover_era_8bit),
    BIT_16(R.string.discover_era_16bit),
    BIT_32_64(R.string.discover_era_32_64bit),
    BIT_128(R.string.discover_era_128bit),
    HANDHELDS(R.string.discover_era_handhelds),
}

private fun discoverPlatformEra(platformId: String): DiscoverEra = when (platformId) {
    "gameboy", "gameboy-color", "gameboy-advance", "game-gear", "atari-lynx",
    "neo-geo-pocket", "neo-geo-pocket-color", "wonderswan", "wonderswan-color",
    "nintendo-ds", "nintendo-3ds", "psp", "ps-vita" -> DiscoverEra.HANDHELDS
    "atari-2600", "atari-7800", "nes", "famicom-disk", "master-system", "sg-1000" -> DiscoverEra.BIT_8
    "super-nintendo", "mega-drive", "pc-engine", "pc-engine-cd", "sega-cd" -> DiscoverEra.BIT_16
    "playstation", "saturn", "nintendo-64", "sega-32x", "atari-jaguar", "virtual-boy" -> DiscoverEra.BIT_32_64
    else -> DiscoverEra.BIT_128
}
