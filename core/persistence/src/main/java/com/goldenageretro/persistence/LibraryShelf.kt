/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow

/** One platform in the browser's sidebar: its stable ID (null for games with no system yet) and how many games show. */
data class ShelfPlatform(val platformId: String?, val games: Long)

/** A local scan finish and the optional combined view proven current in the very same transaction. */
data class PlatformScanCheckpoint(val local: LibraryChangeStamp, val unified: UnifiedLibraryStamp?)

/** What a Favorite or Hide press did, said plainly: kept, changed elsewhere first, or not kept (INV-80: never silently lost). */
enum class ShelfWrite { Saved, ChangedElsewhere, NotSaved }

/** A verified edit and optional snapshots taken inside its own transaction, never a later latest-read (252). */
data class ShelfChange(val write: ShelfWrite, val before: LibraryChangeStamp? = null, val after: LibraryChangeStamp? = null,
    val fieldRevision: Long? = null, val generation: String? = null)

/**
 * What a checked hide did (baseline 193): kept; refused because the Library's shown list changed since the selection
 * was read, or its authority cannot be trusted; changed elsewhere first; or not kept. Nothing is written when refused.
 */
enum class CheckedShelfWrite { Saved, ScopeChanged, ScopeUnavailable, ChangedElsewhere, NotSaved }

/**
 * The game browser's own reads and its one write (IMPLEMENTATION-BASELINE-55): the platforms shown with their counts, and
 * Favorite. Counts are the games the browser shows: not hidden, not from a folder the user removed (INV-181) and not from
 * a subfolder the user unticked (INV-267).
 */
class LibraryShelf internal constructor(
    private val store: DurableStore,
    /** How a busy store is waited for between tries; tests pass their own so the retry is exact (INV-265). */
    private val wait: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    /** The store's snapshot; tests put a background writer in the gap after it, where the race happens. */
    private val snapshot: suspend () -> StoreSnapshot = { store.snapshot() },
) {
    /** Every platform with at least one shown game, most games first, and the total. */
    suspend fun platforms(): Pair<Long, List<ShelfPlatform>> = store.assetTransaction {
        val head = usePrepared("SELECT browseId FROM library_browse_head LIMIT 1") { if (it.step()) it.getText(0) else null }
            ?: return@assetTransaction 0L to emptyList()
        val rows = usePrepared(
            "SELECT e.platformId, COUNT(*) FROM library_browse_entry e " +
                "LEFT JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
                "LEFT JOIN library_root r ON r.rootId=g.rootId " +
                "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
                "WHERE e.browseId=? AND ${LibraryFolderScopeQueries.SHOWN_ENTRY} " +
                "AND COALESCE(s.hidden,0)=0 GROUP BY e.platformId ORDER BY COUNT(*) DESC, e.platformId") {
            it.bindText(1, head)
            buildList { while (it.step()) add(ShelfPlatform(if (it.isNull(0)) null else it.getText(0), it.getLong(1))) }
        }
        rows.sumOf { it.games } to rows
    }

    /** How many favorites the browser shows: not hidden, not removed and not unticked, as the platform counts. */
    suspend fun favorites(): Long = store.assetTransaction {
        val head = usePrepared("SELECT browseId FROM library_browse_head LIMIT 1") { if (it.step()) it.getText(0) else null }
            ?: return@assetTransaction 0L
        usePrepared(
            "SELECT COUNT(*) FROM library_browse_entry e " +
                "LEFT JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
                "LEFT JOIN library_root r ON r.rootId=g.rootId " +
                "JOIN library_game_state s ON s.gameId=e.gameId " +
                "WHERE e.browseId=? AND ${LibraryFolderScopeQueries.SHOWN_ENTRY} " +
                "AND COALESCE(s.hidden,0)=0 AND s.favorite=1") {
            it.bindText(1, head)
            if (it.step()) it.getLong(0) else 0L
        }
    }

    /** How many games are hidden, from folders and subfolders that are still chosen: the Hidden row's count. */
    suspend fun hidden(): Long = store.assetTransaction {
        val head = usePrepared("SELECT browseId FROM library_browse_head LIMIT 1") { if (it.step()) it.getText(0) else null }
            ?: return@assetTransaction 0L
        usePrepared(
            "SELECT COUNT(*) FROM library_browse_entry e " +
                "LEFT JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
                "LEFT JOIN library_root r ON r.rootId=g.rootId " +
                "JOIN library_game_state s ON s.gameId=e.gameId " +
                "WHERE e.browseId=? AND ${LibraryFolderScopeQueries.SHOWN_ENTRY} " +
                "AND s.hidden=1") {
            it.bindText(1, head)
            if (it.step()) it.getLong(0) else 0L
        }
    }

    /**
     * What the Library shows was last committed as (baseline 250), read from the guarded clocks and the published head
     * in one bounded transaction: no game row is read. Unavailable when any part cannot be trusted.
     */
    suspend fun changeStamp(): LibraryChangeRead = store.libraryChangeStamp()

    /**
     * A platform walk can leave the local head unchanged while repairing the combined index. Only a matching
     * [UnifiedLibraryStamp.sameView] may preserve a displayed result. A missing proof still permits the usual
     * local refresh. Read only bounded metadata, never a game page, a provider or an external file.
     */
    suspend fun platformScanCheckpoint(): PlatformScanCheckpoint? {
        fun publishing() = store.scanForegroundGate.isLocked || store.unifiedPublicationGate.isLocked
        val result = store.callerBoundTransaction { meta ->
            val local = (LibraryChangeStamps.read(this, meta) as? LibraryChangeRead.Current)?.stamp
                ?: return@callerBoundTransaction null
            val unified = if (local.browseId == null || publishing()) null else try {
                val titles = LibraryBrowseTitles(Locale.getDefault().toLanguageTag())
                val pin = UnifiedLibraryViewAuthority.read(this, meta, titles)
                if (pin == null || pin.updatePending || pin.outputClock != pin.build.outputRevision ||
                    pin.currentSource.browseId?.toString() != local.browseId ||
                    pin.currentSource.browseHeadRevision != local.browseHeadRevision ||
                    UnifiedLibraryQueries.active(this) != null || LibraryBrowseQueries.active(this) != null ||
                    LibraryProjectionQueries.active(this) != null
                ) null else UnifiedLibraryStamp(pin)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An invalid combined head, locale or clock cannot invalidate the trusted local reset.
                null
            }
            PlatformScanCheckpoint(local, unified)
        }
        currentCoroutineContext().ensureActive()
        return if (result?.unified != null && publishing()) result.copy(unified = null) else result
    }

    /**
     * Hints, only while collected, that [changeStamp] should be read (baseline 250 C1): once when the observer is
     * registered, then whenever it may read differently. Never a change by itself. It fails when the store closes or is
     * being recovered.
     */
    fun changeHints(includeCollections: Boolean = false, includeGenres: Boolean = false): Flow<Unit> =
        store.libraryChangeHints(includeCollections, includeGenres)

    /** Sets or clears [game]'s Favorite through the store's revision-checked writer. */
    suspend fun favorite(game: LibraryGamePreview, favorite: Boolean): ShelfWrite =
        write(game, GameStateField.Favorite, game.favoriteRevision, favorite, capture = false).write

    /** Hides [game] or shows it again (Doug, 2026-09-27: long press, Hide); the game file is never touched. */
    suspend fun hide(game: LibraryGamePreview, hidden: Boolean): ShelfWrite =
        write(game, GameStateField.Hidden, game.hiddenRevision, hidden, capture = false).write

    /** Favorite with exact optional committed evidence for temporary-filter reset. */
    suspend fun favoriteStamped(game: LibraryGamePreview, favorite: Boolean): ShelfChange =
        write(game, GameStateField.Favorite, game.favoriteRevision, favorite, capture = true)

    /** Hide with the same receipt, retry and revision checks, plus optional transaction evidence. */
    suspend fun hideStamped(game: LibraryGamePreview, hidden: Boolean): ShelfChange =
        write(game, GameStateField.Hidden, game.hiddenRevision, hidden, capture = true)

    /**
     * A user's edit meets a busy store when a background writer (the end of a scan's publication) takes it in the gap
     * between the snapshot, which waits for the writer, and the edit, which only tries; nothing is written then, so it is
     * tried again from a fresh snapshot with the user's own base revision, for at most
     * [BUSY_TRIES] × [BUSY_WAIT_MS]. A real change by someone else still answers ChangedElsewhere (INV-271, found
     * 2026-09-29: the first of 1,000 games hidden right after a scan failed as busy).
     */
    private suspend fun write(game: LibraryGamePreview, field: GameStateField, revision: Long, value: Boolean,
        capture: Boolean): ShelfChange {
        var evidence = StampedGameStateWrite(GameStateWrite.Busy)
        for (attempt in 0 until BUSY_TRIES) {
            if (attempt > 0) wait(BUSY_WAIT_MS)
            val current = snapshot()
            val command = GameStateSet(current.generation, current.epoch, UUID.randomUUID(), game.gameId,
                field, game.identityLinkRevision, revision, value)
            evidence = if (capture) store.setGameStateStamped(command) else StampedGameStateWrite(store.setGameState(command))
            if (evidence.write != GameStateWrite.Busy) break
        }
        val result = when (evidence.write) {
            is GameStateWrite.Durable -> ShelfWrite.Saved
            is GameStateWrite.Conflict, GameStateWrite.IdentityChanged, GameStateWrite.WrongGeneration -> ShelfWrite.ChangedElsewhere
            else -> ShelfWrite.NotSaved
        }
        return ShelfChange(result, evidence.before, evidence.after, (evidence.write as? GameStateWrite.Durable)?.fieldRevision, evidence.generation)
    }

    /**
     * Hides [game] only while the shown list it was selected from is unchanged (baseline 193): [authority] is checked
     * by the store inside the same write transaction as the revision-checked hide, before anything is written. A busy
     * store is waited for as [hide]'s is, each try checking the authority afresh; a changed scope is final.
     */
    suspend fun hideChecked(game: LibraryGamePreview, authority: LibraryScopeAuthority): CheckedShelfWrite {
        var write: GameStateWrite = GameStateWrite.Busy
        for (attempt in 0 until BUSY_TRIES) {
            if (attempt > 0) wait(BUSY_WAIT_MS)
            val current = snapshot()
            write = store.setGameStateChecked(CheckedGameStateSet(GameStateSet(current.generation, current.epoch,
                UUID.randomUUID(), game.gameId, GameStateField.Hidden, game.identityLinkRevision, game.hiddenRevision,
                true), authority))
            if (write != GameStateWrite.Busy) break
        }
        return when (write) {
            is GameStateWrite.Durable -> CheckedShelfWrite.Saved
            GameStateWrite.ScopeChanged -> CheckedShelfWrite.ScopeChanged
            GameStateWrite.ScopeUnavailable -> CheckedShelfWrite.ScopeUnavailable
            is GameStateWrite.Conflict, GameStateWrite.IdentityChanged, GameStateWrite.WrongGeneration ->
                CheckedShelfWrite.ChangedElsewhere
            else -> CheckedShelfWrite.NotSaved
        }
    }

    /** Selection drafts survive navigation; reading one never restores Select mode or an action. */
    fun selections(): LibrarySelections = store.librarySelections()

    /** Capture-only bulk boundary; Ready is a target snapshot, not successful Favorites. */
    fun bulkCapture(): LibraryBulkCapture = store.libraryBulkCapture()

    /** Durable, explicitly resumed additions/conditional Undo against sealed Library targets. */
    fun bulkFavorites(): LibraryFavorites = store.libraryFavorites()

    companion object {
        internal const val STORE_NAME = "goldenage-retro.db"
        const val BUSY_TRIES = 20
        const val BUSY_WAIT_MS = 150L
        fun open(context: Context): LibraryShelf = LibraryShelf(DurableStore.open(context.applicationContext, STORE_NAME))
        internal fun forTesting(store: DurableStore, wait: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
            snapshot: suspend () -> StoreSnapshot = { store.snapshot() }): LibraryShelf = LibraryShelf(store, wait, snapshot)

        /**
         * Every game in one browse view, all pages of one published generation, for the browser's typed search. A whole
         * view read, like voice search's; indexed search at scale is IMP-07.04. Fails rather than returning part of a view.
         */
        suspend fun every(context: Context, scope: LibraryBrowseScope, platformId: String?): List<LibraryGamePreview> {
            val catalog = LibraryBrowseCatalog.open(context)
            try {
                return every(catalog, scope, platformId)
            } finally {
                catalog.close()
            }
        }

        internal suspend fun every(catalog: LibraryBrowseCatalog, scope: LibraryBrowseScope, platformId: String?): List<LibraryGamePreview> {
            val games = mutableListOf<LibraryGamePreview>()
            var view = catalog.firstFiltered(scope, platformId)
            while (true) {
                when (view) {
                    is LibraryBrowseView.Page -> {
                        games += view.games
                        view = catalog.next(view.nextToken ?: return games)
                    }
                    LibraryBrowseView.NoView -> return emptyList()
                    else -> error("Library view unavailable: $view")
                }
            }
        }
    }
}
