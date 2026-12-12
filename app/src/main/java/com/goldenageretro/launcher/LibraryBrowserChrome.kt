/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.scrape.BatchProgress
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.BatchStrip
import com.goldenageretro.launcher.scrape.freeArtProgressLine
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat

/**
 * Computes the single primary recovery/setup [Offer] shown in the Library footer (baseline 179/245/560).
 * Pure function so every precedence branch is directly unit-testable in JVM tests.
 */
internal fun computeLibraryOffer(
    talkAsking: Boolean,
    localOnly: Boolean,
    query: LibraryQuery?,
    gridFailed: Boolean,
    shownEmpty: Boolean,
    gridLoading: Boolean,
    platformsTotal: Long?,
    platformsFailed: Boolean,
    hiddenOnly: Boolean,
    hiddenCount: Long?,
    hiddenFailed: Boolean,
    favoritesOnly: Boolean,
    partlyFailed: Boolean,
    changesUnknown: Boolean,
): Offer? = when {
    talkAsking -> null
    localOnly -> null
    query is LibraryQuery.NoLibrary -> Offer.ADD_FOLDERS
    query != null -> Offer.RETRY.takeIf { query is LibraryQuery.Unavailable || partlyFailed || changesUnknown }
    gridFailed -> Offer.RETRY
    shownEmpty && (gridLoading || platformsTotal == null) -> Offer.RETRY.takeIf { platformsFailed }
    shownEmpty && platformsTotal == 0L && !hiddenOnly && hiddenCount == null -> Offer.RETRY.takeIf { hiddenFailed }
    shownEmpty && platformsTotal == 0L && !hiddenOnly && (hiddenCount ?: 0L) > 0L -> Offer.OPEN_HIDDEN
    shownEmpty && platformsTotal == 0L && !favoritesOnly -> Offer.ADD_FOLDERS
    partlyFailed || changesUnknown -> Offer.RETRY
    else -> null
}

/** Derived read/loading/empty/offer status flags computed purely from browser state. */
internal data class LibraryBrowserStatus(
    val gridFailed: Boolean,
    val gridLoading: Boolean,
    val countsLoading: Boolean,
    val partlyFailed: Boolean,
    val changesUnknown: Boolean,
    val publishedEmptyLibrary: Boolean,
    val emptyLibraryCopy: Int,
    val activeOffer: Offer?,
)

/** Computes [LibraryBrowserStatus] purely so loading/failure/empty precedence is unit-testable. */
internal fun computeLibraryBrowserStatus(
    talkAsking: Boolean,
    localOnly: Boolean,
    query: LibraryQuery?,
    exclusions: Set<String>?,
    exclusionsFailed: Boolean,
    pageFailed: Boolean,
    pageLoading: Boolean,
    shownEmpty: Boolean,
    readFailed: Boolean,
    platformsTotal: Long?,
    platformsFailed: Boolean,
    hiddenCount: Long?,
    hiddenFailed: Boolean,
    changesUnavailable: Boolean,
    ordinary: Boolean,
    choiceView: PlatformLibraryView,
    letter: String?,
    browseViewCount: Long?,
): LibraryBrowserStatus {
    val gridFailed = exclusionsFailed || (pageFailed && shownEmpty)
    val gridLoading = !gridFailed && (pageLoading || exclusions == null)
    val countsLoading = (platformsTotal == null && !platformsFailed) || (hiddenCount == null && !hiddenFailed)
    val partlyFailed = readFailed || (pageFailed && !shownEmpty)
    val changesUnknown = changesUnavailable && !localOnly
    val publishedEmptyLibrary = ordinary && choiceView.scope == LibraryBrowseScope.LIBRARY_VISIBLE &&
        choiceView.filter == null && letter == null && browseViewCount == 0L
    val emptyLibraryCopy = if (publishedEmptyLibrary) R.string.browser_empty_published else R.string.browser_empty
    val activeOffer = computeLibraryOffer(
        talkAsking = talkAsking, localOnly = localOnly, query = query, gridFailed = gridFailed,
        shownEmpty = shownEmpty, gridLoading = gridLoading, platformsTotal = platformsTotal,
        platformsFailed = platformsFailed, hiddenOnly = choiceView.scope == LibraryBrowseScope.LOCAL_HIDDEN,
        hiddenCount = hiddenCount, hiddenFailed = hiddenFailed,
        favoritesOnly = choiceView.scope == LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE,
        partlyFailed = partlyFailed, changesUnknown = changesUnknown,
    )
    return LibraryBrowserStatus(
        gridFailed = gridFailed, gridLoading = gridLoading, countsLoading = countsLoading,
        partlyFailed = partlyFailed, changesUnknown = changesUnknown,
        publishedEmptyLibrary = publishedEmptyLibrary, emptyLibraryCopy = emptyLibraryCopy,
        activeOffer = activeOffer,
    )
}

/** Top search / letter jump / ranking / narrow platform picker chrome for [LibraryBrowser]. */
@Composable
internal fun LibraryTopChrome(
    theme: Theme,
    chromeGap: Dp,
    lettersMode: Boolean,
    query: LibraryQuery?,
    matchGroup: String?,
    letter: String?,
    orderedMatches: LibraryOrderedMatches?,
    lettersWithGames: Set<String>?,
    narrow: Boolean,
    words: String,
    talk: TalkState,
    voice: TalkHold,
    searchFirst: Boolean,
    matchSorted: Boolean,
    matchedNotEmpty: Boolean,
    order: MatchOrder?,
    view: PlatformLibraryView?,
    viewCount: Long?,
    numbers: NumberFormat,
    inlineShelfLabel: String? = null,
    inlineShelfCount: Long? = null,
    onHideLetters: () -> Unit,
    onPickLetter: (String) -> Unit,
    onFocusSearch: () -> Unit,
    onShowLetters: () -> Unit,
    onSubmitSearch: () -> Unit,
    onEditWords: (String) -> Unit,
    onRestoreRanking: () -> Unit,
    onPlatformHeight: (Int) -> Unit,
    onOpenPlatformPicker: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(chromeGap)) {
        if (lettersMode) {
            val activeKey = if (query != null) matchGroup else letter
            val known = if (query != null) orderedMatches?.initials else lettersWithGames
            val enabled = if (query != null) orderedMatches?.initials else null
            LetterRow(
                theme, activeKey, known, narrow, enabled = enabled,
                words = words.takeIf { query != null },
                onSearch = onHideLetters,
                onLetter = onPickLetter,
            )
        } else {
            SearchBox(
                theme, words, talk, voice,
                onFocus = onFocusSearch,
                onLetters = onShowLetters,
                onSubmit = onSubmitSearch,
                primary = searchFirst,
                onWords = onEditWords,
            )
        }
        if (query != null && matchSorted && matchedNotEmpty) {
            RankingLine(theme, order, onRestoreRanking)
        }
        if (narrow) Box(Modifier.onSizeChanged { onPlatformHeight(it.height) }) {
            val effectiveLabel = inlineShelfLabel ?: platformViewName(view)
            val effectiveCount = if (inlineShelfLabel != null) inlineShelfCount else viewCount
            PlatformButton(
                theme,
                effectiveLabel to effectiveCount?.let {
                    pluralStringResource(
                        R.plurals.browser_platform_games,
                        it.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                        numbers.format(it),
                    )
                },
                onClick = onOpenPlatformPicker,
            )
        }
    }
}

/** Footer chrome hosting offers/onboarding, selection bar, batch progress strip, narrow count, and gamepad hints. */
@Composable
internal fun LibraryFooterChrome(
    theme: Theme,
    offer: Offer?,
    publishedEmptyLibrary: Boolean,
    choiceView: PlatformLibraryView,
    selecting: Boolean,
    selection: LibrarySelectionOwner?,
    renderedAuthority: PlayWithAuthority,
    selectionAllCount: Long?,
    numbers: NumberFormat,
    narrow: Boolean,
    screenScraperReady: Boolean,
    run: BatchProgress?,
    showProgress: Boolean,
    selectedFreeArt: FreeArtBatch.Progress?,
    selectedFreeArtLabel: String,
    matchedCount: Int?,
    searching: Boolean,
    shownGamesCount: Int,
    viewTotal: Long?,
    inlineShelfCount: Long? = null,
    keyboardShown: Boolean,
    liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    canOpenFavoriteJobs: (Any) -> Boolean,
    canEndSelecting: (Any) -> Boolean,
    onOfferedHeight: (Int) -> Unit,
    onOpenFolders: () -> Unit,
    onOpenEmulators: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onPick: (PlatformLibraryView?) -> Unit,
    onRetry: () -> Unit,
    onShowBatchProgress: () -> Unit,
    onCapture: (LibraryCaptureMode, Boolean, Boolean, Boolean) -> Unit,
    onOpenFavoriteJobs: () -> Unit,
    onOpenCaptureHistory: (LibrarySelectionOwner) -> Unit,
    onEndSelecting: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(STACK_GAP)) {
        when (offer) {
            Offer.ADD_FOLDERS -> Box(Modifier.onSizeChanged { onOfferedHeight(it.height) }) {
                if (!publishedEmptyLibrary && !searching && onOpenEmulators != null) {
                    LibraryEmptyOnboarding(
                        theme, onOpenFolders,
                        onOpenEmulators = onOpenEmulators, onOpenSettings = onOpenSettings,
                    )
                } else {
                    Action(
                        stringResource(
                            if (publishedEmptyLibrary) R.string.browser_check_folders else R.string.browser_add_folders,
                        ),
                        theme, primary = true, action = onOpenFolders,
                    )
                }
            }
            Offer.OPEN_HIDDEN -> Box(Modifier.onSizeChanged { onOfferedHeight(it.height) }) {
                Action(stringResource(R.string.browser_open_hidden), theme, primary = true) {
                    onPick(PlatformLibraryView(LibraryBrowseScope.LOCAL_HIDDEN, null, choiceView.collection))
                }
            }
            Offer.RETRY -> Box(Modifier.onSizeChanged { onOfferedHeight(it.height) }) {
                Action(stringResource(R.string.browser_retry), theme, primary = true, action = onRetry)
            }
            null -> Unit
        }
        when {
            selecting -> LibrarySelectionBar(
                theme = theme,
                owner = selection,
                renderedAuthority = renderedAuthority,
                allCount = selectionAllCount,
                numbers = numbers,
                narrow = narrow,
                screenScraperReady = screenScraperReady,
                liveSelection = liveSelection,
                canOpenFavoriteJobs = canOpenFavoriteJobs,
                canEndSelecting = canEndSelecting,
                onCapture = onCapture,
                onOpenFavoriteJobs = onOpenFavoriteJobs,
                onOpenCaptureHistory = onOpenCaptureHistory,
                onEndSelecting = onEndSelecting,
            )
            run != null && !showProgress -> BatchStrip(
                theme, run, onShow = onShowBatchProgress, onStop = BatchScrape::stop, onClose = BatchScrape::dismiss,
            )
            else -> {
                selectedFreeArt?.takeIf { it.label == selectedFreeArtLabel }?.let { progress ->
                    Copy(freeArtProgressLine(progress, numbers), theme, MetricRole.CAPTION)
                    if (progress.running) {
                        Action(stringResource(R.string.batch_stop), theme, compact = true, action = FreeArtBatch::stop)
                    }
                }
                if (narrow) {
                    if (inlineShelfCount != null) {
                        LibraryResultCount(
                            theme, null, false, inlineShelfCount.toInt(), inlineShelfCount, numbers,
                        )
                    } else {
                        LibraryResultCount(theme, matchedCount, searching, shownGamesCount, viewTotal, numbers)
                    }
                }
            }
        }
        if (!narrow && offer == null && !selecting && !keyboardShown) {
            GamepadHintBar(theme, stringResource(R.string.hint_library_bar))
        }
    }
}
