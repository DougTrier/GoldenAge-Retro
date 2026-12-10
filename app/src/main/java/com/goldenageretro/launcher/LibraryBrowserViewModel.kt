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

/** Reference-identity token scoping async search/catalog reads to one Library view scope. */
internal class GameScopeToken

/** Reference-identity token scoping the narrow platform-picker modal to one opening epoch. */
internal class PickerEpochToken

/** Active modal, picker, intro video, and multi-select overlay state for [LibraryBrowser]. */
internal data class LibraryModalState(
    val intro: Uri? = null,
    val favoriteOpening: FavoriteJobsOpening? = null,
    val captureOpening: CaptureHistoryOpening? = null,
    val options: OptionsOpening? = null,
    val picking: Boolean = false,
    val pickerEpoch: PickerEpochToken = PickerEpochToken(),
    val selecting: Boolean = false,
)

/** Lifecycle, anchor restoration, and focus-return continuity state for [LibraryBrowser]. */
internal data class LibraryFocusState(
    val started: Boolean = true,
    val detailsReturn: Any? = null,
    val cardReturn: CardReturn? = null,
    val proofSearchFocus: ProofSearchFocus? = null,
    val proofSearchPreview: ProofSearchPreview? = null,
    val anchorSettled: Boolean = true,
    val focusRestored: Boolean = false,
    val anchorFocusKey: String? = null,
    val focusedGameKey: String? = null,
)

/** User-facing notices, launch banners, rescan watch, and unified display feedback for [LibraryBrowser]. */
internal data class LibraryNoticeState(
    val message: String? = null,
    val transientNotice: TransientNotice? = null,
    val transientNonce: Int = 0,
    val rescanWatch: RescanWatch? = null,
    val gameLaunchNotice: LibraryLaunchNotice? = null,
    val unifiedDisplayed: DisplayedUnified? = null,
)

/** Catalog reload epochs, genre authority refresh, and ordering invalidation state for [LibraryBrowser]. */
internal data class LibrarySyncState(
    val favoriteChanges: Int = 0,
    val gameScopeOwner: GameScopeToken = GameScopeToken(),
    val reload: Int = 0,
    val selectionRead: Int = 0,
    val genreReload: Int = 0,
    val genreRefreshPending: Boolean = false,
    val genreRetryPending: Boolean = false,
    val preparedGenreAuthority: LibraryEffectiveGenreAuthority? = null,
    val filterTurn: Int = 0,
    val renderedOrder: OrderOccurrence? = null,
)

/**
 * Immutable UI state owned by [LibraryBrowserViewModel], organized into four cohesive sub-states:
 * [modals], [focus], [notices], and [sync].
 */
internal data class LibraryBrowserUiState(
    val modals: LibraryModalState = LibraryModalState(),
    val focus: LibraryFocusState = LibraryFocusState(),
    val notices: LibraryNoticeState = LibraryNoticeState(),
    val sync: LibrarySyncState = LibrarySyncState(),
) {
    val intro: Uri? get() = modals.intro
    val favoriteOpening: FavoriteJobsOpening? get() = modals.favoriteOpening
    val captureOpening: CaptureHistoryOpening? get() = modals.captureOpening
    val options: OptionsOpening? get() = modals.options
    val picking: Boolean get() = modals.picking
    val pickerEpoch: PickerEpochToken get() = modals.pickerEpoch
    val selecting: Boolean get() = modals.selecting

    val started: Boolean get() = focus.started
    val detailsReturn: Any? get() = focus.detailsReturn
    val cardReturn: CardReturn? get() = focus.cardReturn
    val proofSearchFocus: ProofSearchFocus? get() = focus.proofSearchFocus
    val proofSearchPreview: ProofSearchPreview? get() = focus.proofSearchPreview
    val anchorSettled: Boolean get() = focus.anchorSettled
    val focusRestored: Boolean get() = focus.focusRestored
    val anchorFocusKey: String? get() = focus.anchorFocusKey
    val focusedGameKey: String? get() = focus.focusedGameKey

    val message: String? get() = notices.message
    val transientNotice: TransientNotice? get() = notices.transientNotice
    val transientNonce: Int get() = notices.transientNonce
    val rescanWatch: RescanWatch? get() = notices.rescanWatch
    val gameLaunchNotice: LibraryLaunchNotice? get() = notices.gameLaunchNotice
    val unifiedDisplayed: DisplayedUnified? get() = notices.unifiedDisplayed

    val favoriteChanges: Int get() = sync.favoriteChanges
    val gameScopeOwner: GameScopeToken get() = sync.gameScopeOwner
    val reload: Int get() = sync.reload
    val selectionRead: Int get() = sync.selectionRead
    val genreReload: Int get() = sync.genreReload
    val genreRefreshPending: Boolean get() = sync.genreRefreshPending
    val genreRetryPending: Boolean get() = sync.genreRetryPending
    val preparedGenreAuthority: LibraryEffectiveGenreAuthority? get() = sync.preparedGenreAuthority
    val filterTurn: Int get() = sync.filterTurn
    val renderedOrder: OrderOccurrence? get() = sync.renderedOrder
}

/**
 * State holder for [LibraryBrowser].
 *
 * Centralizes screen state mutations (stop cleanup, transient notices, search/reload invalidations, genre authority
 * refreshes, selection/picker toggles, and modal lifecycles) behind structured [LibraryBrowserUiState] snapshots.
 */
internal class LibraryBrowserViewModel(
    initialStarted: Boolean = true,
    initialAnchorSettled: Boolean = true,
) : ViewModel() {
    private val mutable = MutableStateFlow(
        LibraryBrowserUiState(
            focus = LibraryFocusState(started = initialStarted, anchorSettled = initialAnchorSettled),
        ),
    )
    private var entryInitialized = true
    val state: StateFlow<LibraryBrowserUiState> = mutable.asStateFlow()
    val current: LibraryBrowserUiState get() = mutable.value

    fun syncEntryIfNeeded(started: Boolean, hasAnchorRestore: Boolean) {
        if (!entryInitialized) {
            entryInitialized = true
            mutable.value = LibraryBrowserUiState(
                focus = LibraryFocusState(started = started, anchorSettled = !hasAnchorRestore),
            )
            return
        }
        mutable.update {
            it.copy(
                focus = it.focus.copy(
                    started = started,
                    anchorSettled = if (hasAnchorRestore) false else it.focus.anchorSettled,
                ),
            )
        }
    }

    fun resetForExit() {
        entryInitialized = false
        mutable.value = LibraryBrowserUiState()
    }

    fun setStarted(started: Boolean) {
        mutable.update {
            if (started) {
                it.copy(focus = it.focus.copy(started = true))
            } else {
                it.copy(
                    focus = it.focus.copy(
                        started = false,
                        detailsReturn = null,
                        cardReturn = null,
                        proofSearchFocus = null,
                        proofSearchPreview = null,
                    ),
                )
            }
        }
    }

    fun showTransientMessage(text: String) {
        mutable.update {
            val nextNonce = it.notices.transientNonce + 1
            it.copy(
                notices = it.notices.copy(
                    message = text,
                    transientNonce = nextNonce,
                    transientNotice = TransientNotice(nextNonce, text),
                ),
            )
        }
    }

    fun setMessage(text: String?) {
        mutable.update { it.copy(notices = it.notices.copy(message = text)) }
    }

    fun clearTransientIfCurrent(notice: TransientNotice) {
        mutable.update {
            if (it.notices.transientNotice == notice) it.copy(notices = it.notices.copy(transientNotice = null)) else it
        }
    }

    fun setRescanWatch(watch: RescanWatch?) {
        mutable.update { it.copy(notices = it.notices.copy(rescanWatch = watch)) }
    }

    fun setGameLaunchNotice(notice: LibraryLaunchNotice?) {
        mutable.update { it.copy(notices = it.notices.copy(gameLaunchNotice = notice)) }
    }

    fun setUnifiedDisplayed(displayed: DisplayedUnified?) {
        mutable.update { it.copy(notices = it.notices.copy(unifiedDisplayed = displayed)) }
    }

    fun setIntro(uri: Uri?) {
        mutable.update { it.copy(modals = it.modals.copy(intro = uri)) }
    }

    fun setDetailsReturn(token: Any?) {
        mutable.update { it.copy(focus = it.focus.copy(detailsReturn = token)) }
    }

    fun setCardReturn(ret: CardReturn?) {
        mutable.update { it.copy(focus = it.focus.copy(cardReturn = ret)) }
    }

    fun clearCardReturnIfCurrent(ret: CardReturn) {
        mutable.update {
            if (it.focus.cardReturn === ret) it.copy(focus = it.focus.copy(cardReturn = null)) else it
        }
    }

    fun setOptions(opening: OptionsOpening?) {
        mutable.update { it.copy(modals = it.modals.copy(options = opening)) }
    }

    fun dismissOptionsIfCurrent(opening: OptionsOpening) {
        mutable.update {
            if (it.modals.options === opening) it.copy(modals = it.modals.copy(options = null)) else it
        }
    }

    fun setFavoriteOpening(opening: FavoriteJobsOpening?) {
        mutable.update {
            it.copy(
                modals = it.modals.copy(
                    favoriteOpening = opening,
                    picking = if (opening != null) false else it.modals.picking,
                ),
            )
        }
    }

    fun closeFavoriteIfCurrent(opening: FavoriteJobsOpening) {
        mutable.update {
            if (it.modals.favoriteOpening === opening) {
                it.copy(
                    modals = it.modals.copy(favoriteOpening = null),
                    sync = it.sync.copy(selectionRead = it.sync.selectionRead + 1),
                )
            } else it
        }
    }

    fun setCaptureOpening(opening: CaptureHistoryOpening?) {
        mutable.update { it.copy(modals = it.modals.copy(captureOpening = opening)) }
    }

    fun closeCaptureIfCurrent(opening: CaptureHistoryOpening) {
        mutable.update {
            if (it.modals.captureOpening === opening) {
                it.copy(
                    modals = it.modals.copy(captureOpening = null),
                    sync = it.sync.copy(selectionRead = it.sync.selectionRead + 1),
                )
            } else it
        }
    }

    fun setSelecting(selecting: Boolean) {
        mutable.update {
            if (selecting) {
                it.copy(modals = it.modals.copy(selecting = true, options = null))
            } else {
                it.copy(modals = it.modals.copy(selecting = false, captureOpening = null))
            }
        }
    }

    fun openPicker() {
        mutable.update {
            if (it.modals.picking) it
            else it.copy(modals = it.modals.copy(picking = true, pickerEpoch = PickerEpochToken()))
        }
    }

    fun setPicking(picking: Boolean) {
        mutable.update { it.copy(modals = it.modals.copy(picking = picking)) }
    }

    fun renewPickerIfOpen(): Boolean {
        var kept = false
        mutable.update {
            kept = it.modals.picking
            if (it.modals.picking) it.copy(modals = it.modals.copy(pickerEpoch = PickerEpochToken())) else it
        }
        return kept
    }

    fun onWordsEdited(localOnlyChanged: Boolean) {
        mutable.update {
            it.copy(
                focus = it.focus.copy(
                    detailsReturn = null,
                    cardReturn = null,
                    proofSearchFocus = null,
                    proofSearchPreview = null,
                ),
                sync = it.sync.copy(
                    gameScopeOwner = if (localOnlyChanged) GameScopeToken() else it.sync.gameScopeOwner,
                ),
            )
        }
    }

    fun onVoiceHeard() {
        mutable.update {
            it.copy(
                focus = it.focus.copy(proofSearchPreview = null),
                sync = it.sync.copy(gameScopeOwner = GameScopeToken()),
            )
        }
    }

    fun onPickPlatform(introUri: Uri?) {
        mutable.update {
            it.copy(
                modals = it.modals.copy(picking = false, intro = introUri),
                focus = it.focus.copy(cardReturn = null, detailsReturn = null, proofSearchFocus = null),
                notices = it.notices.copy(message = null),
            )
        }
    }

    fun onPlayWithPrepare() {
        mutable.update {
            it.copy(
                modals = it.modals.copy(options = null),
                focus = it.focus.copy(detailsReturn = null, cardReturn = null),
            )
        }
    }

    fun onShowAllReset() {
        mutable.update {
            it.copy(
                modals = it.modals.copy(selecting = false, captureOpening = null, options = null, picking = false),
                focus = it.focus.copy(proofSearchPreview = null, detailsReturn = null, cardReturn = null),
                sync = it.sync.copy(gameScopeOwner = GameScopeToken(), filterTurn = it.sync.filterTurn + 1),
            )
        }
    }

    fun onReloadSameViewReset() {
        mutable.update {
            it.copy(
                modals = it.modals.copy(selecting = false, captureOpening = null, options = null, picking = false),
                focus = it.focus.copy(proofSearchPreview = null, detailsReturn = null, cardReturn = null),
                sync = it.sync.copy(
                    gameScopeOwner = GameScopeToken(),
                    filterTurn = it.sync.filterTurn + 1,
                    reload = it.sync.reload + 1,
                ),
            )
        }
    }

    fun bumpReload() {
        mutable.update { it.copy(sync = it.sync.copy(reload = it.sync.reload + 1)) }
    }

    fun bumpFavoriteChanges() {
        mutable.update { it.copy(sync = it.sync.copy(favoriteChanges = it.sync.favoriteChanges + 1)) }
    }

    fun bumpSelectionRead() {
        mutable.update { it.copy(sync = it.sync.copy(selectionRead = it.sync.selectionRead + 1)) }
    }

    fun setPreparedGenreAuthority(authority: LibraryEffectiveGenreAuthority?) {
        mutable.update { it.copy(sync = it.sync.copy(preparedGenreAuthority = authority)) }
    }

    fun markGenreRefreshPending() {
        mutable.update { it.copy(sync = it.sync.copy(genreRefreshPending = true)) }
    }

    fun markGenreRetryPending() {
        mutable.update { it.copy(sync = it.sync.copy(genreRetryPending = true)) }
    }

    fun onGenreRefreshApplied() {
        mutable.update {
            it.copy(
                focus = it.focus.copy(proofSearchPreview = null),
                sync = it.sync.copy(
                    preparedGenreAuthority = null,
                    genreRefreshPending = false,
                    genreRetryPending = false,
                    genreReload = it.sync.genreReload + 1,
                ),
            )
        }
    }

    fun setProofSearchFocus(focus: ProofSearchFocus?) {
        mutable.update { it.copy(focus = it.focus.copy(proofSearchFocus = focus)) }
    }

    fun clearProofFocusIfCurrent(focus: ProofSearchFocus) {
        mutable.update {
            if (it.focus.proofSearchFocus === focus) it.copy(focus = it.focus.copy(proofSearchFocus = null)) else it
        }
    }

    fun setProofSearchPreview(preview: ProofSearchPreview?) {
        mutable.update { it.copy(focus = it.focus.copy(proofSearchPreview = preview)) }
    }

    fun clearProofPreviewIfCurrent(preview: ProofSearchPreview, clearFocus: Boolean = false) {
        mutable.update {
            if (it.focus.proofSearchPreview === preview) {
                it.copy(
                    focus = it.focus.copy(
                        proofSearchPreview = null,
                        proofSearchFocus = if (clearFocus) null else it.focus.proofSearchFocus,
                    ),
                )
            } else it
        }
    }

    fun setRenderedOrder(order: OrderOccurrence?) {
        mutable.update { it.copy(sync = it.sync.copy(renderedOrder = order)) }
    }

    fun setAnchorFocusKey(key: String?) {
        mutable.update { it.copy(focus = it.focus.copy(anchorFocusKey = key)) }
    }

    fun setFocusRestored(restored: Boolean) {
        mutable.update { it.copy(focus = it.focus.copy(focusRestored = restored)) }
    }

    fun setAnchorSettled(settled: Boolean) {
        mutable.update { it.copy(focus = it.focus.copy(anchorSettled = settled)) }
    }

    fun setFocusedGameKey(key: String?) {
        mutable.update { it.copy(focus = it.focus.copy(focusedGameKey = key)) }
    }

    fun onOpenGameCard() {
        mutable.update { it.copy(focus = it.focus.copy(cardReturn = null, detailsReturn = null)) }
    }

    fun onCloseViewing() {
        mutable.update {
            it.copy(
                focus = it.focus.copy(detailsReturn = null),
                notices = it.notices.copy(gameLaunchNotice = null),
            )
        }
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
