/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.lifecycle.Lifecycle
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryCaptureCommand
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibrarySelectionAction
import com.goldenageretro.persistence.LibrarySelectionSnapshot
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.persistence.ShelfWrite
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Maps a finished rescan status to the user-facing completion/error string (or null if stopped silently). */
internal fun formatRescanCompletion(resources: Resources, watch: RescanWatch, status: LibraryScanStatus): String? =
    when (status) {
        is LibraryScanStatus.UpToDate ->
            if (watch.allPlatforms) resources.getString(R.string.batch_rescan_all_up_to_date)
            else resources.getString(R.string.batch_rescan_up_to_date, watch.label)
        is LibraryScanStatus.Published,
        LibraryScanStatus.UpdatedViewPending ->
            if (watch.allPlatforms) resources.getString(R.string.batch_rescan_all_done)
            else resources.getString(R.string.batch_rescan_done, watch.label)
        LibraryScanStatus.Stopped -> null
        LibraryScanStatus.Busy,
        LibraryScanStatus.BackgroundBusy ->
            resources.getString(R.string.batch_rescan_running)
        else ->
            if (watch.allPlatforms) resources.getString(R.string.batch_rescan_all_failed)
            else resources.getString(R.string.batch_rescan_failed, watch.label)
    }

/** Observes platform rescan completion and auto-dismisses transient status banners. */
@Composable
internal fun LibraryRescanAndNoticeEffects(
    resources: Resources,
    scanFinished: ScanSession.Finished?,
    scanRunning: Boolean,
    rescanWatch: RescanWatch?,
    transientNotice: TransientNotice?,
    getMessage: () -> String?,
    onClearRescanWatch: () -> Unit,
    onShowTransient: (String) -> Unit,
    onClearMessage: () -> Unit,
    onClearTransient: (TransientNotice) -> Unit,
) {
    LaunchedEffect(scanFinished, scanRunning, rescanWatch) {
        val watch = rescanWatch ?: return@LaunchedEffect
        val done = scanFinished
        if (done != null && done.sequence > watch.startSequence) {
            onClearRescanWatch()
            val next = formatRescanCompletion(resources, watch, done.status)
            if (next != null) {
                onShowTransient(next)
            } else if (getMessage() == watch.startedMessage) {
                onClearMessage()
            }
        } else if (!scanRunning) {
            onClearRescanWatch()
            if (getMessage() == watch.startedMessage) onClearMessage()
        }
    }
    LaunchedEffect(transientNotice) {
        val notice = transientNotice ?: return@LaunchedEffect
        delay(RESCAN_MESSAGE_MS)
        if (getMessage() == notice.text) onClearMessage()
        onClearTransient(notice)
    }
}

/**
 * Coordinates durable shelf mutations (favorite, hide/unhide) and multi-select capture commands
 * for [LibraryBrowser] with strict authority and optimistic-concurrency checks.
 */
@Stable
internal class LibraryShelfActions(
    private val context: Context,
    private val resources: Resources,
    private val shelf: LibraryShelf,
    private val scope: CoroutineScope,
    private val lifecycle: Lifecycle,
    private val pages: LibraryBrowsePages<BrowseView>,
    private val changes: LibraryChangeWatch,
    private val batch: LibraryBatchScrape<BatchScrapeOffer, CapturedScrapeOffer>,
    private val isStarted: () -> Boolean,
    private val hasPlayWith: () -> Boolean,
    private val liveAuthority: () -> PlayWithAuthority,
    private val liveChoice: () -> PlatformLibraryView,
    private val currentGames: () -> List<LibraryGamePreview>,
    private val getOptions: () -> OptionsOpening?,
    private val clearOptions: () -> Unit,
    private val isModalBlockingHide: () -> Boolean,
    private val getMessage: () -> String?,
    private val setMessage: (String?) -> Unit,
    private val bumpReload: () -> Unit,
    private val bumpFavoriteChanges: () -> Unit,
    private val bumpSelectionRead: () -> Unit,
    private val onOwnChange: (ShelfChange, LibraryChangeStamp?) -> Unit,
    private val selectionOwner: () -> LibrarySelectionOwner?,
    private val liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    private val renderedAuthority: () -> PlayWithAuthority,
    private val currentQuery: () -> LibraryQuery?,
    private val currentBrowseView: () -> BrowseView,
    private val unifiedDisplayed: () -> DisplayedUnified?,
    private val collectionFence: () -> LibraryCollectionInputFence?,
    private val onCollectionRefused: () -> Unit,
    private val isScreenScraperReady: () -> Boolean,
) {

    fun favorite(game: LibraryGamePreview) {
        if (hasPlayWith()) return
        val starting = changes.checkpoint.stamp
        scope.launch {
            val want = game.favorite != true
            val change = resultOrNull { withContext(Dispatchers.IO) { shelf.favoriteStamped(game, want) } }
                ?: ShelfChange(ShelfWrite.NotSaved)
            when (change.write) {
                ShelfWrite.Saved -> {
                    val at = pages.games.indexOfFirst { it.gameId == game.gameId }
                    val shown = pages.games.getOrNull(at)
                    val revision = change.fieldRevision
                    val generation = change.after?.generation
                    if (shown != null && revision != null && generation != null &&
                        generation == changes.checkpoint.stamp?.generation &&
                        shown.identityLinkRevision == game.identityLinkRevision &&
                        shown.favoriteRevision == game.favoriteRevision
                    ) {
                        pages.games[at] = shown.copy(favorite = want, favoriteRevision = revision)
                    }
                    bumpReload()
                    bumpFavoriteChanges()
                    setMessage(null)
                    onOwnChange(change, starting)
                }
                ShelfWrite.ChangedElsewhere -> {
                    setMessage(resources.getString(R.string.browser_favorite_changed))
                    bumpReload()
                }
                ShelfWrite.NotSaved -> setMessage(resources.getString(R.string.browser_favorite_not_saved))
            }
        }
    }

    fun hideFromOptions(opening: OptionsOpening) {
        if (getOptions() !== opening || hasPlayWith() || isModalBlockingHide() || !isStarted() ||
            !liveStarted(lifecycle) || !opening.authority.matches(liveAuthority()) ||
            currentGames().none { it === opening.game }
        ) return
        clearOptions()
        val game = opening.game
        val hide = liveChoice().scope != LibraryBrowseScope.LOCAL_HIDDEN
        val starting = changes.checkpoint.stamp
        val shownBefore = getMessage()
        scope.launch {
            val change = resultOrNull { withContext(Dispatchers.IO) { shelf.hideStamped(game, hide) } }
                ?: ShelfChange(ShelfWrite.NotSaved)
            val unchanged = getMessage() == shownBefore
            when (change.write) {
                ShelfWrite.Saved -> {
                    if (unchanged) setMessage(null)
                    bumpReload()
                    onOwnChange(change, starting)
                }
                ShelfWrite.ChangedElsewhere -> {
                    if (unchanged) setMessage(resources.getString(R.string.browser_favorite_changed))
                    bumpReload()
                }
                ShelfWrite.NotSaved -> if (unchanged) setMessage(resources.getString(R.string.browser_hide_not_saved))
            }
        }
    }

    fun toggleSelection(
        game: LibraryGamePreview,
        authority: PlayWithAuthority,
        expected: LibrarySelectionSnapshot?,
    ) {
        val owner = selectionOwner() ?: return
        if (expected == null || owner.snapshot != expected || !liveSelection(owner, authority) ||
            currentGames().none { it === game }
        ) return
        owner.edit(
            if (game.gameId in owner.visible) LibrarySelectionAction.Unselect else LibrarySelectionAction.Select,
            game,
        ) { liveSelection(owner, authority) }
    }

    fun captureSelection(
        mode: LibraryCaptureMode,
        copy: Boolean,
        favorite: Boolean = false,
        freeArt: Boolean = false,
    ) {
        val owner = selectionOwner() ?: return
        val draft = owner.snapshot ?: return
        val authority = renderedAuthority()
        if (owner.busy || owner.uncertain || !liveSelection(owner, authority)) return
        val ready = currentQuery() as? LibraryQuery.Ready
        val count = if (mode == LibraryCaptureMode.Selected) draft.selectedCount else ready?.games?.size?.toLong()
        val browseView = currentBrowseView()
        val fence = collectionFence()
        scope.launch {
            val command = if (owner.query.unified) {
                val shown = if (ready != null) ready.unified
                else unifiedDisplayed()?.takeIf { it.view === browseView }?.summary
                if (shown == null || !liveSelection(owner, authority) || owner.snapshot != draft ||
                    fence != null && !fence.admit(shown.stamp.collection)
                ) {
                    setMessage(resources.getString(R.string.selection266_unavailable)); return@launch
                }
                if (ready != null && (mode == LibraryCaptureMode.AllMatches || ready.genreAuthority != null &&
                        ready.parsed?.genreIds?.isNotEmpty() == true)
                ) {
                    val frozen = resultOrNull {
                        withContext(Dispatchers.Default) {
                            LibraryCaptureCommand(
                                UUID.randomUUID(), draft, owner.query, mode, checkNotNull(ready.matches),
                            )
                        }
                    }
                    if (!liveSelection(owner, authority) || owner.snapshot != draft) return@launch
                    if (frozen == null) {
                        setMessage(resources.getString(R.string.selection266_unavailable))
                        return@launch
                    }
                    frozen
                } else {
                    LibraryCaptureCommand(
                        UUID.randomUUID(), draft, owner.query, mode, shown, count ?: shown.totals.games,
                    )
                }
            } else {
                val displayed = ready?.displayed ?: resultOrNull {
                    LibraryBackgroundWork.run {
                        withContext(Dispatchers.IO) {
                            LibrarySearchInput.platforms(
                                context, owner.query.scope, owner.query.filter, owner.query.collection,
                            )
                        }
                    }
                } as? LibraryPlatformRead.Ready
                if (!liveSelection(owner, authority) || owner.snapshot != draft) return@launch
                if (displayed == null || fence != null && !fence.admit(displayed.collection)) {
                    if (fence?.invalidate() == true) onCollectionRefused()
                    setMessage(resources.getString(R.string.selection266_unavailable)); return@launch
                }
                LibraryCaptureCommand(
                    UUID.randomUUID(), draft, owner.query, mode, displayed,
                    count ?: displayed.summary.visibleCount,
                )
            }
            owner.capture(command, copy, { liveSelection(owner, authority) }) { sealed ->
                if (liveSelection(owner, authority)) {
                    if (copy) { bumpSelectionRead(); return@capture }
                    if (favorite) {
                        if (!LibraryFavoriteWork.start(shelf.bulkFavorites(), sealed, owner) {
                                liveSelection(owner, authority) &&
                                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                            }
                        ) setMessage(resources.getString(R.string.favorite266_busy))
                    } else if (freeArt || isScreenScraperReady()) {
                        batch.offerCaptured(CapturedScrapeOffer(owner, sealed, authority, freeArt))
                    }
                }
            }
        }
    }
}
