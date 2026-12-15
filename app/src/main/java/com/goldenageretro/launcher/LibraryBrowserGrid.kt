/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.apps.DeviceGameMatches
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.shortcuts.StreamLeftRunning
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.GenreSearchCoverage
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibrarySelectionSnapshot
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.LibraryView
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import java.util.UUID

/** Grouped rendering inputs for [LibraryCardsArea]. */
internal data class LibraryCardsData(
    val art: GameArt,
    val coverStyle: CoverStyle,
    val talk: TalkState,
    val voice: TalkHold,
    val message: String?,
    val partlyFailed: Boolean,
    val gridFailed: Boolean,
    val gridLoading: Boolean,
    val countsLoading: Boolean,
    val pageLoading: Boolean,
    val changesUnknown: Boolean,
    val changesUncertain: Boolean,
    val filterActive: Boolean,
    val localOnly: Boolean,
    val localShown: Boolean,
    val localLookupReady: Boolean,
    val section: LocalSection,
    val words: String,
    val selecting: Boolean,
    val selection: LibrarySelectionOwner?,
    val composedSelections: MutableMap<UUID, Int>,
    val query: LibraryQuery?,
    val matched: List<LibraryGamePreview>?,
    val matchSorted: Boolean,
    val orderedMatches: LibraryOrderedMatches?,
    val shownGames: List<LibraryGamePreview>,
    val genreSearch: LibraryQuery.Ready?,
    val lastCount: Pair<QueryOccurrence, GenreSearchCoverage.Coverage.Counted>?,
    val emptyLibraryCopy: Int,
    val favoritesOnly: Boolean,
    val hiddenOnly: Boolean,
    val offer: Offer?,
    val view: PlatformLibraryView?,
    val narrow: Boolean,
    val gap: Dp,
    val grid: LazyGridState,
    val numbers: NumberFormat,
    val previewPicture: List<ProofCardPlacement>?,
    val proofCardRenders: MutableMap<String, ProofCardRender>,
    val cardReturnGameKey: String?,
    val cardFocus: FocusRequester,
    val anchor: LibraryGridAnchor,
    val anchorFocusKey: String?,
    val anchorCardFocus: FocusRequester,
    val anchorSettled: Boolean,
    val searchFirst: Boolean,
    val focusRestored: Boolean,
    val proofSearchFocusGameKey: String?,
    val renderedAuthority: PlayWithAuthority,
    val viewing: String?,
    val cardFooterHeights: HeaderUnits,
    val hostView: View,
    val railCollapsed: Boolean = false,
)

/** Both displays must index the same order, including the A–Z view of a ranked search. */
internal fun LibraryCardsData.displayedGames(): List<LibraryGamePreview> = when {
    query != null && matchSorted && orderedMatches != null -> orderedMatches.games
    query != null -> matched.orEmpty()
    else -> shownGames
}

/** Callbacks triggered by card focus, selection, options, details, play, and favorite interactions. */
@Stable
internal data class LibraryCardsActions(
    val onCardFocus: (gameKey: String, isFocused: Boolean, hasFocus: Boolean) -> Unit,
    val onCardOptions: (LibraryGamePreview, Any?, LibrarySelectionSnapshot?) -> Unit,
    val onCardOpen: (LibraryGamePreview, Any?, LibrarySelectionSnapshot?) -> Unit,
    val onPlay: (LibraryGamePreview) -> Unit,
    val onFavorite: (LibraryGamePreview) -> Unit,
)

/** Bounded scrolling placeholder text for loading, empty, or error library states (baseline 179). */
@Composable
internal fun LibraryPlaceholder(theme: Theme, text: String, color: ColorRole = ColorRole.MUTED) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { Copy(text, theme, color = color) }

/** Main cards/status viewport for [LibraryBrowser] across List, Grid, Carousel, and search results. */
@Composable
internal fun ColumnScope.LibraryCardsArea(
    theme: Theme,
    data: LibraryCardsData,
    actions: LibraryCardsActions,
    openInstalled: @Composable () -> Unit = {},
) {
    val freshGenreCoverage = data.genreSearch?.genres as? GenreSearchCoverage.Coverage.Counted
    val genreCoverage = freshGenreCoverage ?: data.lastCount?.takeIf {
        it.first === data.genreSearch?.occurrence
    }?.second
    val genreUnknown = freshGenreCoverage != null && freshGenreCoverage.missing > 0 &&
        freshGenreCoverage.missing == freshGenreCoverage.eligible && data.matched?.isEmpty() == true
    LibraryCardsStatusBanners(theme, data, freshGenreCoverage, genreCoverage, genreUnknown)
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val layout = theme.view(data.view?.filter?.platformId)
        val cardHeight = if (data.narrow && layout == LibraryView.LIST) {
            LocalDensity.current.compactLibraryCardHeight(theme, maxHeight, data.cardFooterHeights.tallest)
        } else maxHeight
        val cards = data.displayedGames()
        val gameStatus = when {
            data.query is LibraryQuery.Loading -> stringResource(R.string.browser_searching)
            data.query is LibraryQuery.Unavailable -> stringResource(R.string.browser_unavailable)
            data.query is LibraryQuery.NoLibrary -> stringResource(data.emptyLibraryCopy)
            genreUnknown && cards.isEmpty() -> stringResource(R.string.voice_genre_none)
            data.genreSearch != null && freshGenreCoverage == null && cards.isEmpty() ->
                stringResource(R.string.browser_genre_no_matches)
            data.query != null && cards.isEmpty() ->
                stringResource(R.string.browser_no_matches, data.query.context.words)
            else -> null
        }
        when {
            data.talk.asking() -> Column(
                Modifier.fillMaxSize().background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
                    .padding(theme.metric(MetricRole.GAP).dp),
                verticalArrangement = Arrangement.spacedBy(theme.tight()),
            ) { TalkQuestion(theme, data.talk, data.voice.controller, data.voice.allow) }
            data.localOnly && data.localShown -> LazyColumn(
                Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(data.gap),
            ) { localItems(theme, data.section) }
            data.localOnly && !data.localLookupReady ->
                LibraryPlaceholder(theme, stringResource(R.string.browser_searching))
            data.localOnly ->
                LibraryPlaceholder(theme, stringResource(R.string.browser_no_matches, data.words.trim()))
            data.previewPicture != null -> ProofRefreshPicture(theme, data.previewPicture)
            data.query != null && data.localShown -> {
                val searchCols = libraryListCardColumns(data.narrow, maxWidth.value, data.railCollapsed)
                LazyVerticalGrid(
                    GridCells.Fixed(searchCols), Modifier.testTag(BROWSER_GRID), state = data.grid,
                    horizontalArrangement = Arrangement.spacedBy(data.gap),
                    verticalArrangement = Arrangement.spacedBy(data.gap),
                ) {
                    localItems(theme, data.section)
                    item(key = LibraryGridAnchor.HEADER, span = { GridItemSpan(maxLineSpan) }) {
                        Copy(
                            stringResource(
                                R.string.search_group_games,
                                data.matched?.size?.let(data.numbers::format) ?: "—",
                            ),
                            theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600,
                        )
                    }
                    if (gameStatus != null) item(key = GAMES_STATUS, span = { GridItemSpan(maxLineSpan) }) {
                        Copy(
                            gameStatus, theme, MetricRole.CAPTION,
                            if (data.query is LibraryQuery.Unavailable) ColorRole.ACCENT else ColorRole.MUTED,
                        )
                    } else libraryGameCards(theme, data, actions, layout, cardHeight, cards)
                }
            }
            data.query is LibraryQuery.Loading -> LibraryPlaceholder(theme, stringResource(R.string.browser_searching))
            data.query is LibraryQuery.Unavailable ->
                LibraryPlaceholder(theme, stringResource(R.string.browser_unavailable), ColorRole.ACCENT)
            data.query is LibraryQuery.NoLibrary -> LibraryPlaceholder(theme, stringResource(data.emptyLibraryCopy))
            data.query != null && cards.isEmpty() -> LibraryPlaceholder(theme, checkNotNull(gameStatus))
            data.query == null && data.gridFailed ->
                LibraryPlaceholder(theme, stringResource(R.string.browser_unavailable), ColorRole.ACCENT)
            data.query == null && data.shownGames.isEmpty() && (data.gridLoading || data.countsLoading) ->
                LibraryPlaceholder(theme, stringResource(R.string.browser_loading))
            data.offer == Offer.OPEN_HIDDEN ->
                LibraryPlaceholder(theme, stringResource(R.string.browser_all_hidden), ColorRole.TEXT)
            data.offer == Offer.ADD_FOLDERS -> Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(data.gap),
            ) {
                openInstalled()
                Copy(stringResource(data.emptyLibraryCopy), theme, color = ColorRole.TEXT)
            }
            data.query == null && !data.pageLoading && data.shownGames.isEmpty() -> LibraryPlaceholder(
                theme,
                stringResource(
                    when {
                        data.favoritesOnly -> R.string.browser_no_favorites
                        data.hiddenOnly -> R.string.browser_no_hidden
                        else -> R.string.browser_none_here
                    },
                ),
            )
            layout == LibraryView.CAROUSEL -> LazyHorizontalGrid(
                GridCells.Fixed(1),
                Modifier.testTag(BROWSER_GRID).align(Alignment.Center).fillMaxWidth()
                    .height(carouselHeight(maxWidth, maxHeight)).padding(vertical = data.gap),
                state = data.grid, horizontalArrangement = Arrangement.spacedBy(data.gap),
                verticalArrangement = Arrangement.spacedBy(data.gap),
            ) { libraryGameCards(theme, data, actions, layout, cardHeight, cards) }
            layout == LibraryView.GRID -> LazyVerticalGrid(
                GridCells.Adaptive(GRID_CELL_MIN), Modifier.testTag(BROWSER_GRID), state = data.grid,
                horizontalArrangement = Arrangement.spacedBy(data.gap),
                verticalArrangement = Arrangement.spacedBy(data.gap),
            ) { libraryGameCards(theme, data, actions, layout, cardHeight, cards) }
            else -> {
                val listCols = libraryListCardColumns(data.narrow, maxWidth.value, data.railCollapsed)
                LazyVerticalGrid(
                    GridCells.Fixed(listCols), Modifier.testTag(BROWSER_GRID), state = data.grid,
                    horizontalArrangement = Arrangement.spacedBy(data.gap),
                    verticalArrangement = Arrangement.spacedBy(data.gap),
                ) { libraryGameCards(theme, data, actions, layout, cardHeight, cards) }
            }
        }
    }
}

/**
 * The grid gets the space left after notices. Fit a whole list card there by shrinking only its weighted picture.
 * With an IME or oversized footer the list can still scroll. Keep room for the title and full-size actions.
 */
internal fun Density.compactLibraryCardHeight(theme: Theme, viewport: Dp, footerPx: Int): Dp {
    val inset = (theme.tight() / 1.5f).roundToPx()
    val footer = maxOf(footerPx, CARD_BUTTON.roundToPx())
    val title = theme.metric(MetricRole.ACTION).dp.roundToPx()
    val minimum = (title + footer + inset * 3).toDp()
    return maxOf(minimum, minOf(NARROW_CARD, viewport))
}

@Composable
private fun LibraryCardsStatusBanners(
    theme: Theme,
    data: LibraryCardsData,
    freshGenreCoverage: GenreSearchCoverage.Coverage.Counted?,
    genreCoverage: GenreSearchCoverage.Coverage.Counted?,
    genreUnknown: Boolean,
) {
    talkLine(data.talk)?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2) }
    StreamLeftRunning(theme)
    data.message?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2) }
    if (data.partlyFailed && !data.gridFailed && data.query !is LibraryQuery.Unavailable) {
        Copy(
            stringResource(R.string.browser_partly_unavailable), theme, MetricRole.CAPTION, ColorRole.ACCENT,
            maxLines = 2,
        )
    }
    if (data.changesUnknown) {
        Copy(
            stringResource(R.string.browser_changes_unavailable), theme, MetricRole.CAPTION, ColorRole.ACCENT,
            maxLines = 2,
        )
    }
    if (data.changesUncertain && data.filterActive && !data.localOnly) {
        Copy(
            stringResource(R.string.browser_changes_uncertain), theme, MetricRole.CAPTION, ColorRole.ACCENT,
            maxLines = 2,
        )
    }
    if (genreCoverage != null && genreCoverage.missing > 0) {
        val count = NumberFormat.getIntegerInstance().format(genreCoverage.missing)
        Copy(
            pluralStringResource(
                when {
                    genreUnknown -> R.plurals.voice_genre_all_missing
                    freshGenreCoverage != null -> R.plurals.voice_genre_some_missing
                    else -> R.plurals.browser_genre_last_checked
                },
                genreCoverage.missing, count,
            ),
            theme, MetricRole.CAPTION, ColorRole.MUTED,
        )
    } else if (data.genreSearch != null && genreCoverage == null) {
        Copy(stringResource(R.string.browser_genre_coverage_pending), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
    if (data.words.isNotBlank() && !data.selecting) DeviceGameMatches(theme, data.words)
}

/** A newer rendering for the same key must survive removal of the older result. */
@Composable
internal fun rememberCardProof(
    occurrence: QueryOccurrence,
    gameKey: String,
    renders: MutableMap<String, ProofCardRender>,
): ProofCardRender {
    val render = remember(occurrence, gameKey) { ProofCardRender(occurrence) }
    DisposableEffect(render, renders) {
        renders[gameKey] = render
        onDispose { if (renders[gameKey] === render) renders.remove(gameKey) }
    }
    return render
}

/** A departing lazy item can briefly share a game ID with its replacement in the same selection. */
@Composable
internal fun RegisterSelectionCard(owner: LibrarySelectionOwner?, id: UUID, counts: MutableMap<UUID, Int>) {
    DisposableEffect(owner, id, counts) {
        counts[id] = (counts[id] ?: 0) + 1
        onDispose {
            val count = (counts[id] ?: 1) - 1
            if (count <= 0) counts.remove(id) else counts[id] = count
        }
    }
}

private fun LazyGridScope.libraryGameCards(
    theme: Theme,
    data: LibraryCardsData,
    actions: LibraryCardsActions,
    layout: LibraryView,
    cardHeight: androidx.compose.ui.unit.Dp,
    shown: List<LibraryGamePreview>,
) = itemsIndexed(shown, key = { _, g -> g.gameId.toString() }) { index, game ->
    val gameKey = game.gameId.toString()
    val renderOccurrence = (data.query as? LibraryQuery.Ready)?.occurrence
    val proofRender = renderOccurrence?.let { rememberCardProof(it, gameKey, data.proofCardRenders) }
    if (data.selecting) RegisterSelectionCard(data.selection, game.gameId, data.composedSelections)
    val selectionSnapshot = if (data.selecting) data.selection?.snapshot else null
    val focusChain = Modifier
        .then(if (gameKey == data.cardReturnGameKey) Modifier.focusRequester(data.cardFocus) else Modifier)
        .then(if (gameKey == data.anchorFocusKey) Modifier.focusRequester(data.anchorCardFocus) else Modifier)
        .onFocusChanged { actions.onCardFocus(gameKey, it.isFocused, it.hasFocus) }
    val primaryCard = index == 0 && !data.searchFirst && !data.focusRestored && data.anchorSettled
    val cardSelection = if (data.selecting) data.selection?.token ?: data.renderedAuthority else null
    val cardTicked = if (data.selecting && game.gameId in data.selection?.knownIds.orEmpty()) {
        game.gameId in data.selection?.visible.orEmpty()
    } else null
    val cardOptions: () -> Unit = { actions.onCardOptions(game, cardSelection, selectionSnapshot) }
    val cardOpen: () -> Unit = { actions.onCardOpen(game, cardSelection, selectionSnapshot) }
    val isViewingThis = gameKey == data.viewing
    if (layout == LibraryView.LIST) {
        ShelfCard(
            theme, game, data.art, data.coverStyle, index.toLong() + 1L,
            Modifier.height(cardHeight).then(focusChain),
            primary = primaryCard, footerHeights = data.cardFooterHeights, selectionOccurrence = cardSelection,
            ticked = cardTicked, active = isViewingThis, onOptions = cardOptions, onOpen = cardOpen,
            onPlay = { actions.onPlay(game) }, onFavorite = { actions.onFavorite(game) }, proofRender = proofRender,
        )
    } else {
        CoverCell(
            theme, game, data.art, data.coverStyle, index.toLong() + 1L, layout,
            Modifier.coverCellSize(layout).then(focusChain),
            primary = primaryCard, ticked = cardTicked, selectionOccurrence = cardSelection, active = isViewingThis,
            onOptions = cardOptions, onOpen = cardOpen, proofRender = proofRender,
        )
    }
}
