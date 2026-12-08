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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
internal class LibraryCardsData(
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
)

/** Callbacks triggered by card focus, selection, options, details, play, and favorite interactions. */
internal class LibraryCardsActions(
    val onCardFocus: (gameKey: String, isFocused: Boolean, hasFocus: Boolean) -> Unit,
    val onCardOptions: (LibraryGamePreview, LibrarySelectionSnapshot?) -> Unit,
    val onCardOpen: (LibraryGamePreview, LibrarySelectionSnapshot?) -> Unit,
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
) {
    talkLine(data.talk)?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2) }
    StreamLeftRunning(theme)
    data.message?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2) }
    if (data.partlyFailed && !data.gridFailed && data.query !is LibraryQuery.Unavailable) {
        Copy(stringResource(R.string.browser_partly_unavailable), theme, MetricRole.CAPTION, ColorRole.ACCENT,
            maxLines = 2)
    }
    if (data.changesUnknown) {
        Copy(stringResource(R.string.browser_changes_unavailable), theme, MetricRole.CAPTION, ColorRole.ACCENT,
            maxLines = 2)
    }
    if (data.changesUncertain && data.filterActive && !data.localOnly) {
        Copy(stringResource(R.string.browser_changes_uncertain), theme, MetricRole.CAPTION, ColorRole.ACCENT,
            maxLines = 2)
    }
    val freshGenreCoverage = data.genreSearch?.genres as? GenreSearchCoverage.Coverage.Counted
    val genreCoverage = freshGenreCoverage ?: data.lastCount?.takeIf {
        it.first === data.genreSearch?.occurrence
    }?.second
    val genreUnknown = freshGenreCoverage != null && freshGenreCoverage.missing > 0 &&
        freshGenreCoverage.missing == freshGenreCoverage.eligible && data.matched?.isEmpty() == true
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
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val cardHeight = if (data.narrow) NARROW_CARD else maxHeight
        val layout = theme.view(data.view?.filter?.platformId)
        val cards = when {
            data.query != null && data.matchSorted && data.orderedMatches != null -> data.orderedMatches.games
            data.query != null -> data.matched.orEmpty()
            else -> data.shownGames
        }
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

        fun LazyGridScope.gameCards(shown: List<LibraryGamePreview>) =
            itemsIndexed(shown, key = { _, g -> g.gameId.toString() }) { index, game ->
                val gameKey = game.gameId.toString()
                val renderOccurrence = (data.query as? LibraryQuery.Ready)?.occurrence
                val proofRender = remember(renderOccurrence, gameKey) { renderOccurrence?.let(::ProofCardRender) }
                DisposableEffect(proofRender, gameKey) {
                    if (proofRender != null) data.proofCardRenders[gameKey] = proofRender
                    onDispose {
                        if (data.proofCardRenders[gameKey] === proofRender) data.proofCardRenders.remove(gameKey)
                    }
                }
                val selectionSnapshot = data.selection?.snapshot
                DisposableEffect(data.selection, game.gameId, data.selecting) {
                    if (data.selecting) {
                        data.composedSelections[game.gameId] = (data.composedSelections[game.gameId] ?: 0) + 1
                    }
                    onDispose {
                        if (data.selecting) {
                            val count = (data.composedSelections[game.gameId] ?: 1) - 1
                            if (count <= 0) data.composedSelections.remove(game.gameId)
                            else data.composedSelections[game.gameId] = count
                        }
                    }
                }
                val focusChain = Modifier
                    .then(if (gameKey == data.cardReturnGameKey) Modifier.focusRequester(data.cardFocus) else Modifier)
                    .then(
                        if (gameKey == data.anchorFocusKey) Modifier.focusRequester(data.anchorCardFocus)
                        else Modifier,
                    )
                    .onFocusChanged { actions.onCardFocus(gameKey, it.isFocused, it.hasFocus) }
                val primaryCard = index == 0 && !data.searchFirst && !data.focusRestored && data.anchorSettled
                val cardSelection = if (data.selecting) data.selection?.token ?: data.renderedAuthority else null
                val cardTicked = if (data.selecting && game.gameId in data.selection?.knownIds.orEmpty()) {
                    game.gameId in data.selection?.visible.orEmpty()
                } else null
                val cardOptions: () -> Unit = { actions.onCardOptions(game, selectionSnapshot) }
                val cardOpen: () -> Unit = { actions.onCardOpen(game, selectionSnapshot) }
                val isViewingThis = gameKey == data.viewing
                if (layout == LibraryView.LIST) {
                    ShelfCard(
                        theme, game, data.art, data.coverStyle, index.toLong() + 1L,
                        Modifier.height(cardHeight).then(focusChain),
                        primary = primaryCard,
                        footerHeights = data.cardFooterHeights,
                        selectionOccurrence = cardSelection,
                        ticked = cardTicked,
                        active = isViewingThis,
                        onOptions = cardOptions,
                        onOpen = cardOpen,
                        onPlay = { actions.onPlay(game) },
                        onFavorite = { actions.onFavorite(game) },
                        proofRender = proofRender,
                    )
                } else {
                    CoverCell(
                        theme, game, data.art, data.coverStyle, index.toLong() + 1L, layout,
                        Modifier.coverCellSize(layout).then(focusChain),
                        primary = primaryCard,
                        ticked = cardTicked,
                        selectionOccurrence = cardSelection,
                        active = isViewingThis,
                        onOptions = cardOptions,
                        onOpen = cardOpen,
                        proofRender = proofRender,
                    )
                }
            }

        when {
            data.talk.asking() -> Column(
                Modifier.fillMaxSize().background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
                    .padding(theme.metric(MetricRole.GAP).dp),
                verticalArrangement = Arrangement.spacedBy(theme.tight()),
            ) {
                TalkQuestion(theme, data.talk, data.voice.controller, data.voice.allow)
            }
            data.localOnly && data.localShown -> LazyColumn(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(data.gap),
            ) { localItems(theme, data.section) }
            data.localOnly && !data.localLookupReady ->
                LibraryPlaceholder(theme, stringResource(R.string.browser_searching))
            data.localOnly ->
                LibraryPlaceholder(theme, stringResource(R.string.browser_no_matches, data.words.trim()))
            data.previewPicture != null -> ProofRefreshPicture(theme, data.previewPicture)
            data.query != null && data.localShown -> LazyVerticalGrid(
                GridCells.Fixed(if (data.narrow) 1 else 2),
                Modifier.testTag(BROWSER_GRID),
                state = data.grid,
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
                } else gameCards(cards)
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
            data.offer == Offer.ADD_FOLDERS ->
                LibraryPlaceholder(theme, stringResource(data.emptyLibraryCopy), ColorRole.TEXT)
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
                state = data.grid,
                horizontalArrangement = Arrangement.spacedBy(data.gap),
                verticalArrangement = Arrangement.spacedBy(data.gap),
            ) { gameCards(cards) }
            layout == LibraryView.GRID -> LazyVerticalGrid(
                GridCells.Adaptive(GRID_CELL_MIN),
                Modifier.testTag(BROWSER_GRID),
                state = data.grid,
                horizontalArrangement = Arrangement.spacedBy(data.gap),
                verticalArrangement = Arrangement.spacedBy(data.gap),
            ) { gameCards(cards) }
            else -> {
                val listCols = when {
                    data.narrow -> 1
                    maxWidth >= 680.dp -> 3
                    else -> 2
                }
                LazyVerticalGrid(
                    GridCells.Fixed(listCols),
                    Modifier.testTag(BROWSER_GRID),
                    state = data.grid,
                    horizontalArrangement = Arrangement.spacedBy(data.gap),
                    verticalArrangement = Arrangement.spacedBy(data.gap),
                ) { gameCards(cards) }
            }
        }
    }
}
