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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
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
            Copy(stringResource(R.string.selection266_copying, numbers.format(owner.copied)),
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

/**
 * Publishes the live read-only Library snapshot and callbacks to the dual-screen Lower Command Deck.
 */
@Composable
internal fun PublishLibraryDeckState(
    deckBus: ThorDeckBus?,
    resources: Resources,
    platformsList: List<ShelfPlatform>,
    platformsKnown: Boolean,
    choiceView: PlatformLibraryView,
    activeCards: List<LibraryGamePreview>,
    focusedGameKey: String?,
    deckViewName: String,
    deckTotal: Long?,
    words: String,
    favoritesCount: Long?,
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
    onOpenShortcuts: (() -> Unit)?,
) {
    if (deckBus == null) return
    val deckPlatforms = platformsList.map { entry ->
        val filter = LibraryPlatformFilter(entry.platformId)
        val rowView = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, filter, choiceView.collection)
        ThorDeckPlatform(
            id = entry.platformId,
            name = platformViewName(rowView),
            count = entry.games.takeIf { platformsKnown },
            selected = choiceView == rowView,
        )
    }
    val highlighted = activeCards.firstOrNull { it.gameId.toString() == focusedGameKey }
        ?: activeCards.firstOrNull()
    val deckHighlight = highlighted?.let { g ->
        val clean = GameTitles.release(g.title ?: "", null)
        ThorDeckHighlight(
            title = clean.title,
            system = libraryGameSourceLabel(resources, g),
            subtitle = clean.qualifiers,
            favorite = g.favorite == true,
            onOpen = { onOpenGame(g) },
            onPlay = { onPlayGame(g) },
        )
    }
    SideEffect {
        deckBus.library = ThorLibraryDeckState(
            viewName = deckViewName,
            searchWords = words,
            shownCount = activeCards.size,
            totalCount = deckTotal,
            favoritesCount = favoritesCount,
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
            onOpenShortcuts = onOpenShortcuts,
        )
    }
}
