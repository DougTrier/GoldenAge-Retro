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
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.WindowInfo
import androidx.lifecycle.Lifecycle
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryGamePreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Restores focus back to the exact card whose options opened a Play With sheet (260 C3).
 * Cancels immediately if the window loses focus, any modal opens, or explicit input arrives.
 */
@Composable
internal fun LibraryCardReturnEffect(
    cardReturn: CardReturn?,
    cardFocus: FocusRequester,
    pageInput: InputTurn,
    windowInfo: WindowInfo,
    hostView: View,
    grid: LazyGridState,
    cardsLead: () -> Int,
    currentCards: () -> List<LibraryGamePreview>,
    isOwnedBase: () -> Boolean,
    liveCardReturn: () -> CardReturn?,
    liveAuthority: () -> PlayWithAuthority,
    onClear: (CardReturn) -> Unit,
) {
    LaunchedEffect(cardReturn) {
        val request = cardReturn ?: return@LaunchedEffect
        fun owns(): Boolean = liveCardReturn() === request && isOwnedBase() &&
            request.authority.matches(liveAuthority()) &&
            currentCards().any { it.gameId.toString() == request.gameKey }
        returnFocus(
            cardFocus, pageInput, request.since, windowInfo, hostView, ::owns,
            placed = { grid.layoutInfo.visibleItemsInfo.any { it.key == request.gameKey } },
            bringIntoView = {
                val position = currentCards().indexOfFirst { it.gameId.toString() == request.gameKey }
                if (position >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.key == request.gameKey }) {
                    grid.scrollToItem(cardsLead() + position)
                }
            },
        )
        onClear(request)
    }
}

/**
 * Records and restores the Library grid scroll anchor and focused game across tab switches
 * and Activity recreation (closure 327, INV-21).
 */
@Composable
internal fun LibraryAnchorRestoreEffects(
    grid: LazyGridState,
    anchor: LibraryGridAnchor,
    anchorRestore: Any?,
    anchorSettled: () -> Boolean,
    isHeard: () -> Boolean,
    anchorInput: InputTurn,
    anchorCardFocus: FocusRequester,
    windowInfo: WindowInfo,
    hostView: View,
    lifecycle: Lifecycle,
    isStarted: () -> Boolean,
    sourceKeySnapshot: () -> List<Any?>,
    isRestoreUnobstructed: () -> Boolean,
    currentCards: () -> List<LibraryGamePreview>,
    cardsLead: () -> Int,
    anchorReady: () -> Boolean,
    anchorBrowse: () -> Boolean,
    pagesState: () -> Triple<Boolean, Boolean, Boolean>,
    liveAuthority: () -> PlayWithAuthority,
    onAnchorFocusKey: (String?) -> Unit,
    onFocusRestored: () -> Unit,
    onAnchorSettled: () -> Unit,
) {
    LaunchedEffect(grid) {
        snapshotFlow {
            val at = grid.firstVisibleItemIndex
            anchor.sample(
                grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }?.key as? String,
                at, grid.firstVisibleItemScrollOffset, heard = isHeard(),
            ).takeIf { anchorSettled() }
        }.collect { sample -> if (sample != null) anchor.record(sample) }
    }
    LaunchedEffect(anchorRestore) {
        if (anchorRestore == null) return@LaunchedEffect
        val key = anchor.key
        val bound = anchor.index
        val offset = anchor.offset
        val focus = anchor.focus
        val since = anchorInput.value
        val source = sourceKeySnapshot()
        fun owns(): Boolean = !anchorSettled() && anchorInput.value == since &&
            sourceKeySnapshot() == source && isRestoreUnobstructed()
        fun inFront(): Boolean = isStarted() && liveStarted(lifecycle) && windowInfo.isWindowFocused &&
            hostView.hasWindowFocus()
        try {
            if (key == null) return@LaunchedEffect
            onAnchorFocusKey(focus)
            val restored = restoreLibraryGrid(
                key, bound, offset, grid,
                read = {
                    val (hasNext, loading, failed) = pagesState()
                    LibraryGridRestoreView(
                        currentCards(), cardsLead(), anchorReady(), anchorBrowse(),
                        hasNext, loading, failed,
                    )
                },
                owns = ::owns, inFront = ::inFront,
            )
            if (!restored) return@LaunchedEffect
            if (focus != null && owns() && currentCards().any { it.gameId.toString() == focus }) {
                val authority = liveAuthority()
                onFocusRestored()
                returnFocus(
                    anchorCardFocus, anchorInput, since, windowInfo, hostView,
                    owns = {
                        owns() && authority.matches(liveAuthority()) &&
                            currentCards().any { it.gameId.toString() == focus }
                    },
                    placed = { grid.layoutInfo.visibleItemsInfo.any { it.key == focus } },
                )
            }
        } finally {
            if (anchor.focusedCard != focus) onAnchorFocusKey(null)
            onAnchorSettled()
        }
    }
}

/** Handles post-proof-refresh search focus restoration and brief visual continuity preview. */
@Composable
internal fun LibraryProofSearchEffects(
    proofSearchFocus: ProofSearchFocus?,
    proofSearchPreview: ProofSearchPreview?,
    previewPicture: List<ProofCardPlacement>?,
    query: LibraryQuery?,
    queryOccurrence: QueryOccurrence,
    anchor: LibraryGridAnchor,
    anchorInput: InputTurn,
    anchorReady: Boolean,
    anchorSettled: Boolean,
    proofFocusCovered: Boolean,
    started: Boolean,
    lifecycle: Lifecycle,
    hostView: View,
    windowInfo: WindowInfo,
    grid: LazyGridState,
    anchorCardFocus: FocusRequester,
    cardReturnPresent: () -> Boolean,
    liveProofSearchFocus: () -> ProofSearchFocus?,
    liveProofFocusCovered: () -> Boolean,
    liveAnchorSettled: () -> Boolean,
    liveStartedFlag: () -> Boolean,
    liveProofFocusScope: () -> ProofSearchFocus.Scope,
    liveAuthority: () -> PlayWithAuthority,
    currentCards: () -> List<LibraryGamePreview>,
    cardsLead: () -> Int,
    anchorFocusKey: () -> String?,
    onAnchorFocusKey: (String?) -> Unit,
    onFocusRestored: () -> Unit,
    onClearProofFocus: (ProofSearchFocus) -> Unit,
    onClearProofPreview: (ProofSearchPreview) -> Unit,
    onKeyDismissPreview: (ProofSearchPreview) -> Unit,
) {
    LaunchedEffect(proofSearchFocus, query, anchorReady, anchorSettled, proofFocusCovered, started) {
        val request = proofSearchFocus ?: return@LaunchedEffect
        fun eligible() = liveProofSearchFocus() === request &&
            request.holds(liveProofFocusScope(), anchorInput.value) &&
            liveStartedFlag() && liveStarted(lifecycle) && hostView.hasWindowFocus() &&
            !liveProofFocusCovered() && !cardReturnPresent() && liveAnchorSettled()
        fun finishRequest() {
            onClearProofFocus(request)
            if (liveProofSearchFocus()?.gameKey != request.gameKey &&
                anchor.focusedCard != request.gameKey && anchorFocusKey() == request.gameKey
            ) {
                onAnchorFocusKey(null)
            }
        }
        if (!eligible() || query == null || query is LibraryQuery.Unavailable || query is LibraryQuery.NoLibrary) {
            finishRequest()
            return@LaunchedEffect
        }
        if (query !is LibraryQuery.Ready || !anchorReady) return@LaunchedEffect
        val gameKey = request.target(queryOccurrence, query)
        if (gameKey == null) {
            finishRequest()
            return@LaunchedEffect
        }
        val authority = liveAuthority()
        onAnchorFocusKey(gameKey)
        try {
            returnFocus(
                anchorCardFocus, anchorInput, request.inputTurn, windowInfo, hostView,
                owns = {
                    eligible() && authority.matches(liveAuthority()) &&
                        currentCards().any { it.gameId.toString() == gameKey }
                },
                placed = { grid.layoutInfo.visibleItemsInfo.any { it.key == gameKey } },
                bringIntoView = {
                    val index = currentCards().indexOfFirst { it.gameId.toString() == gameKey }
                    if (index >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.key == gameKey }) {
                        grid.scrollToItem(cardsLead() + index)
                    }
                },
            )
        } finally {
            if (eligible() && authority.matches(liveAuthority()) && anchor.focusedCard == gameKey) {
                onFocusRestored()
            }
            finishRequest()
        }
    }
    val primaryActivity = LocalActivity.current as? MainActivity
    DisposableEffect(primaryActivity, proofSearchPreview, previewPicture != null) {
        val retire = if (primaryActivity != null && proofSearchPreview != null && previewPicture != null) {
            primaryActivity.bindProofRefreshKeyDown {
                if (BuildConfig.DEBUG) FilterVerificationProbe.current?.observedPreviewKey()
                anchorInput.bump()
                onKeyDismissPreview(proofSearchPreview)
                true
            }
        } else null
        onDispose { retire?.invoke() }
    }
    LaunchedEffect(proofSearchPreview, previewPicture) {
        val preview = proofSearchPreview ?: return@LaunchedEffect
        if (previewPicture != null) delay(PROOF_PREVIEW_MS)
        onClearProofPreview(preview)
    }
}

/** Shared helper returning true while voice talk is actively listening, finishing, or prompting. */
internal fun isTalkBusyOrAsking(talk: TalkState): Boolean =
    talk is TalkState.Listening || talk is TalkState.Finishing || talk.asking()

/** Captures the focused card key and visible card placements before a proof-change reload. */
internal fun captureProofContinuity(
    started: Boolean,
    hasWindowFocus: Boolean,
    query: LibraryQuery?,
    before: ProofSearchFocus.Scope,
    choiceView: PlatformLibraryView,
    anchor: LibraryGridAnchor,
    priorFocus: ProofSearchFocus?,
    inputTurn: Long,
    grid: LazyGridState,
    proofCardRenders: Map<String, ProofCardRender>,
): Pair<String?, List<ProofCardPlacement>> {
    val ready = (query as? LibraryQuery.Ready)?.takeIf {
        started && hasWindowFocus && it.context == before.query && choiceView == before.view
    }
    val focused = ready?.let { r ->
        anchor.focusedCard?.takeIf { gameKey -> r.games.any { it.gameId.toString() == gameKey } }
    }
    val wanted = focused ?: priorFocus?.takeIf { it.holds(before, inputTurn) }?.gameKey
    val picture = if (ready != null) {
        grid.layoutInfo.visibleItemsInfo.asSequence().mapNotNull { item ->
            val key = item.key as? String ?: return@mapNotNull null
            val render = proofCardRenders[key] ?: return@mapNotNull null
            if (render.occurrence !== ready.occurrence) return@mapNotNull null
            render.picture?.let { ProofCardPlacement(it, item.offset, item.size) }
        }.take(PROOF_PREVIEW_CARD_LIMIT).toList()
    } else emptyList()
    return wanted to picture
}

/** Coordinates landing/restore navigation handoffs, jump blocking, filter-clear notification, and modal cleanup. */
@Composable
internal fun LibraryBrowserLifecycleEffects(
    landing: PlatformLibraryRequest?,
    restore: LocalReturn?,
    jumpBlocked: Boolean,
    listening: Boolean,
    filterActive: Boolean,
    modalActive: Boolean,
    deckBus: ThorDeckBus?,
    platformOwner: PlatformSearchOwner,
    jumpOwner: JumpOrderOwner,
    changes: LibraryChangeWatch,
    onApplyLanding: (PlatformLibraryRequest) -> Unit,
    onApplyRestore: (LocalReturn) -> Unit,
    onClearViewingForModal: () -> Unit,
) {
    var restoreTaken by remember { mutableStateOf<LocalReturn?>(null) }
    LaunchedEffect(landing, restore) {
        val request = landing
        if (request != null) {
            onApplyLanding(request)
        } else if (restore != null && restoreTaken !== restore) {
            restoreTaken = restore
            onApplyRestore(restore)
        }
    }
    LaunchedEffect(jumpBlocked) {
        if (jumpBlocked) {
            if (listening) platformOwner.abandonOpening()
            jumpOwner.pause()
        }
    }
    LaunchedEffect(filterActive) { if (!filterActive) changes.filterCleared() }
    LaunchedEffect(modalActive) {
        if (modalActive) {
            onClearViewingForModal()
            deckBus?.cinemaMedia = null
        }
    }
}

/** Binds Title A-Z match ordering onto [jumpOwner] and tracks [renderedOrder] while active. */
@Composable
internal fun LibraryJumpOrderEffects(
    jumpOwner: JumpOrderOwner,
    orderOccurrence: OrderOccurrence?,
    matchSorted: Boolean,
    orderedMatches: LibraryOrderedMatches?,
    primaryLocaleTag: String,
    liveJumpActive: () -> Boolean,
    onRenderedOrder: (OrderOccurrence?) -> Unit,
) {
    SideEffect {
        onRenderedOrder(
            orderOccurrence.takeIf {
                matchSorted && orderedMatches != null && orderedMatches.games.isNotEmpty() && liveJumpActive()
            },
        )
    }
    jumpOwner.bind(orderOccurrence, liveJumpActive()) { occ ->
        resultOrNull {
            LibraryBackgroundWork.run {
                withContext(Dispatchers.Default) { LibraryMatchOrder.title(occ.matches, primaryLocaleTag) }
            }
        }?.let { MatchOrder.Ready(occ, it) } ?: MatchOrder.Unavailable(occ)
    }
}
