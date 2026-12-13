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
        LibraryScanStatus.FolderScopeChanged -> resources.getString(R.string.scan_status_folder_scope_changed)
        LibraryScanStatus.UpdatedViewPending -> resources.getString(R.string.scan_status_view_pending)
        LibraryScanStatus.StoreChanged -> resources.getString(R.string.scan_status_store_changed)
        is LibraryScanStatus.Published -> when {
            watch.allPlatforms && !status.completeScope -> resources.getString(R.string.batch_rescan_all_partial)
            !status.completeScope -> resources.getString(R.string.batch_rescan_partial, watch.label)
            watch.allPlatforms -> resources.getString(R.string.batch_rescan_all_done)
            else -> resources.getString(R.string.batch_rescan_done, watch.label)
        }
        LibraryScanStatus.Stopped -> null
        LibraryScanStatus.Busy,
        LibraryScanStatus.BackgroundBusy ->
            resources.getString(R.string.batch_rescan_running)
        else ->
            if (watch.allPlatforms) resources.getString(R.string.batch_rescan_all_failed)
            else resources.getString(R.string.batch_rescan_failed, watch.label)
    }

/** A queued review can replace the last result before this screen resumes. Retire a missed finish silently. */
internal fun resolveRescanNotice(
    resources: Resources,
    watch: RescanWatch,
    owner: String?,
    done: ScanSession.Finished?,
    onFinish: (RescanWatch, String?) -> Unit,
) {
    if (done?.token == watch.token) {
        onFinish(watch, formatRescanCompletion(resources, watch, done.status))
    } else if (owner != watch.token) {
        onFinish(watch, null)
    }
}

/** Observes platform rescan completion and auto-dismisses transient status banners. */
@Composable
internal fun LibraryRescanAndNoticeEffects(
    resources: Resources,
    scanFinished: ScanSession.Finished?,
    scanRunning: Boolean,
    rescanWatch: RescanWatch?,
    transientNotice: TransientNotice?,
    onFinishRescan: (RescanWatch, String?) -> Unit,
    onClearTransient: (TransientNotice) -> Unit,
) {
    LaunchedEffect(scanFinished, scanRunning, rescanWatch) {
        val watch = rescanWatch ?: return@LaunchedEffect
        // The two collected flows can lag submission or finish. Release follows publication, so read owner first.
        val owner = ScanSession.owner
        val done = scanFinished?.takeIf { it.token == watch.token } ?: ScanSession.finished.value
        resolveRescanNotice(resources, watch, owner, done, onFinishRescan)
    }
    LaunchedEffect(transientNotice) {
        val notice = transientNotice ?: return@LaunchedEffect
        delay(RESCAN_MESSAGE_MS)
        onClearTransient(notice)
    }
}

/** Live host bridge supplied by [LibraryBrowser] to [LibraryShelfActions]. */
internal class LibraryShelfActionsHost(
    val context: Context,
    val resources: Resources,
    val shelf: LibraryShelf,
    val scope: CoroutineScope,
    val lifecycle: Lifecycle,
    val pages: LibraryBrowsePages<BrowseView>,
    val changes: LibraryChangeWatch,
    val batch: LibraryBatchScrape<BatchScrapeOffer, CapturedScrapeOffer>,
    val isStarted: () -> Boolean,
    val hasPlayWith: () -> Boolean,
    val liveAuthority: () -> PlayWithAuthority,
    val liveChoice: () -> PlatformLibraryView,
    val currentGames: () -> List<LibraryGamePreview>,
    val getOptions: () -> OptionsOpening?,
    val clearOptions: () -> Unit,
    val isModalBlockingHide: () -> Boolean,
    val getMessage: () -> String?,
    val setMessage: (String?) -> Unit,
    val bumpReload: () -> Unit,
    val bumpFavoriteChanges: () -> Unit,
    val onOwnChange: (ShelfChange, LibraryChangeStamp?) -> Unit,
    val selectionOwner: () -> LibrarySelectionOwner?,
    val liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    val renderedAuthority: () -> PlayWithAuthority,
    val currentQuery: () -> LibraryQuery?,
    val currentBrowseView: () -> BrowseView,
    val unifiedDisplayed: () -> DisplayedUnified?,
    val collectionFence: () -> LibraryCollectionInputFence?,
    val onCollectionRefused: () -> Unit,
    val isScreenScraperReady: () -> Boolean,
)

/**
 * Coordinates durable shelf mutations (favorite, hide/unhide) and multi-select capture commands
 * for [LibraryBrowser] with strict authority and optimistic-concurrency checks.
 */
@Stable
internal class LibraryShelfActions(initialHost: LibraryShelfActionsHost) {
    internal var host: LibraryShelfActionsHost = initialHost

    fun favorite(game: LibraryGamePreview) {
        if (host.hasPlayWith()) return
        val starting = host.changes.checkpoint.stamp
        host.scope.launch {
            val want = game.favorite != true
            val change = resultOrNull { withContext(Dispatchers.IO) { host.shelf.favoriteStamped(game, want) } }
                ?: ShelfChange(ShelfWrite.NotSaved)
            when (change.write) {
                ShelfWrite.Saved -> {
                    val at = host.pages.games.indexOfFirst { it.gameId == game.gameId }
                    val shown = host.pages.games.getOrNull(at)
                    val revision = change.fieldRevision
                    val generation = change.after?.generation
                    if (shown != null && revision != null && generation != null &&
                        generation == host.changes.checkpoint.stamp?.generation &&
                        shown.identityLinkRevision == game.identityLinkRevision &&
                        shown.favoriteRevision == game.favoriteRevision
                    ) {
                        host.pages.games[at] = shown.copy(favorite = want, favoriteRevision = revision)
                    }
                    host.bumpReload()
                    host.bumpFavoriteChanges()
                    host.setMessage(null)
                    host.onOwnChange(change, starting)
                }
                ShelfWrite.ChangedElsewhere -> {
                    host.setMessage(host.resources.getString(R.string.browser_favorite_changed))
                    host.bumpReload()
                }
                ShelfWrite.NotSaved -> host.setMessage(host.resources.getString(R.string.browser_favorite_not_saved))
            }
        }
    }

    fun hideFromOptions(opening: OptionsOpening) {
        if (host.getOptions() !== opening || host.hasPlayWith() || host.isModalBlockingHide() || !host.isStarted() ||
            !liveStarted(host.lifecycle) || !opening.authority.matches(host.liveAuthority()) ||
            host.currentGames().none { it === opening.game }
        ) return
        host.clearOptions()
        val game = opening.game
        val hide = host.liveChoice().scope != LibraryBrowseScope.LOCAL_HIDDEN
        val starting = host.changes.checkpoint.stamp
        val shownBefore = host.getMessage()
        host.scope.launch {
            val change = resultOrNull { withContext(Dispatchers.IO) { host.shelf.hideStamped(game, hide) } }
                ?: ShelfChange(ShelfWrite.NotSaved)
            val unchanged = host.getMessage() == shownBefore
            when (change.write) {
                ShelfWrite.Saved -> {
                    if (unchanged) host.setMessage(null)
                    host.bumpReload()
                    host.onOwnChange(change, starting)
                }
                ShelfWrite.ChangedElsewhere -> {
                    if (unchanged) host.setMessage(host.resources.getString(R.string.browser_favorite_changed))
                    host.bumpReload()
                }
                ShelfWrite.NotSaved ->
                    if (unchanged) host.setMessage(host.resources.getString(R.string.browser_hide_not_saved))
            }
        }
    }

    fun toggleSelection(
        game: LibraryGamePreview,
        authority: PlayWithAuthority,
        expected: LibrarySelectionSnapshot?,
    ) {
        val owner = host.selectionOwner() ?: return
        if (expected == null || owner.snapshot != expected || !host.liveSelection(owner, authority) ||
            host.currentGames().none { it === game }
        ) return
        owner.edit(
            if (game.gameId in owner.visible) LibrarySelectionAction.Unselect else LibrarySelectionAction.Select,
            game,
        ) { host.liveSelection(owner, authority) }
    }

    fun captureSelection(
        mode: LibraryCaptureMode,
        copy: Boolean,
        favorite: Boolean = false,
        freeArt: Boolean = false,
    ) {
        val owner = host.selectionOwner() ?: return
        val draft = owner.snapshot ?: return
        val authority = host.renderedAuthority()
        if (owner.busy || owner.uncertain || !host.liveSelection(owner, authority)) return
        if (owner.captureRefresh.pending) {
            if (LibraryFavoriteWork.active?.inputOwner === owner) {
                host.setMessage(host.resources.getString(R.string.favorite266_busy))
            }
            return
        }
        val ready = host.currentQuery() as? LibraryQuery.Ready
        val count = if (mode == LibraryCaptureMode.Selected) draft.selectedCount else ready?.games?.size?.toLong()
        val browseView = host.currentBrowseView()
        val fence = host.collectionFence()
        host.scope.launch {
            val command = if (owner.query.unified) {
                val shown = if (ready != null) ready.unified
                else host.unifiedDisplayed()?.takeIf { it.view === browseView }?.summary
                if (shown == null || !host.liveSelection(owner, authority) || owner.snapshot != draft ||
                    fence != null && !fence.admit(shown.stamp.collection)
                ) {
                    host.setMessage(host.resources.getString(R.string.selection266_unavailable)); return@launch
                }
                if (ready != null && (mode == LibraryCaptureMode.AllMatches ||
                        ready.genreAuthority != null && ready.dependsOnGenres)
                ) {
                    val frozen = resultOrNull {
                        withContext(Dispatchers.Default) {
                            LibraryCaptureCommand(
                                UUID.randomUUID(), draft, owner.query, mode, checkNotNull(ready.matches),
                            )
                        }
                    }
                    if (!host.liveSelection(owner, authority) || owner.snapshot != draft) return@launch
                    if (frozen == null) {
                        host.setMessage(host.resources.getString(R.string.selection266_unavailable))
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
                                host.context, owner.query.scope, owner.query.filter, owner.query.collection,
                            )
                        }
                    }
                } as? LibraryPlatformRead.Ready
                if (!host.liveSelection(owner, authority) || owner.snapshot != draft) return@launch
                if (displayed == null || fence != null && !fence.admit(displayed.collection)) {
                    if (fence?.invalidate() == true) host.onCollectionRefused()
                    host.setMessage(host.resources.getString(R.string.selection266_unavailable)); return@launch
                }
                LibraryCaptureCommand(
                    UUID.randomUUID(), draft, owner.query, mode, displayed,
                    count ?: displayed.summary.visibleCount,
                )
            }
            owner.capture(command, copy, { host.liveSelection(owner, authority) }) { sealed ->
                if (host.liveSelection(owner, authority)) {
                    if (copy) return@capture
                    if (favorite) {
                        if (!LibraryFavoriteWork.start(host.shelf.bulkFavorites(), sealed, owner) {
                                host.liveSelection(owner, authority) &&
                                    host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                            }
                        ) host.setMessage(host.resources.getString(R.string.favorite266_busy))
                    } else if (freeArt || host.isScreenScraperReady()) {
                        host.batch.offerCaptured(CapturedScrapeOffer(owner, sealed, authority, freeArt))
                    } else {
                        host.setMessage(host.resources.getString(R.string.scraper_credentials_unavailable))
                    }
                }
            }
        }
    }
}
