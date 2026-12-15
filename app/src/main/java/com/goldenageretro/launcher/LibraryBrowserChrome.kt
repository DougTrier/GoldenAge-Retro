/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.scrape.BatchProgress
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.BatchStrip
import com.goldenageretro.launcher.scrape.freeArtProgressLine
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryFolderReadiness
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.theme.ColorRole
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

/** A selected app shelf owns its own empty and error states, even when no game folders exist. */
internal fun LibraryBrowserStatus.forShelf(shelf: InlineShelfResult<*>?): LibraryBrowserStatus =
    if (shelf == null) this else copy(activeOffer = null)

/** An empty app inventory can publish a view before the user has ever picked a game folder. */
internal fun LibraryBrowserStatus.withFolders(readiness: LibraryFolderReadiness): LibraryBrowserStatus =
    if (publishedEmptyLibrary && activeOffer == Offer.ADD_FOLDERS && readiness == LibraryFolderReadiness.NoFolders) {
        copy(publishedEmptyLibrary = false, emptyLibraryCopy = R.string.browser_empty)
    } else this

@Composable
internal fun LibraryBrowserStatus.forSetup(context: android.content.Context, reload: Int): LibraryBrowserStatus {
    if (!publishedEmptyLibrary || activeOffer != Offer.ADD_FOLDERS) return this
    val readiness = produceState<LibraryFolderReadiness>(LibraryFolderReadiness.Unavailable, context, reload) {
        value = LibraryFolderSelection.open(context).readiness()
    }
    return withFolders(readiness.value)
}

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
                theme, activeKey, known, enabled = enabled,
                words = words.takeIf { query != null },
                onSearch = onHideLetters,
                onLetter = onPickLetter,
            )
        } else {
            // A platform switch publishes several intermediate counts. Keep the editor and its
            // IME connection idle while its text and presentation stay the same. Resolve actions
            // at dispatch so an unchanged editor still sees the current pool and navigation answer.
            val focus by rememberUpdatedState(onFocusSearch)
            val letters by rememberUpdatedState(onShowLetters.takeIf { inlineShelfLabel == null })
            val submit by rememberUpdatedState(onSubmitSearch)
            val edit by rememberUpdatedState(onEditWords)
            val showLetters: () -> Unit = remember { { letters?.invoke() } }
            SearchBox(
                theme, words, talk, voice,
                onFocus = remember { { focus() } },
                onLetters = showLetters.takeIf { inlineShelfLabel == null },
                onSubmit = remember { { submit() } },
                primary = searchFirst,
                onWords = remember { { value -> edit(value) } },
            )
        }
        if (inlineShelfLabel == null && query != null && matchSorted && matchedNotEmpty) {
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

/** A search owns the grid while the previous browse page may still have games. */
@StringRes
internal fun libraryControllerHint(
    inlineShelfActive: Boolean,
    searching: Boolean,
    matchedCount: Int?,
    shownGamesCount: Int,
): Int? {
    if (inlineShelfActive) return R.string.hint_inline_shelf
    val displayed = if (searching) matchedCount ?: 0 else shownGamesCount
    return R.string.hint_library_bar.takeIf { displayed > 0 }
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
    inlineShelfActive: Boolean = false,
    railCollapsed: Boolean = false,
    collapsedRailLabel: String = "",
    keyboardShown: Boolean,
    liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    canOpenFavoriteJobs: (Any) -> Boolean,
    canEndSelecting: (Any) -> Boolean,
    onOfferedHeight: (Int) -> Unit,
    onOpenFolders: () -> Unit,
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
                // The full setup card uses BoxWithConstraints. Keep it in the dedicated onboarding viewport.
                // A-Z mode needs a footer that ChromeViewports can measure intrinsically.
                val label = if (publishedEmptyLibrary) R.string.browser_check_folders else R.string.browser_add_folders
                Action(stringResource(label), theme, primary = true, action = onOpenFolders)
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
                    LibraryResultCount(theme, matchedCount, searching, shownGamesCount, viewTotal, numbers)
                }
            }
        }
        if (!narrow && offer == null && !selecting && !keyboardShown) {
            val hint = libraryControllerHint(inlineShelfActive, searching, matchedCount, shownGamesCount)
            if (railCollapsed) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (collapsedRailLabel.isNotBlank()) {
                        Copy(
                            text = collapsedRailLabel,
                            theme = theme,
                            size = MetricRole.CAPTION,
                            color = ColorRole.ACCENT,
                            weight = 700,
                            maxLines = 1,
                        )
                    }
                    LibraryResultCount(theme, matchedCount, searching, shownGamesCount, viewTotal, numbers)
                    if (hint != null) {
                        Box(Modifier.weight(1f)) {
                            GamepadHintBar(theme, stringResource(hint))
                        }
                    }
                }
            } else if (hint != null) {
                GamepadHintBar(theme, stringResource(hint))
            }
        }
    }
}
