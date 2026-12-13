/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibrarySelectionAction
import com.goldenageretro.persistence.ShelfPlatform
import com.goldenageretro.persistence.UnifiedLibrarySummary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import java.text.NumberFormat

internal data class DisplayedUnified(val view: BrowseView, val summary: UnifiedLibrarySummary)

/**
 * Multi-select batch action bar extracted from [LibraryBrowser] so selection controls stay cohesive and testable.
 */
@Composable
internal fun LibrarySelectionBar(
    theme: Theme,
    owner: LibrarySelectionOwner?,
    renderedAuthority: PlayWithAuthority,
    allCount: Long?,
    numbers: NumberFormat,
    narrow: Boolean,
    screenScraperReady: Boolean,
    liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    canOpenFavoriteJobs: (Any) -> Boolean,
    canEndSelecting: (Any) -> Boolean,
    onCapture: (LibraryCaptureMode, Boolean, Boolean, Boolean) -> Unit,
    onOpenFavoriteJobs: () -> Unit,
    onOpenCaptureHistory: (LibrarySelectionOwner) -> Unit,
    onEndSelecting: () -> Unit,
) {
    val barShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    WrapRow(
        gap = 8.dp,
        lineGap = 4.dp,
        modifier = Modifier.fillMaxWidth()
            .background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.95f), barShape)
            .border(1.dp, theme.ink(ColorRole.ACCENT), barShape)
            .padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
    ) {
        val amount = owner?.snapshot?.selectedCount
        val selected = (amount ?: 0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val token = owner?.token ?: renderedAuthority
        fun owned(at: Any, act: () -> Unit) {
            if (owner != null && at === owner.token && liveSelection(owner, renderedAuthority)) act()
        }
        Copy(
            if (amount == null) stringResource(R.string.selection266_loading)
            else pluralStringResource(R.plurals.batch_selected, selected, numbers.format(amount)),
            theme,
            color = ColorRole.ACCENT,
            weight = 700,
            maxLines = 1,
        )
        if (owner?.busy == true) {
            Copy(if (owner.capturing) stringResource(R.string.selection266_preparing)
                else stringResource(R.string.selection266_copying, numbers.format(owner.copied)),
                theme, MetricRole.CAPTION, ColorRole.MUTED)
            OwnedAction(stringResource(R.string.selection266_stop), theme, token, compact = true) { at ->
                owned(at) { owner.stop() }
            }
        } else if (owner?.uncertain == true) {
            OwnedAction(stringResource(R.string.play_with_retry), theme, token, compact = true) { at ->
                owned(at) { owner.resolve { liveSelection(owner, renderedAuthority) } }
            }
        } else if (owner != null && amount != null) {
            if (allCount != null && allCount > 0) {
                OwnedAction(stringResource(R.string.batch_select_all, numbers.format(allCount)),
                    theme, token, compact = true) { at ->
                    owned(at) { onCapture(LibraryCaptureMode.AllMatches, true, false, false) }
                }
            }
            if (amount > 0) {
                if (LibraryFavoriteWork.active == null && !LibraryFavoriteWork.pending) {
                    OwnedAction(stringResource(R.string.favorite266_add_selected), theme, token, compact = true) { at ->
                        owned(at) { onCapture(LibraryCaptureMode.Selected, false, true, false) }
                    }
                }
                OwnedAction(stringResource(R.string.freeart_selected), theme, token, primary = true,
                    compact = true) { at ->
                    owned(at) { onCapture(LibraryCaptureMode.Selected, false, false, true) }
                }
                if (screenScraperReady) {
                    OwnedAction(stringResource(R.string.batch_scrape_titles), theme, token, compact = true) { at ->
                        owned(at) { onCapture(LibraryCaptureMode.Selected, false, false, false) }
                    }
                }
                OwnedAction(stringResource(R.string.selection266_clear), theme, token, compact = true) { at ->
                    owned(at) { owner.edit(LibrarySelectionAction.Clear, live = { liveSelection(owner,
                        renderedAuthority) }) }
                }
            }
            if (allCount != null && allCount > 0 && LibraryFavoriteWork.active == null &&
                !LibraryFavoriteWork.pending) {
                OwnedAction(stringResource(R.string.favorite266_add_all, numbers.format(allCount)),
                    theme, token, compact = true) { at ->
                    owned(at) { onCapture(LibraryCaptureMode.AllMatches, false, true, false) }
                }
            }
        }
        OwnedAction(stringResource(R.string.favorite266_jobs), theme, renderedAuthority, compact = true) { at ->
            if (canOpenFavoriteJobs(at)) onOpenFavoriteJobs()
        }
        if (owner != null && !owner.busy && !owner.uncertain) {
            OwnedAction(stringResource(R.string.capture276_history), theme, token, compact = true) { at ->
                owned(at) { onOpenCaptureHistory(owner) }
            }
        }
        OwnedAction(stringResource(R.string.batch_done), theme, token, compact = true) { at ->
            if (canEndSelecting(at)) onEndSelecting()
        }
        owner?.note?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2) }
        if (!narrow) {
            Copy(stringResource(R.string.batch_select_keys), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
        }
    }
}

/** Prefer live, visible focus. Otherwise use the card occupying most of the scrollable viewport. */
internal class LibraryDeckTarget(private val start: Int, private val end: Int, private val focused: String?) {
    private var best = 0
    var index: Int? = null
        private set

    fun consider(at: Int, key: Any, expected: String?, offset: Int, size: Int) {
        // A new query can be composed while the last grid layout still describes the old order.
        if (expected == null || key != expected) return
        val visible = minOf(offset + size, end) - maxOf(offset, start)
        if (visible <= 0) return
        val score = if (focused == expected) Int.MAX_VALUE else visible
        if (score > best || (score == best && at < (index ?: Int.MAX_VALUE))) {
            best = score
            index = at
        }
    }
}

/** An empty grid is only a zero-match result after the current search has completed. */
@StringRes
internal fun deckSearchStatus(query: LibraryQuery?): Int? = when (query) {
    is LibraryQuery.Loading -> R.string.browser_searching
    is LibraryQuery.NoLibrary -> R.string.library_head_empty
    is LibraryQuery.Unavailable -> R.string.play_with_unavailable
    is LibraryQuery.Ready, null -> null
}

/** Publishes the live read-only Library snapshot and callbacks to the dual-screen Lower Command Deck. */
@Composable
internal fun PublishLibraryDeckState(
    deckBus: ThorDeckBus?,
    resources: Resources,
    platformsList: List<ShelfPlatform>,
    platformsKnown: Boolean,
    choiceView: PlatformLibraryView,
    activeCards: List<LibraryGamePreview>,
    focusAnchor: LibraryGridAnchor,
    deckViewName: String,
    selectedView: DeckLibraryView,
    libraryCount: Long?,
    deckTotal: Long?,
    words: String,
    favoritesCount: Long?,
    androidCount: Long? = null,
    nativePortsCount: Long? = null,
    pcSteamCount: Long? = null,
    lettersMode: Boolean,
    platformViewName: @Composable (PlatformLibraryView) -> String,
    onOpenGame: (LibraryGamePreview) -> Unit,
    onPlayGame: (LibraryGamePreview) -> Unit,
    onSelectAll: () -> Unit,
    onSelectFavorites: () -> Unit,
    onSelectPlatform: (String?) -> Unit,
    onClearSearch: () -> Unit,
    onToggleLetters: () -> Unit,
    onOpenRandom: (() -> Unit)?,
    onOpenCollections: (() -> Unit)?,
    onOpenDiscover: (() -> Unit)?,
    onOpenAndroidGames: (() -> Unit)?,
    onOpenNativePorts: () -> Unit,
    onOpenShortcuts: (() -> Unit)?,
    grid: LazyGridState? = null,
    cardsLead: Int = 0,
    selecting: Boolean = false,
    @StringRes searchStatus: Int? = null,
) {
    if (deckBus == null) return
    val rows = platformsList.map { entry ->
        val rowView = remember(entry.platformId, choiceView.collection) {
            PlatformLibraryView(
                LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter(entry.platformId), choiceView.collection,
            )
        }
        // Read the live localized name, even when only the resource configuration changed.
        val name = platformViewName(rowView)
        val count = entry.games.takeIf { platformsKnown }
        val selected = !selectedView.inline && choiceView == rowView
        remember(entry.platformId, name, count, selected) {
            ThorDeckPlatform(entry.platformId, name, count, selected)
        }
    }
    // Let the companion skip the whole strip on query-only updates. Never retain the active game or actions.
    val deckPlatforms = remember(rows) { rows }
    // Read only laid-out cells, even for very large result sets. Pixel scrolling within one card need not
    // republish the deck. Recheck on activation to close the gap between layout and the next SideEffect.
    val highlighted = remember(grid, cardsLead, activeCards, focusAnchor) {
        derivedStateOf<LibraryGamePreview?>(structuralEqualityPolicy()) {
            if (activeCards.isEmpty()) return@derivedStateOf null
            val info = grid?.layoutInfo ?: return@derivedStateOf null
            val vertical = info.orientation == Orientation.Vertical
            // Read live focus here so moving between cards invalidates only the target, not the whole browser.
            val target = LibraryDeckTarget(
                info.viewportStartOffset, info.viewportEndOffset, focusAnchor.deckFocusedCard,
            )
            for (item in info.visibleItemsInfo) {
                val index = item.index - cardsLead
                val game = activeCards.getOrNull(index) ?: continue
                target.consider(
                    index, item.key, game.gameId.toString(), if (vertical) item.offset.y else item.offset.x,
                    if (vertical) item.size.height else item.size.width,
                )
            }
            target.index?.let(activeCards::get)
        }
    }
    PublishLibraryHighlight(highlighted, resources, selecting, onOpenGame, onPlayGame) { deckHighlight ->
        deckBus.library = ThorLibraryDeckState(
            viewName = deckViewName,
            selectedView = selectedView,
            libraryCount = libraryCount,
            searchWords = words,
            searchStatus = searchStatus,
            shownCount = activeCards.size,
            totalCount = deckTotal,
            favoritesCount = favoritesCount,
            androidCount = androidCount,
            nativePortsCount = nativePortsCount,
            pcSteamCount = pcSteamCount,
            lettersMode = lettersMode,
            platforms = deckPlatforms,
            highlight = deckHighlight,
            onSelectAll = onSelectAll,
            onSelectFavorites = onSelectFavorites,
            onSelectPlatform = onSelectPlatform,
            onClearSearch = onClearSearch,
            onToggleLetters = onToggleLetters,
            onOpenRandom = onOpenRandom,
            onOpenCollections = onOpenCollections,
            onOpenDiscover = onOpenDiscover,
            onOpenAndroidGames = onOpenAndroidGames,
            onOpenNativePorts = onOpenNativePorts,
            onOpenShortcuts = onOpenShortcuts,
        )
    }
}

/** Only this restart scope observes card movement. The platform labels above stay put during D-pad navigation. */
@Composable
private fun PublishLibraryHighlight(
    highlighted: State<LibraryGamePreview?>,
    resources: Resources,
    selecting: Boolean,
    onOpenGame: (LibraryGamePreview) -> Unit,
    onPlayGame: (LibraryGamePreview) -> Unit,
    publish: (ThorDeckHighlight?) -> Unit,
) {
    val deckHighlight = highlighted.value?.let { g ->
        val clean = remember(g.title) { GameTitles.release(g.title.orEmpty(), null) }
        ThorDeckHighlight(
            gameKey = g.gameId.toString(),
            title = clean.title,
            system = remember(g, resources, LocalConfiguration.current) { libraryGameSourceLabel(resources, g) },
            subtitle = clean.qualifiers,
            favorite = g.favorite == true,
            onOpen = { if (highlighted.value === g) onOpenGame(g) },
            onPlay = { if (highlighted.value === g) onPlayGame(g) },
            selecting = selecting,
        )
    }
    SideEffect { publish(deckHighlight) }
}
