/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.goldenageretro.persistence.LibraryEffectiveGenreAuthority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Immutable UI state owned by [LibraryBrowserViewModel].
 *
 * Isolates transient notices, modal/selection flags, reload/genre counters, focus-return tokens, and proof-search
 * continuity from the [LibraryBrowser] Compose tree so state transitions can be tested directly on the JVM.
 */
internal data class LibraryBrowserUiState(
    val intro: Uri? = null,
    val started: Boolean = true,
    val favoriteOpening: FavoriteJobsOpening? = null,
    val captureOpening: CaptureHistoryOpening? = null,
    val detailsReturn: Any? = null,
    val cardReturn: CardReturn? = null,
    val proofSearchFocus: ProofSearchFocus? = null,
    val proofSearchPreview: ProofSearchPreview? = null,
    val options: OptionsOpening? = null,
    val favoriteChanges: Int = 0,
    val gameScopeOwner: Any = Any(),
    val reload: Int = 0,
    val selectionRead: Int = 0,
    val message: String? = null,
    val transientNotice: TransientNotice? = null,
    val transientNonce: Int = 0,
    val rescanWatch: RescanWatch? = null,
    val gameLaunchNotice: LibraryLaunchNotice? = null,
    val unifiedDisplayed: DisplayedUnified? = null,
    val genreReload: Int = 0,
    val genreRefreshPending: Boolean = false,
    val genreRetryPending: Boolean = false,
    val preparedGenreAuthority: LibraryEffectiveGenreAuthority? = null,
    val filterTurn: Int = 0,
    val renderedOrder: OrderOccurrence? = null,
    val picking: Boolean = false,
    val pickerEpoch: Any = Any(),
    val selecting: Boolean = false,
    val anchorSettled: Boolean = true,
    val focusRestored: Boolean = false,
    val anchorFocusKey: String? = null,
    val focusedGameKey: String? = null,
)

/**
 * State holder for [LibraryBrowser].
 *
 * Centralizes screen state mutations (stop cleanup, transient notices, search/reload invalidations, genre authority
 * refreshes, selection/picker toggles, and modal lifecycles) behind immutable [LibraryBrowserUiState] snapshots.
 */
internal class LibraryBrowserViewModel(
    initialStarted: Boolean = true,
    initialAnchorSettled: Boolean = true,
) : ViewModel() {
    private val mutable = MutableStateFlow(
        LibraryBrowserUiState(started = initialStarted, anchorSettled = initialAnchorSettled),
    )
    private var entryInitialized = true
    val state: StateFlow<LibraryBrowserUiState> = mutable.asStateFlow()
    val current: LibraryBrowserUiState get() = mutable.value

    fun syncEntryIfNeeded(started: Boolean, hasAnchorRestore: Boolean) {
        if (!entryInitialized) {
            entryInitialized = true
            mutable.value = LibraryBrowserUiState(started = started, anchorSettled = !hasAnchorRestore)
            return
        }
        // Configuration-change reattach: preserve surviving state while refreshing live lifecycle & anchor restore.
        mutable.update {
            it.copy(
                started = started,
                anchorSettled = if (hasAnchorRestore) false else it.anchorSettled,
            )
        }
    }

    fun resetForExit() {
        entryInitialized = false
        mutable.value = LibraryBrowserUiState()
    }

    fun setStarted(started: Boolean) {
        mutable.update {
            if (started) it.copy(started = true)
            else it.copy(
                started = false, detailsReturn = null, cardReturn = null,
                proofSearchFocus = null, proofSearchPreview = null,
            )
        }
    }

    fun showTransientMessage(text: String) {
        mutable.update {
            val nextNonce = it.transientNonce + 1
            it.copy(message = text, transientNonce = nextNonce, transientNotice = TransientNotice(nextNonce, text))
        }
    }

    fun setMessage(text: String?) {
        mutable.update { it.copy(message = text) }
    }

    fun clearTransientIfCurrent(notice: TransientNotice) {
        mutable.update { if (it.transientNotice == notice) it.copy(transientNotice = null) else it }
    }

    fun setRescanWatch(watch: RescanWatch?) {
        mutable.update { it.copy(rescanWatch = watch) }
    }

    fun setGameLaunchNotice(notice: LibraryLaunchNotice?) {
        mutable.update { it.copy(gameLaunchNotice = notice) }
    }

    fun setUnifiedDisplayed(displayed: DisplayedUnified?) {
        mutable.update { it.copy(unifiedDisplayed = displayed) }
    }

    fun setIntro(uri: Uri?) {
        mutable.update { it.copy(intro = uri) }
    }

    fun setDetailsReturn(token: Any?) {
        mutable.update { it.copy(detailsReturn = token) }
    }

    fun setCardReturn(ret: CardReturn?) {
        mutable.update { it.copy(cardReturn = ret) }
    }

    fun clearCardReturnIfCurrent(ret: CardReturn) {
        mutable.update { if (it.cardReturn === ret) it.copy(cardReturn = null) else it }
    }

    fun setOptions(opening: OptionsOpening?) {
        mutable.update { it.copy(options = opening) }
    }

    fun dismissOptionsIfCurrent(opening: OptionsOpening) {
        mutable.update { if (it.options === opening) it.copy(options = null) else it }
    }

    fun setFavoriteOpening(opening: FavoriteJobsOpening?) {
        mutable.update { it.copy(favoriteOpening = opening, picking = if (opening != null) false else it.picking) }
    }

    fun closeFavoriteIfCurrent(opening: FavoriteJobsOpening) {
        mutable.update {
            if (it.favoriteOpening === opening) it.copy(favoriteOpening = null, selectionRead = it.selectionRead + 1)
            else it
        }
    }

    fun setCaptureOpening(opening: CaptureHistoryOpening?) {
        mutable.update { it.copy(captureOpening = opening) }
    }

    fun closeCaptureIfCurrent(opening: CaptureHistoryOpening) {
        mutable.update {
            if (it.captureOpening === opening) it.copy(captureOpening = null, selectionRead = it.selectionRead + 1)
            else it
        }
    }

    fun setSelecting(selecting: Boolean) {
        mutable.update {
            if (selecting) it.copy(selecting = true, options = null)
            else it.copy(selecting = false, captureOpening = null)
        }
    }

    fun openPicker() {
        mutable.update { if (it.picking) it else it.copy(picking = true, pickerEpoch = Any()) }
    }

    fun setPicking(picking: Boolean) {
        mutable.update { it.copy(picking = picking) }
    }

    fun renewPickerIfOpen(): Boolean {
        var kept = false
        mutable.update {
            kept = it.picking
            if (it.picking) it.copy(pickerEpoch = Any()) else it
        }
        return kept
    }

    fun onWordsEdited(localOnlyChanged: Boolean) {
        mutable.update {
            it.copy(
                detailsReturn = null,
                cardReturn = null,
                proofSearchFocus = null,
                proofSearchPreview = null,
                gameScopeOwner = if (localOnlyChanged) Any() else it.gameScopeOwner,
            )
        }
    }

    fun onVoiceHeard() {
        mutable.update { it.copy(gameScopeOwner = Any(), proofSearchPreview = null) }
    }

    fun onPickPlatform(introUri: Uri?) {
        mutable.update {
            it.copy(
                cardReturn = null, detailsReturn = null, proofSearchFocus = null,
                message = null, picking = false, intro = introUri,
            )
        }
    }

    fun onPlayWithPrepare() {
        mutable.update { it.copy(options = null, detailsReturn = null, cardReturn = null) }
    }

    fun onShowAllReset() {
        mutable.update {
            it.copy(
                proofSearchPreview = null, detailsReturn = null, cardReturn = null,
                gameScopeOwner = Any(), filterTurn = it.filterTurn + 1, selecting = false,
                captureOpening = null, options = null, picking = false,
            )
        }
    }

    fun onReloadSameViewReset() {
        mutable.update {
            it.copy(
                proofSearchPreview = null, detailsReturn = null, cardReturn = null,
                gameScopeOwner = Any(), filterTurn = it.filterTurn + 1, selecting = false,
                captureOpening = null, options = null, picking = false, reload = it.reload + 1,
            )
        }
    }

    fun bumpReload() {
        mutable.update { it.copy(reload = it.reload + 1) }
    }

    fun bumpFavoriteChanges() {
        mutable.update { it.copy(favoriteChanges = it.favoriteChanges + 1) }
    }

    fun bumpSelectionRead() {
        mutable.update { it.copy(selectionRead = it.selectionRead + 1) }
    }

    fun setPreparedGenreAuthority(authority: LibraryEffectiveGenreAuthority?) {
        mutable.update { it.copy(preparedGenreAuthority = authority) }
    }

    fun markGenreRefreshPending() {
        mutable.update { it.copy(genreRefreshPending = true) }
    }

    fun markGenreRetryPending() {
        mutable.update { it.copy(genreRetryPending = true) }
    }

    fun onGenreRefreshApplied() {
        mutable.update {
            it.copy(
                proofSearchPreview = null, preparedGenreAuthority = null,
                genreRefreshPending = false, genreRetryPending = false,
                genreReload = it.genreReload + 1,
            )
        }
    }

    fun setProofSearchFocus(focus: ProofSearchFocus?) {
        mutable.update { it.copy(proofSearchFocus = focus) }
    }

    fun clearProofFocusIfCurrent(focus: ProofSearchFocus) {
        mutable.update { if (it.proofSearchFocus === focus) it.copy(proofSearchFocus = null) else it }
    }

    fun setProofSearchPreview(preview: ProofSearchPreview?) {
        mutable.update { it.copy(proofSearchPreview = preview) }
    }

    fun clearProofPreviewIfCurrent(preview: ProofSearchPreview, clearFocus: Boolean = false) {
        mutable.update {
            if (it.proofSearchPreview === preview) {
                it.copy(proofSearchPreview = null, proofSearchFocus = if (clearFocus) null else it.proofSearchFocus)
            } else it
        }
    }

    fun setRenderedOrder(order: OrderOccurrence?) {
        mutable.update { it.copy(renderedOrder = order) }
    }

    fun setAnchorFocusKey(key: String?) {
        mutable.update { it.copy(anchorFocusKey = key) }
    }

    fun setFocusRestored(restored: Boolean) {
        mutable.update { it.copy(focusRestored = restored) }
    }

    fun setAnchorSettled(settled: Boolean) {
        mutable.update { it.copy(anchorSettled = settled) }
    }

    fun setFocusedGameKey(key: String?) {
        mutable.update { it.copy(focusedGameKey = key) }
    }

    fun onOpenGameCard() {
        mutable.update { it.copy(cardReturn = null, detailsReturn = null) }
    }

    fun onCloseViewing() {
        mutable.update { it.copy(detailsReturn = null, gameLaunchNotice = null) }
    }

    companion object {
        fun factory(
            initialStarted: Boolean = true,
            initialAnchorSettled: Boolean = true,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                requireNotNull(modelClass.cast(LibraryBrowserViewModel(initialStarted, initialAnchorSettled))) {
                    "Unsupported ViewModel class: ${modelClass.name}"
                }
        }
    }
}
