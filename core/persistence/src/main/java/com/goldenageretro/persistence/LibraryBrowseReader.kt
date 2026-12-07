/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import androidx.sqlite.SQLiteStatement
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Historical presentation only. Stable game IDs still require a separate qualified launch lookup. */
internal data class LibraryBrowseCard(val gameId: UUID, val originBuildId: UUID,
    val sourceGenerationId: UUID, val sourceDocumentId: String, val platformId: String?,
    val classification: String, val unavailable: Boolean, val displayTitle: String?,
    val titleOrigin: String, val alphaGroup: String?, val favorite: Boolean?, val hidden: Boolean?,
    val favoriteRevision: Long, val hiddenRevision: Long, val identityLinkRevision: Long,
    val editable: Boolean)

internal data class LibraryBrowseSnapshot(val browseId: UUID, val browseHeadRevision: Long,
    val sourceBuildId: UUID, val sourceHeadRevision: Long, val localeTag: String,
    val sortVersion: String, val normalizerVersion: Long, val completeScope: Boolean,
    val visibleCount: Long, val unavailableCount: Long, val unclassifiedCount: Long,
    val userStateEpoch: Long, val platformId: String? = null,
    val scope: LibraryBrowseScope = LibraryBrowseScope.SOURCE_ALL,
    val exactUnclassified: Boolean = false, val folderChange: LibraryChangeStamp? = null,
    val collection: LibraryCollectionScopeProof? = null)

internal sealed interface LibraryBrowseRead {
    data class Page(val snapshot: LibraryBrowseSnapshot, val cards: List<LibraryBrowseCard>,
        val nextToken: UUID?, val updatePending: Boolean, val letterFound: Boolean = true,
        /** Immutable publication totals, distinct from the effective selected presentation. */
        val sourceSnapshot: LibraryBrowseSnapshot = snapshot) : LibraryBrowseRead
    data object NoView : LibraryBrowseRead
    data object LocaleChanged : LibraryBrowseRead
    data object InvalidView : LibraryBrowseRead
    data object StoreChanged : LibraryBrowseRead
    data object Unavailable : LibraryBrowseRead
    data object Cancelled : LibraryBrowseRead
    data object Busy : LibraryBrowseRead
    data object Closed : LibraryBrowseRead
    data object Changed : LibraryBrowseRead
}

/** Single-use, indexed title pages. Reads neither current provider state nor staged candidate rows. */
internal class LibraryBrowseReader private constructor(private val store: DurableStore,
    private val generation: UUID, private val titles: LibraryBrowseTitles,
    private val beforeRead: suspend () -> Unit) {
    private class Rejected(val result: LibraryBrowseRead) : RuntimeException()
    private data class Key(val unknownOrder: Long, val sortKey: ByteArray?, val gameId: String)
    private data class Item(val card: LibraryBrowseCard, val key: Key)
    /** One bounded shown selection's inputs (baseline 193): its pin, its scope authority and its out-of-view ids. */
    private data class Selection(val pin: Pin, val authority: LibraryScopeAuthority, val excluded: Set<UUID>)
    private data class Pin(val head: LibraryBrowseHeadRow, val build: LibraryBrowseBuildRow,
        val source: LibraryProjectionBuildRow, val counts: LibraryProjectionCountRow,
        val snapshot: LibraryBrowseSnapshot, val aliasClock: Long)
    private data class Totals(val visible: Long=0, val unavailable: Long=0, val unclassified: Long=0)
    private data class Progress(val pin: Pin, val snapshot: LibraryBrowseSnapshot,
        val sourceSnapshot: LibraryBrowseSnapshot, val after: Key, val token: UUID,
        val totals: Totals, val wholeView: Boolean)
    private data class Read(val page: LibraryBrowseRead.Page, val next: Progress?)
    private val lifecycle=Any()
    private var started=false
    private var running=false
    private var closed=false
    private var progress: Progress?=null

    suspend fun begin(): LibraryBrowseRead = read(true,null,null,null,LibraryBrowseScope.SOURCE_ALL)
    suspend fun beginPlatform(platformId: String): LibraryBrowseRead =
        read(true,null,null,checkedPlatform(platformId),LibraryBrowseScope.SOURCE_ALL)
    /** A letter seek uses the whole current source-label set, including unloaded rows. */
    suspend fun beginAt(letter: String): LibraryBrowseRead {
        require(letter=="#" || letter.length==1 && (letter[0] in 'A'..'Z' || letter[0] in '0'..'9'))
        return read(true,null,letter,null,LibraryBrowseScope.SOURCE_ALL)
    }
    suspend fun beginAtPlatform(platformId: String, letter: String): LibraryBrowseRead {
        require(letter=="#" || letter.length==1 && (letter[0] in 'A'..'Z' || letter[0] in '0'..'9'))
        return read(true,null,letter,checkedPlatform(platformId),LibraryBrowseScope.SOURCE_ALL)
    }
    suspend fun beginFiltered(scope: LibraryBrowseScope, platformId: String?, letter: String?): LibraryBrowseRead {
        if(letter!=null) require(letter=="#" || letter.length==1 &&
            (letter[0] in 'A'..'Z' || letter[0] in '0'..'9'))
        return read(true,null,letter,platformId?.let(::checkedPlatform),scope)
    }
    /**
     * Indexed pages over the current folder scope, including exact unclassified within any choice scope (254). A
     * [collection] narrows pages, alphabet seek and selected counts to its exact current members (288); its proof is
     * pinned in the same transaction and rechecked by every continuation.
     */
    suspend fun beginScoped(scope: LibraryBrowseScope, filter: LibraryPlatformFilter?, letter: String?,
        collection: LibraryCollectionSelector? = null): LibraryBrowseRead {
        val id = filter?.platformId
        if (id != null && (id.length !in 1..256 || id.any { it.isISOControl() } ||
                id.toByteArray(Charsets.UTF_8).size > 256)) return LibraryBrowseRead.InvalidView
        if (letter != null) require(letter == "#" || letter.length == 1 &&
            (letter[0] in 'A'..'Z' || letter[0] in '0'..'9'))
        return read(true, null, letter, id, scope, filter, currentFolders = true, collection = collection)
    }
    suspend fun next(token: UUID): LibraryBrowseRead =
        read(false,token,null,null,LibraryBrowseScope.SOURCE_ALL)
    /**
     * All currently visible games in one read-only WAL snapshot (bounded by [limit]), avoiding per-page writer
     * transactions when a full-library consumer such as the Slot Machine needs the whole visible pool at once.
     */
    suspend fun allVisible(limit: Int): LibraryBrowseRead {
        if (limit !in 1..MAX_ALL_VISIBLE) return LibraryBrowseRead.InvalidView
        var admitted = false
        try {
            claim(true, null)
            admitted = true
            val caller = currentCoroutineContext()
            fun live() {
                caller.ensureActive()
                if (synchronized(lifecycle) { closed }) throw CancellationException("Browse reader closed")
            }
            live(); beforeRead(); live()
            val page = store.librarySearchRead { meta, walLive ->
                fun checkLive() { live(); walLive() }
                checkLive(); LibraryProjectionQueries.owner(this, generation)
                val changes = LibraryProjectionQueries.totalChanges(this)
                val pin = pin(this)
                exact(this, pin)
                val snapshot = scopedSnapshot(
                    this, meta, pin, LibraryBrowseScope.LIBRARY_VISIBLE, null, null, ::checkLive,
                )
                checkFolderScope(this, meta, snapshot)
                if (snapshot.visibleCount > limit.toLong()) invalid()
                val cards = allVisibleCards(this, pin, limit, snapshot.visibleCount.toInt(), ::checkLive)
                val totals = Totals(
                    cards.size.toLong(),
                    cards.count { it.unavailable }.toLong(),
                    cards.count { it.platformId == null }.toLong(),
                )
                if (totals.visible != snapshot.visibleCount || totals.unavailable != snapshot.unavailableCount ||
                    totals.unclassified != snapshot.unclassifiedCount) invalid()
                checkLive(); LibraryProjectionQueries.owner(this, generation)
                exact(this, pin)
                checkFolderScope(this, meta, snapshot)
                if (LibraryProjectionQueries.totalChanges(this) != changes) invalid()
                LibraryBrowseRead.Page(snapshot, cards, null, pending(this, pin), sourceSnapshot = pin.snapshot)
            }
            synchronized(lifecycle) { live(); closed = true; progress = null }
            return page
        } catch (failure: Rejected) {
            if (admitted) close()
            return failure.result
        } catch (failure: LibraryProjectionRejected) {
            close()
            return if (failure.result == LibraryProjectionResult.StoreChanged) LibraryBrowseRead.StoreChanged
                else LibraryBrowseRead.InvalidView
        } catch (_: LibraryPlatformGroups.TooMany) {
            close(); return LibraryBrowseRead.InvalidView
        } catch (_: ObservedOutcomeInvalid) {
            close(); return LibraryBrowseRead.InvalidView
        } catch (_: LibraryBrowseTitles.LimitReached) {
            close(); return LibraryBrowseRead.InvalidView
        } catch (_: CancellationException) {
            close(); return LibraryBrowseRead.Cancelled
        } catch (_: android.database.SQLException) {
            close(); return LibraryBrowseRead.Unavailable
        } catch (_: IOException) {
            close(); return LibraryBrowseRead.Unavailable
        } catch (_: LibraryBackgroundBusyException) {
            close(); return LibraryBrowseRead.Unavailable
        } catch (_: IllegalStateException) {
            close(); return LibraryBrowseRead.Unavailable
        } finally {
            if (admitted) synchronized(lifecycle) { running = false }
        }
    }
    fun close() = synchronized(lifecycle) { closed=true; progress=null }

    /**
     * One single-use metadata session; the pin, guarded clocks, folder choices and any [collection] proof share its
     * transaction (254, 288).
     */
    suspend fun platforms(scope: LibraryBrowseScope, filter: LibraryPlatformFilter?,
        collection: LibraryCollectionSelector? = null): LibraryPlatformRead {
        filter?.platformId?.let { id ->
            // Bound caller text before UTF-8 allocation, including invalid public API arguments.
            if (id.length !in 1..256 || id.any { it.isISOControl() } ||
                id.toByteArray(Charsets.UTF_8).size > 256)
                return LibraryPlatformRead.Refused(LibraryPlatformRefusal.INVALID_VIEW)
        }
        var admitted = false
        fun refused(reason: LibraryPlatformRefusal) = LibraryPlatformRead.Refused(reason)
        try {
            claim(true, null)
            admitted = true
            val caller = currentCoroutineContext()
            fun live() {
                caller.ensureActive()
                if (synchronized(lifecycle) { closed }) throw CancellationException("Browse reader closed")
            }
            live(); beforeRead(); live()
            val result = store.assetTransaction { meta ->
                live(); LibraryProjectionQueries.owner(this, generation)
                val changes = LibraryProjectionQueries.totalChanges(this)
                val pin = pin(this)
                exact(this, pin)
                val scopeRead = LibraryScopeAuthorities.read(this, generation)
                val authority = when (scopeRead) {
                    is LibraryScopeAuthorities.Read.Current -> pinned(pin, scopeRead.authority)
                    LibraryScopeAuthorities.Read.Exhausted -> return@assetTransaction refused(LibraryPlatformRefusal.SCOPE_AUTHORITY_EXHAUSTED)
                    LibraryScopeAuthorities.Read.Unavailable -> return@assetTransaction refused(LibraryPlatformRefusal.SCOPE_AUTHORITY_UNAVAILABLE)
                }
                val change = (LibraryChangeStamps.read(this, meta) as? LibraryChangeRead.Current)?.stamp
                    ?: return@assetTransaction refused(LibraryPlatformRefusal.SCOPE_AUTHORITY_UNAVAILABLE)
                if (change.generation != generation.toString() || change.browseId != pin.build.browseId ||
                    change.browseHeadRevision != pin.head.revision || change.gameState != pin.snapshot.userStateEpoch) invalid()
                val proof = LibraryCollectionScopeQueries.read(this, meta, collection)
                val grouped = LibraryPlatformGroups.read(this, pin.build.browseId, scope, filter, ::live, collection)
                val totals = grouped.totals
                if (totals.source != pin.snapshot.visibleCount || totals.unavailable != pin.snapshot.unavailableCount ||
                    totals.unclassified != pin.snapshot.unclassifiedCount) invalid()
                live(); LibraryProjectionQueries.owner(this, generation)
                exact(this, pin)
                if (LibraryScopeAuthorities.read(this, generation) != scopeRead ||
                    LibraryChangeStamps.read(this, meta) != LibraryChangeRead.Current(change) ||
                    LibraryProjectionQueries.totalChanges(this) != changes) invalid()
                LibraryCollectionScopeQueries.verify(this, meta, proof)
                val summary = LibraryBrowseSummary(pin.snapshot.browseId, pin.snapshot.sourceBuildId,
                    pin.snapshot.completeScope, totals.selected, totals.selectedUnavailable,
                    totals.selectedUnclassified, pending(this, pin), pin.snapshot.userStateEpoch,
                    filter?.platformId, scope, proof)
                LibraryPlatformRead.Ready(summary, grouped.groups, change, authority, filter, proof)
            }
            synchronized(lifecycle) { live(); closed = true; progress = null }
            return result
        } catch (failure: Rejected) {
            if (admitted) close()
            return refused(when (failure.result) {
                LibraryBrowseRead.NoView -> LibraryPlatformRefusal.NO_VIEW
                LibraryBrowseRead.LocaleChanged -> LibraryPlatformRefusal.LOCALE_CHANGED
                LibraryBrowseRead.StoreChanged -> LibraryPlatformRefusal.STORE_CHANGED
                LibraryBrowseRead.Busy -> LibraryPlatformRefusal.BUSY
                LibraryBrowseRead.Closed -> LibraryPlatformRefusal.CLOSED
                LibraryBrowseRead.Changed -> LibraryPlatformRefusal.CHANGED
                else -> LibraryPlatformRefusal.INVALID_VIEW
            })
        } catch (failure: LibraryProjectionRejected) {
            close()
            return refused(if (failure.result == LibraryProjectionResult.StoreChanged)
                LibraryPlatformRefusal.STORE_CHANGED else LibraryPlatformRefusal.INVALID_VIEW)
        } catch (_: LibraryPlatformGroups.TooMany) {
            close(); return refused(LibraryPlatformRefusal.TOO_MANY_GROUPS)
        } catch (_: LibraryCollectionScopeQueries.Changed) {
            // A missing, inactive or changed collection is a refusal, never an empty successful inventory.
            close(); return refused(LibraryPlatformRefusal.CHANGED)
        } catch (_: LibraryCollectionScopeQueries.Invalid) {
            close(); return refused(LibraryPlatformRefusal.INVALID_VIEW)
        } catch (_: LibraryCollectionScopeQueries.Unavailable) {
            close(); return refused(LibraryPlatformRefusal.UNAVAILABLE)
        } catch (_: ObservedOutcomeInvalid) {
            close(); return refused(LibraryPlatformRefusal.INVALID_VIEW)
        } catch (_: LibraryBrowseTitles.LimitReached) {
            close(); return refused(LibraryPlatformRefusal.INVALID_VIEW)
        } catch (_: CancellationException) {
            close(); return refused(LibraryPlatformRefusal.CANCELLED)
        } catch (_: android.database.SQLException) {
            close(); return refused(LibraryPlatformRefusal.UNAVAILABLE)
        } catch (_: IOException) {
            close(); return refused(LibraryPlatformRefusal.UNAVAILABLE)
        } finally {
            if (admitted) synchronized(lifecycle) { running = false }
        }
    }

    /** The out-of-view ids within [limit], complete or refused whole, in one pinned read (baseline 192). */
    suspend fun excluded(limit: Int): LibraryBoundedRead =
        if(limit !in 0..LibraryBoundedRead.MAX_IDS) LibraryBoundedRead.InvalidArgument
        else bounded { pin, scope, live ->
            val ids=excludedIds(this,limit,live)
            if(ids==null) LibraryBoundedRead.TooMany(stamp(pin),LibraryBoundedSet.EXCLUDED,limit)
            else LibraryBoundedRead.Excluded(stamp(pin),ids,scope)
        }

    /** The not-hidden games that are not out of view, both sets bounded, from the same snapshot (baseline 192). */
    suspend fun shown(shownLimit: Int, excludedLimit: Int): LibraryBoundedRead {
        val valid=shownLimit in 0..LibraryBoundedRead.MAX_IDS && excludedLimit in 0..LibraryBoundedRead.MAX_IDS
        return if(!valid) LibraryBoundedRead.InvalidArgument else bounded { pin, scope, live ->
            val excluded=excludedIds(this,excludedLimit,live)
            if(excluded==null) LibraryBoundedRead.TooMany(stamp(pin),LibraryBoundedSet.EXCLUDED,excludedLimit)
            else shownGames(this,Selection(pin,scope,excluded),shownLimit,live)
        }
    }

    /**
     * Runs one bounded read as a whole single-use session: claimed like [begin], pinned and checked before and after
     * in one store transaction, then closed. Outcomes and failures map exactly as a paged read's do.
     */
    private suspend fun bounded(
        block: suspend PooledConnection.(Pin, LibraryScopeAuthority, () -> Unit) -> LibraryBoundedRead,
    ): LibraryBoundedRead {
        var admitted=false
        val outcome=try {
            claim(true,null)
            admitted=true
            boundedRead(block)
        } catch(failure: Rejected) {
            if(admitted) close()
            failure.result.asBounded()
        } catch(failure: LibraryProjectionRejected) {
            close()
            if(failure.result==LibraryProjectionResult.StoreChanged) LibraryBoundedRead.StoreChanged
                else LibraryBoundedRead.InvalidView
        } catch(_: ObservedOutcomeInvalid) {
            close(); LibraryBoundedRead.InvalidView
        } catch(_: LibraryBrowseTitles.LimitReached) {
            close(); LibraryBoundedRead.InvalidView
        } catch(_: CancellationException) {
            close(); LibraryBoundedRead.Cancelled
        } catch(_: android.database.SQLException) {
            close(); LibraryBoundedRead.Unavailable
        } catch(_: IOException) {
            close(); LibraryBoundedRead.Unavailable
        } finally {
            if(admitted) synchronized(lifecycle) { running=false }
        }
        return outcome
    }

    /**
     * The claimed bounded read itself: one transaction checked before and after, then the session is closed. The
     * scope authority (baseline 193) is read in that same transaction, must name the pinned head, and must be
     * unchanged at its end; without a trusted one the read is refused by name and nothing is selected.
     */
    private suspend fun boundedRead(
        block: suspend PooledConnection.(Pin, LibraryScopeAuthority, () -> Unit) -> LibraryBoundedRead,
    ): LibraryBoundedRead {
        val caller=currentCoroutineContext()
        fun live() {
            caller.ensureActive()
            if(synchronized(lifecycle) { closed }) throw CancellationException("Browse reader closed")
        }
        live(); beforeRead(); live()
        val result=store.assetTransaction {
            live(); LibraryProjectionQueries.owner(this,generation)
            val changes=LibraryProjectionQueries.totalChanges(this)
            val pin=pin(this)
            exact(this,pin)
            val scope=LibraryScopeAuthorities.read(this,generation)
            val read=when(scope) {
                is LibraryScopeAuthorities.Read.Current -> this.block(pin,pinned(pin,scope.authority),::live)
                LibraryScopeAuthorities.Read.Exhausted -> LibraryBoundedRead.ScopeAuthorityExhausted
                LibraryScopeAuthorities.Read.Unavailable -> LibraryBoundedRead.ScopeAuthorityUnavailable
            }
            live(); LibraryProjectionQueries.owner(this,generation)
            exact(this,pin)
            if(LibraryScopeAuthorities.read(this,generation)!=scope) invalid()
            if(LibraryProjectionQueries.totalChanges(this)!=changes) invalid()
            read
        }
        synchronized(lifecycle) { live(); closed=true; progress=null }
        return result
    }

    /** [authority] when it names exactly the pinned browse head (baseline 193); otherwise the read is invalid. */
    private fun pinned(pin: Pin, authority: LibraryScopeAuthority): LibraryScopeAuthority {
        val same=authority.browseId==pin.snapshot.browseId &&
            authority.browseHeadRevision==pin.snapshot.browseHeadRevision && authority.generation==generation
        return if(same) authority else invalid()
    }

    private fun stamp(pin: Pin) = LibraryReadStamp(pin.snapshot.browseId,pin.snapshot.browseHeadRevision,
        pin.snapshot.sourceBuildId,pin.snapshot.sourceHeadRevision,pin.snapshot.userStateEpoch,pin.aliasClock)

    /**
     * The distinct canonical out-of-view ids from the REMOVED membership (in its head-first bounded form, 193 C1)
     * and the exact UNTICKED predicate, or null once either
     * statement yields `limit+1` rows or the distinct set passes [limit]; the partial ids are then dropped. The bound
     * is checked before it is bound, so a negative LIMIT (no bound in SQLite) can never reach a statement. Each id's
     * type and byte length are measured in SQL first (192 C1), so a corrupt oversized id is refused unread.
     */
    private suspend fun excludedIds(db: PooledConnection, limit: Int, live: () -> Unit): Set<UUID>? {
        require(limit in 0..LibraryBoundedRead.MAX_IDS)
        val cap=limit.toLong()+1
        val ids=LinkedHashSet<UUID>()
        var over=false
        for(sql in LibraryPendingSources1202.exclusions(bounded = true)) {
            if(!over) over=db.usePrepared(boundedIdsSql(sql)) { statement ->
                statement.bindLong(1,cap)
                var rows=0L
                var stop=false
                while(!stop && statement.step()) {
                    live()
                    ids += boundedId(statement)
                    rows++
                    stop=rows>=cap || ids.size>limit
                }
                stop
            }
        }
        if(over) ids.clear()
        return ids.takeUnless { over }
    }

    /**
     * One measured id row (192 C1): stored as TEXT of exactly 36 bytes, and only then read, at most 36 characters,
     * as a canonical UUID. Any other row refuses the whole read; it is never skipped.
     */
    private fun boundedId(row: SQLiteStatement): UUID {
        val typed=row.getColumnType(0)==TEXT && row.getText(0)=="text" && row.getColumnType(2)==TEXT
        val sized=row.getColumnType(1)==INTEGER && row.getLong(1)==UUID_BYTES
        if(!typed || !sized) invalid()
        return uuid(row.getText(2))
    }

    /**
     * The not-hidden scope paged in this transaction with [excluded] left out, keeping at most `limit+1` previews and
     * one transient page; every scope row is read and counted against the validated scope count when complete.
     */
    private suspend fun shownGames(db: PooledConnection, selection: Selection, limit: Int,
        live: () -> Unit): LibraryBoundedRead {
        val pin=selection.pin
        val excluded=selection.excluded
        val scope=filteredSnapshot(db,pin.snapshot,LibraryBrowseScope.LIBRARY_VISIBLE)
        val most=excluded.size.toLong()+limit+PAGE_SIZE+1
        val kept=ArrayList<LibraryGamePreview>()
        var scanned=0L
        var after: Key?=null
        var more=true
        while(more && kept.size<=limit) {
            val page=items(db,pin,null,LibraryBrowseScope.LIBRARY_VISIBLE,after,false,live)
            val rows=page.take(PAGE_SIZE)
            val previous=after
            if(previous!=null && rows.isNotEmpty() && compare(previous,rows.first().key)>=0) invalid()
            scanned=LibraryProjectionQueries.sum(scanned,rows.size.toLong())
            if(scanned>most) invalid()
            rows.filter { it.card.gameId !in excluded }.take(limit+1-kept.size).forEach { kept += it.card.preview() }
            more=page.size>PAGE_SIZE
            after=rows.lastOrNull()?.key
        }
        val stamp=stamp(pin)
        return when {
            kept.size>limit -> LibraryBoundedRead.TooMany(stamp,LibraryBoundedSet.SHOWN,limit)
            scanned!=scope.visibleCount -> invalid()
            else -> LibraryBoundedRead.Shown(stamp,kept.toList(),excluded,selection.authority)
        }
    }

    private fun claim(begin: Boolean, token: UUID?): Progress? = synchronized(lifecycle) {
        if(closed) reject(LibraryBrowseRead.Closed)
        if(running) reject(LibraryBrowseRead.Busy)
        val prior=if(begin) {
            if(started) reject(LibraryBrowseRead.Closed)
            started=true; null
        } else progress?.takeIf { it.token==token } ?: reject(LibraryBrowseRead.Changed)
        running=true
        prior
    }

    private suspend fun read(begin: Boolean, token: UUID?, letter: String?, platformId: String?,
        requestedScope: LibraryBrowseScope, filter: LibraryPlatformFilter? = null,
        currentFolders: Boolean = false, collection: LibraryCollectionSelector? = null): LibraryBrowseRead {
        var admitted=false
        try {
            val prior=claim(begin,token)
            admitted=true
            val caller=currentCoroutineContext()
            fun live() {
                caller.ensureActive()
                if(synchronized(lifecycle) { closed }) throw CancellationException("Browse reader closed")
            }
            live(); beforeRead(); live()
            val result=store.assetTransaction { meta ->
                live(); LibraryProjectionQueries.owner(this,generation)
                val changes=LibraryProjectionQueries.totalChanges(this)
                val pin=prior?.pin ?: pin(this)
                if(prior!=null && LibraryGameStateEpoch.current(this)!=prior.snapshot.userStateEpoch)
                    reject(LibraryBrowseRead.Changed)
                if (prior != null && LibraryAliasEpoch.current(this) != prior.pin.aliasClock)
                    reject(LibraryBrowseRead.Changed)
                exact(this,pin)
                val sourceSnapshot = prior?.sourceSnapshot ?: if (currentFolders)
                    scopedSnapshot(this, meta, pin, requestedScope, filter, collection, ::live)
                    else platformId?.let { platformSnapshot(this, pin, it) } ?: pin.snapshot
                val snapshot = prior?.snapshot ?: if (currentFolders) sourceSnapshot
                    else filteredSnapshot(this, sourceSnapshot, requestedScope)
                if (prior?.snapshot?.folderChange == null && prior?.snapshot?.platformId != null &&
                    platformSnapshot(this, pin, prior.snapshot.platformId) != prior.sourceSnapshot) invalid()
                checkFolderScope(this, meta, snapshot)
                // A continuation revalidates the exact collection proof its first page pinned (288).
                if (prior != null) LibraryCollectionScopeQueries.verify(this, meta, snapshot.collection)
                val selector = snapshot.selector()
                val seek = if (letter == null) null else letterKey(this, pin, snapshot.platformId, letter, snapshot.scope,
                    snapshot.folderChange != null, snapshot.exactUnclassified, selector)
                val page=page(this,pin,snapshot,sourceSnapshot,prior,seek,letter!=null,::live)
                live(); LibraryProjectionQueries.owner(this,generation)
                exact(this,pin)
                checkFolderScope(this, meta, snapshot)
                LibraryCollectionScopeQueries.verify(this, meta, snapshot.collection)
                if(LibraryProjectionQueries.totalChanges(this)!=changes) invalid()
                page
            }
            synchronized(lifecycle) {
                live(); progress=result.next
                if(result.next==null) closed=true
            }
            return result.page
        } catch(failure: Rejected) {
            if(admitted) close()
            return failure.result
        } catch(failure: LibraryProjectionRejected) {
            close()
            return if(failure.result==LibraryProjectionResult.StoreChanged) LibraryBrowseRead.StoreChanged
                else LibraryBrowseRead.InvalidView
        } catch (_: LibraryPlatformGroups.TooMany) {
            close(); return LibraryBrowseRead.InvalidView
        } catch (_: LibraryCollectionScopeQueries.Changed) {
            // A missing, inactive or changed collection is a refusal, never an empty successful page.
            close(); return LibraryBrowseRead.Changed
        } catch (_: LibraryCollectionScopeQueries.Invalid) {
            close(); return LibraryBrowseRead.InvalidView
        } catch (_: LibraryCollectionScopeQueries.Unavailable) {
            close(); return LibraryBrowseRead.Unavailable
        } catch(_: ObservedOutcomeInvalid) {
            close(); return LibraryBrowseRead.InvalidView
        } catch(_: LibraryBrowseTitles.LimitReached) {
            close(); return LibraryBrowseRead.InvalidView
        } catch(_: CancellationException) {
            close(); return LibraryBrowseRead.Cancelled
        } catch(_: android.database.SQLException) {
            close(); return LibraryBrowseRead.Unavailable
        } catch(_: IOException) {
            close(); return LibraryBrowseRead.Unavailable
        } finally {
            if(admitted) synchronized(lifecycle) { running=false }
        }
    }

    private suspend fun pin(db: PooledConnection): Pin {
        val head=LibraryBrowseQueries.head(db) ?: reject(LibraryBrowseRead.NoView)
        val build=LibraryBrowseQueries.read(db,UUID.fromString(head.browseId)) ?: invalid()
        if(build.ownerGeneration!=generation.toString()) reject(LibraryBrowseRead.StoreChanged)
        if(build.localeTag!=titles.locale.toLanguageTag() || build.sortVersion!=titles.sortVersion ||
            build.normalizerVersion!=titles.normalizerVersion) reject(LibraryBrowseRead.LocaleChanged)
        val source=LibraryProjectionQueries.read(db,UUID.fromString(build.sourceBuildId)) ?: invalid()
        val counts=LibraryProjectionCounts.read(db,source.buildId,"all") ?: invalid()
        val userStateEpoch=LibraryGameStateEpoch.current(db) ?: invalid()
        val aliasClock = LibraryAliasEpoch.current(db) ?: invalid()
        if(build.phase!="published" || build.activeSlot!=null || source.phase!="published" ||
            source.ownerGeneration!=build.ownerGeneration ||
            build.sourceHeadRevision!=LibraryProjectionQueries.sum(source.priorHeadRevision,1) ||
            build.scannedCount!=source.entryCount || build.visibleCount!=counts.entryCount ||
            build.unavailableCount!=counts.unavailableCount ||
            build.unclassifiedCount!=counts.unclassifiedCount) invalid()
        val snapshot=LibraryBrowseSnapshot(UUID.fromString(build.browseId),head.revision,
            UUID.fromString(build.sourceBuildId),build.sourceHeadRevision,build.localeTag,
            build.sortVersion,build.normalizerVersion,source.completeScope==1L,
            build.visibleCount,build.unavailableCount,build.unclassifiedCount,userStateEpoch)
        return Pin(head,build,source,counts,snapshot,aliasClock)
    }

    private suspend fun exact(db: PooledConnection, pin: Pin) {
        if(LibraryGameStateEpoch.current(db)!=pin.snapshot.userStateEpoch) invalid()
        if (LibraryAliasEpoch.current(db) != pin.aliasClock) invalid()
        if(LibraryBrowseQueries.read(db,pin.snapshot.browseId)!=pin.build) invalid()
        if(LibraryProjectionQueries.read(db,pin.snapshot.sourceBuildId)!=pin.source ||
            LibraryProjectionCounts.read(db,pin.source.buildId,"all")!=pin.counts) invalid()
    }

    private fun checkedPlatform(id: String): String {
        require(id.isNotEmpty() && id.toByteArray(Charsets.UTF_8).size<=256 &&
            id.none { it.isISOControl() })
        return id
    }

    private suspend fun platformSnapshot(db: PooledConnection, pin: Pin, id: String): LibraryBrowseSnapshot {
        val count=LibraryProjectionCounts.read(db,pin.source.buildId,"platform",id)
        return pin.snapshot.copy(visibleCount=count?.entryCount ?: 0,
            unavailableCount=count?.unavailableCount ?: 0,unclassifiedCount=0,platformId=id)
    }

    /**
     * Group counts and a semantic folder/choice pin for the new scoped path; legacy snapshots stay untouched. A
     * [collection] proof is read in this same transaction and scopes only the selected totals (288).
     */
    private suspend fun scopedSnapshot(db: PooledConnection, meta: StoreMeta, pin: Pin, scope: LibraryBrowseScope,
        filter: LibraryPlatformFilter?, collection: LibraryCollectionSelector?, live: () -> Unit): LibraryBrowseSnapshot {
        val authority = (LibraryScopeAuthorities.read(db, generation) as? LibraryScopeAuthorities.Read.Current)?.authority
            ?: invalid()
        pinned(pin, authority)
        val change = (LibraryChangeStamps.read(db, meta) as? LibraryChangeRead.Current)?.stamp ?: invalid()
        if (change.generation != generation.toString() || change.browseId != pin.build.browseId ||
            change.browseHeadRevision != pin.head.revision || change.gameState != pin.snapshot.userStateEpoch) invalid()
        val proof = LibraryCollectionScopeQueries.read(db, meta, collection)
        val totals = LibraryPlatformGroups.read(db, pin.build.browseId, scope, filter, live, collection).totals
        if (totals.source != pin.snapshot.visibleCount || totals.unavailable != pin.snapshot.unavailableCount ||
            totals.unclassified != pin.snapshot.unclassifiedCount) invalid()
        return pin.snapshot.copy(visibleCount = totals.selected, unavailableCount = totals.selectedUnavailable,
            unclassifiedCount = totals.selectedUnclassified, platformId = filter?.platformId, scope = scope,
            exactUnclassified = filter != null && filter.platformId == null, folderChange = change,
            collection = proof)
    }

    /** A committed folder/choice change invalidates scoped continuations; scan staging alone does not. */
    private suspend fun checkFolderScope(db: PooledConnection, meta: StoreMeta, snapshot: LibraryBrowseSnapshot) {
        val expected = snapshot.folderChange ?: return
        val now = (LibraryChangeStamps.read(db, meta) as? LibraryChangeRead.Current)?.stamp ?: invalid()
        if (now.against(expected) == LibraryChange.Changed) reject(LibraryBrowseRead.Changed)
    }

    /** The exact collection the snapshot's proof names, or null for every ordinary read. */
    private fun LibraryBrowseSnapshot.selector(): LibraryCollectionSelector? =
        collection?.let { LibraryCollectionSelector(it.collectionId) }

    private suspend fun filteredSnapshot(db: PooledConnection, source: LibraryBrowseSnapshot,
        scope: LibraryBrowseScope): LibraryBrowseSnapshot {
        val totals=LibraryBrowseFilteredCounts.read(db,source.browseId.toString(),source.platformId,scope)
        if(totals.invalid!=0L || totals.source!=source.visibleCount ||
            totals.sourceUnavailable!=source.unavailableCount ||
            totals.sourceUnclassified!=source.unclassifiedCount ||
            totals.selected<0 || totals.selected>totals.source ||
            totals.selectedUnavailable<0 || totals.selectedUnavailable>totals.selected ||
            totals.selectedUnclassified<0 || totals.selectedUnclassified>totals.selected) invalid()
        return source.copy(visibleCount=totals.selected,
            unavailableCount=totals.selectedUnavailable,
            unclassifiedCount=totals.selectedUnclassified,scope=scope)
    }

    private suspend fun page(db: PooledConnection, pin: Pin, snapshot: LibraryBrowseSnapshot,
        sourceSnapshot: LibraryBrowseSnapshot, prior: Progress?,
        seek: Key?, letterRequested: Boolean, live: () -> Unit): Read {
        if(letterRequested && seek==null) {
            return Read(LibraryBrowseRead.Page(snapshot,emptyList(),null,pending(db,pin),false),null)
        }
        val after=prior?.after ?: seek
        val items=items(db,pin,snapshot.platformId,snapshot.scope,after,seek!=null && prior==null,live,
            snapshot.folderChange != null, snapshot.exactUnclassified, snapshot.selector())
        val visible=items.take(PAGE_SIZE)
        val finished=items.size<=PAGE_SIZE
        if(prior!=null && visible.isNotEmpty() && compare(prior.after,visible.first().key)>=0) invalid()
        val wholeView=prior?.wholeView ?: !letterRequested
        val totals=accumulate(prior?.totals ?: Totals(),visible)
        if(wholeView) {
            val expected=snapshot
            if(totals.visible>expected.visibleCount || totals.unavailable>expected.unavailableCount ||
                totals.unclassified>expected.unclassifiedCount ||
                finished && (totals.visible!=expected.visibleCount ||
                    totals.unavailable!=expected.unavailableCount ||
                    totals.unclassified!=expected.unclassifiedCount)) invalid()
        }
        val token=if(finished) null else UUID.randomUUID()
        val next=token?.let { Progress(pin,snapshot,sourceSnapshot,visible.last().key,it,totals,wholeView) }
        return Read(LibraryBrowseRead.Page(snapshot,visible.map { it.card },token,pending(db,pin),
            sourceSnapshot = pin.snapshot),next)
    }

    private fun accumulate(prior: Totals, page: List<Item>): Totals = Totals(
        LibraryProjectionQueries.sum(prior.visible,page.size.toLong()),
        LibraryProjectionQueries.sum(prior.unavailable,page.count { it.card.unavailable }.toLong()),
        LibraryProjectionQueries.sum(prior.unclassified,page.count { it.card.platformId==null }.toLong()))

    private suspend fun pending(db: PooledConnection, pin: Pin): Boolean {
        val browseHead=LibraryBrowseQueries.head(db)
        val sourceHead=LibraryProjectionQueries.head(db)
        return browseHead!=pin.head || sourceHead?.buildId!=pin.build.sourceBuildId ||
            sourceHead.revision!=pin.build.sourceHeadRevision
    }

    /**
     * The first key of one alphabet group over the whole scope, unloaded rows included. A [collection] joins the
     * game identity, which this statement otherwise never reads, and applies the exact member predicate (288).
     */
    private suspend fun letterKey(db: PooledConnection, pin: Pin, platformId: String?, letter: String,
        scope: LibraryBrowseScope, currentFolders: Boolean = false, exactUnclassified: Boolean = false,
        collection: LibraryCollectionSelector? = null): Key? {
        val sql="SELECT e.unknownOrder,e.sortKey,e.gameId FROM library_browse_entry e INDEXED BY " +
            (if(platformId==null)
                "index_library_browse_entry_browseId_alphaGroup_unknownOrder_sortKey_gameId "
            else
                "index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId ") +
            (if(scope==LibraryBrowseScope.SOURCE_ALL) "" else
                "LEFT JOIN library_game_state s ON s.gameId=e.gameId ") +
            (if (currentFolders) FOLDER_JOINS else "") +
            (if (collection == null) "" else "LEFT JOIN game_identity i ON i.gameId=e.gameId ") +
            "WHERE e.browseId=?"+(if(platformId==null) "" else " AND e.platformId=?")+
            (if (exactUnclassified) " AND e.platformId IS NULL" else "") +
            (if (currentFolders) " AND (${LibraryFolderScopeQueries.SHOWN_ENTRY})" else "") +
            " AND e.alphaGroup=?"+(if(scope==LibraryBrowseScope.SOURCE_ALL) "" else
                " AND (${LibraryBrowseFilteredCounts.predicate(scope)})")+
            (if (collection == null) "" else " AND (${LibraryCollectionScopeQueries.predicate(collection)})") +
            " ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT 1"
        return db.usePrepared(sql) {
        var next=1
        it.bindText(next++,pin.build.browseId)
        if(platformId!=null) it.bindText(next++,platformId)
        it.bindText(next++,letter)
        LibraryCollectionScopeQueries.bind(it,next,collection)
        if(!it.step()) null else key(it,0).also { _ -> if(it.step()) invalid() }
    }
    }

    private suspend fun items(db: PooledConnection, pin: Pin, platformId: String?,
        scope: LibraryBrowseScope, after: Key?, inclusive: Boolean,
        live: () -> Unit, currentFolders: Boolean = false, exactUnclassified: Boolean = false,
        collection: LibraryCollectionSelector? = null): List<Item> {
        val condition=when {
            after==null -> ""
            after.unknownOrder==0L -> " AND (e.unknownOrder,e.sortKey,e.gameId) ${if(inclusive) ">=" else ">"} (0,?,?)"
            inclusive -> " AND e.unknownOrder=1 AND e.sortKey IS NULL AND e.gameId>=?"
            else -> " AND e.unknownOrder=1 AND e.sortKey IS NULL AND e.gameId>?"
        }
        val sql="SELECT e.gameId,e.originBuildId,e.sourceGenerationId,e.sourceDocumentId,e.platformId,e.classification,"+
            "e.unavailable,e.displayTitle,e.titleOrigin,e.normalizedTitle,e.alphaGroup,e.unknownOrder,e.sortKey," +
            "s.gameId,s.favorite,s.hidden,s.identityLinkRevision,s.favoriteRevision,s.hiddenRevision,s.stateRevision," +
            "i.kind,i.canonicalGameId,i.linkRevision,i.tombstoned,${LibraryAliasAvailability.effective} " +
            (if(platformId==null)
                "FROM library_browse_entry e INDEXED BY index_library_browse_entry_browseId_unknownOrder_sortKey_gameId "
            else
                "FROM library_browse_entry e INDEXED BY index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable ") +
            "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
            (if (currentFolders) FOLDER_JOINS else "") +
            "WHERE e.browseId=?" + (if(platformId==null) "" else " AND e.platformId=?") +
            (if (exactUnclassified) " AND e.platformId IS NULL" else "") +
            (if (currentFolders) " AND (${LibraryFolderScopeQueries.SHOWN_ENTRY})" else "") +
            (if(scope==LibraryBrowseScope.SOURCE_ALL) "" else
                " AND (${LibraryBrowseFilteredCounts.predicate(scope)})") +
            (if (collection == null) "" else " AND (${LibraryCollectionScopeQueries.predicate(collection)})") +
            "$condition ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT ${PAGE_SIZE+1}"
        return db.usePrepared(sql) { statement ->
            statement.bindText(1,pin.build.browseId)
            var next=2
            if(platformId!=null) statement.bindText(next++,platformId)
            // The member predicate precedes the keyset condition in the statement text, so it binds first.
            next=LibraryCollectionScopeQueries.bind(statement,next,collection)
            if(after!=null) {
                if(after.unknownOrder==0L) {
                    statement.bindBlob(next,requireNotNull(after.sortKey)); statement.bindText(next+1,after.gameId)
                } else statement.bindText(next,after.gameId)
            }
            val rows=ArrayList<Item>(PAGE_SIZE+1)
            while(statement.step()) {
                live()
                val entry=item(statement)
                if(platformId!=null && entry.card.platformId!=platformId) invalid()
                rows += entry
            }
            if(rows.zipWithNext().any { (a,b) -> compare(a.key,b.key)>=0 }) invalid()
            rows
        }
    }

    private suspend fun allVisibleCards(db: PooledConnection, pin: Pin, limit: Int, expected: Int,
        live: () -> Unit): List<LibraryBrowseCard> {
        val sql = "SELECT e.gameId,e.originBuildId,e.sourceGenerationId,e.sourceDocumentId,e.platformId," +
            "e.classification,e.unavailable,e.displayTitle,e.titleOrigin,e.normalizedTitle,e.alphaGroup," +
            "e.unknownOrder,e.sortKey,s.gameId,s.favorite,s.hidden,s.identityLinkRevision,s.favoriteRevision," +
            "s.hiddenRevision,s.stateRevision,i.kind,i.canonicalGameId,i.linkRevision,i.tombstoned," +
            "${LibraryAliasAvailability.effective} " +
            "FROM library_browse_entry e " +
            "INDEXED BY index_library_browse_entry_browseId_unknownOrder_sortKey_gameId " +
            "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
            FOLDER_JOINS +
            "WHERE e.browseId=? AND (${LibraryFolderScopeQueries.SHOWN_ENTRY}) " +
            "AND (${LibraryBrowseFilteredCounts.predicate(LibraryBrowseScope.LIBRARY_VISIBLE)}) " +
            "ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT ${limit + 1}"
        return db.usePrepared(sql) { statement ->
            statement.bindText(1, pin.build.browseId)
            val cards = ArrayList<LibraryBrowseCard>(expected.coerceIn(0, limit))
            while (statement.step()) {
                live()
                if (cards.size >= limit) invalid()
                cards += item(statement, verifySortKey = false).card
            }
            cards
        }
    }

    private fun item(row: SQLiteStatement, verifySortKey: Boolean = true): Item {
        fun text(index: Int, max: Int, nullable: Boolean=false): String? {
            if(row.getColumnType(index)==NULL && nullable) return null
            if(row.getColumnType(index)!=TEXT) invalid()
            val value=row.getText(index)
            if(value.toByteArray(Charsets.UTF_8).size>max) invalid()
            return value
        }
        fun number(index: Int): Long {
            if(row.getColumnType(index)!=INTEGER) invalid()
            return row.getLong(index)
        }
        val game=requireNotNull(text(0,36)); val origin=requireNotNull(text(1,36))
        val generation=requireNotNull(text(2,36)); val document=requireNotNull(text(3,4_096))
        val platform=text(4,256,true); val classification=requireNotNull(text(5,64))
        val unavailable=number(6); val display=text(7,4_096,true)
        val titleOrigin=requireNotNull(text(8,32)); val normalized=text(9,8_192,true)
        val alpha=text(10,1,true); val key=key(row,11,game)
        if(key.gameId!=game || unavailable !in 0..1 || classification.isEmpty() || document.isEmpty()) invalid()
        val known=titleOrigin=="source-label" && key.unknownOrder==0L && display!=null && display.isNotEmpty() &&
            normalized!=null && alpha!=null && key.sortKey!=null
        val unknown=titleOrigin=="unknown" && key.unknownOrder==1L && display==null && normalized==null &&
            alpha==null && key.sortKey==null
        if(!known && !unknown) invalid()
        if (verifySortKey) {
            val derived = titles.source(display)
            if (derived.origin != titleOrigin || derived.normalized != normalized ||
                derived.alphaGroup != alpha || derived.unknownOrder != key.unknownOrder ||
                !(derived.sortKey?.contentEquals(key.sortKey ?: byteArrayOf()) ?: (key.sortKey == null))) invalid()
        }
        val kind=requireNotNull(text(20,32)); val canonical=text(21,36,true)
        val identityLink=number(22); val tombstoned=number(23)
        if(identityLink<=0 || tombstoned !in 0..1) invalid()
        val editable=kind=="local_library" && canonical==null && tombstoned==0L
        val stateGame=text(13,36,true)
        val favorite: Boolean?
        val hidden: Boolean?
        val favoriteRevision: Long
        val hiddenRevision: Long
        if(stateGame==null) {
            if((14..19).any { row.getColumnType(it)!=NULL }) invalid()
            favorite=null; hidden=null; favoriteRevision=0; hiddenRevision=0
        } else {
            if(stateGame!=game || !editable) invalid()
            fun choice(index: Int): Boolean? = when(row.getColumnType(index)) {
                NULL -> null
                INTEGER -> when(row.getLong(index)) { 0L -> false; 1L -> true; else -> invalid() }
                else -> invalid()
            }
            favorite=choice(14); hidden=choice(15)
            val stateLink=number(16); favoriteRevision=number(17); hiddenRevision=number(18)
            val stateRevision=number(19)
            if(stateLink!=identityLink || favoriteRevision<0 || hiddenRevision<0 ||
                stateRevision<=0 || favoriteRevision>stateRevision || hiddenRevision>stateRevision) invalid()
        }
        val effectiveUnavailable = number(24)
        if (effectiveUnavailable !in 0..1 || effectiveUnavailable > unavailable) invalid()
        val card=LibraryBrowseCard(uuid(game),uuid(origin),uuid(generation),document,platform,
            classification,effectiveUnavailable==1L,display,titleOrigin,alpha,favorite,hidden,
            favoriteRevision,hiddenRevision,identityLink,editable)
        return Item(card,key)
    }

    private fun key(row: SQLiteStatement, start: Int, knownGame: String?=null): Key {
        if(row.getColumnType(start)!=INTEGER ||
            knownGame==null && row.getColumnType(start+2)!=TEXT) invalid()
        val unknown=row.getLong(start)
        val bytes=when(row.getColumnType(start+1)) {
            NULL -> null
            BLOB -> row.getBlob(start+1).also { if(it.size>16_384) invalid() }
            else -> invalid()
        }
        val game=knownGame ?: row.getText(start+2)
        if(unknown !in 0..1 || (unknown==0L)!=(bytes!=null)) invalid()
        uuid(game)
        return Key(unknown,bytes,game)
    }

    private fun compare(a: Key,b: Key): Int {
        if(a.unknownOrder!=b.unknownOrder) return a.unknownOrder.compareTo(b.unknownOrder)
        if(a.sortKey!=null && b.sortKey!=null) {
            for(index in 0 until minOf(a.sortKey.size,b.sortKey.size)) {
                val difference=(a.sortKey[index].toInt() and 255)-(b.sortKey[index].toInt() and 255)
                if(difference!=0) return difference
            }
            if(a.sortKey.size!=b.sortKey.size) return a.sortKey.size.compareTo(b.sortKey.size)
        }
        return a.gameId.compareTo(b.gameId)
    }

    private fun uuid(value: String): UUID = try { UUID.fromString(value).also { if(it.toString()!=value) invalid() } }
        catch(_: IllegalArgumentException) { invalid() }
    private fun invalid(): Nothing = reject(LibraryBrowseRead.InvalidView)
    private fun reject(result: LibraryBrowseRead): Nothing = throw Rejected(result)

    companion object {
        internal const val PAGE_SIZE=48
        private const val MAX_ALL_VISIBLE = 100_000
        private const val FOLDER_JOINS = "LEFT JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
            "LEFT JOIN library_root r ON r.rootId=g.rootId "
        private const val INTEGER=1
        private const val TEXT=3
        private const val BLOB=4
        private const val NULL=5
        /** The shown list's games from a removed folder; one text for the old whole read and the bounded one (192). */
        private const val UUID_BYTES=36L

        /**
         * The executed form of one exact out-of-view [predicate] (192 C1): unchanged, capped by its own LIMIT ?, and
         * each id's type, byte length and at most its first 36 characters returned instead of the stored value.
         */
        internal fun boundedIdsSql(predicate: String) = "WITH ids(id) AS ($predicate LIMIT ?) " +
            "SELECT typeof(id),length(CAST(id AS BLOB)),substr(id,1,36) FROM ids"

        /**
         * The excluded games, less any a verified copy would have kept shown. In 1.33.0.0 no copy shown once stands in
         * for an excluded game (baseline 622 off, Doug, 2026-11-25), so nothing is taken back out of [predicate] and no
         * per-game lookup runs at all. (The lookup it replaced once scanned every build's entries per excluded game on
         * the Odin, INV-608.)
         */
        internal fun withoutAvailableCopy(predicate: String) = predicate

        internal const val REMOVED_GAMES="SELECT e.gameId FROM library_browse_head h JOIN library_browse_entry e " +
            "ON e.browseId=h.browseId JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
            "JOIN library_root r ON r.rootId=g.rootId WHERE r.availability='${LibraryFolderScopeQueries.REMOVED}'"

        /**
         * [REMOVED_GAMES]'s exact membership for the bounded read only (193 C1, F4: the planner scanned every entry
         * first): the head is read first, its entries are reached only through their browse index, then each entry's
         * generation and folder by key. CROSS JOIN fixes that order and INDEXED BY requires the index, so a missing
         * index refuses preparation instead of scanning; the old whole read keeps [REMOVED_GAMES] unchanged.
         */
        internal const val BOUNDED_REMOVED_GAMES="SELECT e.gameId FROM library_browse_head h " +
            "CROSS JOIN library_browse_entry e " +
            "INDEXED BY index_library_browse_entry_browseId_unknownOrder_sortKey_gameId " +
            "CROSS JOIN scan_generation g CROSS JOIN library_root r " +
            "WHERE e.browseId=h.browseId AND g.generationId=e.sourceGenerationId AND r.rootId=g.rootId " +
            "AND r.availability='${LibraryFolderScopeQueries.REMOVED}'"
        suspend fun forStore(store: DurableStore, localeTag: String) =
            LibraryBrowseReader(store,store.snapshot().generation,LibraryBrowseTitles(localeTag),{})
        internal suspend fun forTesting(store: DurableStore, localeTag: String, beforeRead: suspend () -> Unit) =
            LibraryBrowseReader(store,store.snapshot().generation,LibraryBrowseTitles(localeTag),beforeRead)
    }

    /**
     * The shown list's games the user has taken out of view: from a folder they removed (Doug, 2026-09-27: "Hide them at
     * once"; INV-181) or from a subfolder they unticked (Doug, 2026-09-28: "They should hide and you shouild not see them";
     * INV-267). They are left out wherever the library is shown, at once and without a scan; the published list itself,
     * and the games' favourites and history, are unchanged, so adding the folder back or ticking it again restores them.
     */
    internal suspend fun outOfViewGames(): Set<String> = store.assetTransaction {
        checkNotNull(LibraryAliasEpoch.current(this)) { "Alias proof clock unavailable" }
        LibraryPendingSources1202.outOfView(this)
    }

    /** The store stamp a search read is fenced to (baseline 125); read only, from this reader's own store. */
    internal suspend fun genreStamp(): UserGenreStamp = UserGenreSearch.stamp(store)

    internal suspend fun genreAuthority(): LibraryGenreAuthority? = LibraryUserGenreAuthority.read(store)

    /** One page's user genres at [stamp] (baseline 125), in one bounded read of this reader's own store. */
    internal suspend fun userGenres(stamp: UserGenreStamp, lookups: Collection<UserGenreLookup>): UserGenreBatch =
        UserGenreSearch.batch(store, stamp, lookups)

    /** The shared stamp and effective authority from one transaction (436); null when the authority is refused. */
    internal suspend fun effectiveGenreStamp(): EffectiveGenreStamp? = EffectiveGenreSearch.stamp(store)

    /** The effective authority alone, read only (436); null never means unchanged. */
    internal suspend fun effectiveGenreAuthority(): LibraryEffectiveGenreAuthority? =
        LibraryEffectiveGenreAuthorities.read(store)

    /** One page's effective genres at [stamp] (436), in one bounded read of this reader's own store. */
    internal suspend fun effectiveGenres(stamp: EffectiveGenreStamp, lookups: Collection<UserGenreLookup>,
        offline: Map<UUID, GenreProvenance.SourceGenres> = emptyMap()): EffectiveGenreBatch =
        EffectiveGenreSearch.batch(store, stamp, lookups, offline)
}
