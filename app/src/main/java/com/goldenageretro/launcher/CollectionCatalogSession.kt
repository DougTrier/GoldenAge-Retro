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
import android.os.Looper
import com.goldenageretro.persistence.CollectionListCursor
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.CollectionOneRead
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryCollectionView
import com.goldenageretro.persistence.LibraryCollections
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibraryPlatformRefusal
import com.goldenageretro.persistence.LibrarySearchInput
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Read-only, Main-confined catalog of the user's collections (baseline 290; INV-09/89–96/117/118/128/370). Opening
 * only acquires the shared public facade; every read is an explicit [refresh] or [next], run as a job this session
 * owns inside the caller's scope with the read itself on IO. Each successful source page publishes a freshly issued
 * [CollectionCatalogState.Ready]; only the currently issued instance can be continued or chosen from. Starting a
 * read, a refusal and [close] retire it synchronously, so an old, late, foreign or replaced result can neither
 * publish nor choose. [choose] revalidates the exact row and its scoped platform proof and returns only a visible
 * Library view; it never navigates, launches, grants access or writes. Closing cancels only this session's read job,
 * never the caller's scope, the shared store or any admitted editor write.
 */
internal class CollectionCatalogSession private constructor(private val scope: CoroutineScope,
    private val access: CollectionCatalogAccess, private val io: CoroutineDispatcher) {
    private val value = MutableStateFlow<CollectionCatalogState>(CollectionCatalogState.Loading())
    val state: StateFlow<CollectionCatalogState> = value.asStateFlow()

    /** The only Ready that may be continued or chosen from; null while reading, refused or closed. */
    private var issued: CollectionCatalogState.Ready? = null
    /** Identifies the current owned read; any newer read, refusal or close makes an older one unpublishable. */
    private var request = 0L
    private var job: Job? = null
    private var closed = false

    /** Reads the first page again from a fresh source snapshot; the previous rows stay only as presentation. */
    fun refresh(includeInactive: Boolean = false) {
        confined()
        if (closed) return
        read(presented()) { access.list(includeInactive, null).let { page(it, includeInactive, null) } }
    }

    /** Appends the source page after [expected]'s cursor; ignored unless [expected] is the issued instance. */
    fun next(expected: CollectionCatalogState.Ready) {
        confined()
        val cursor = expected.next
        if (closed || expected !== issued || cursor == null) return
        read(expected) { access.list(expected.includeInactive, cursor).let { page(it, expected.includeInactive, expected) } }
    }

    /**
     * Revalidates row [collectionId] of the issued [expected] against the current collection and its scoped platform
     * proof, returning only the visible Library view for that exact canonical UUID. A display name never identifies
     * it, and no other collection is substituted.
     */
    suspend fun choose(expected: CollectionCatalogState.Ready, collectionId: UUID): CollectionCatalogChoice {
        confined()
        current(expected)?.let { return refused(it) }
        val row = expected.items.firstOrNull { it.collectionId == collectionId }
            ?: return refused(CollectionChooseRefusal.NOT_FOUND)
        if (!row.active) return refused(CollectionChooseRefusal.INACTIVE)
        val now = when (val read = reading { access.one(collectionId) } ?: return refused(
            current(expected) ?: CollectionChooseRefusal.UNAVAILABLE)) {
            CollectionOneRead.NotFound -> return refused(current(expected) ?: CollectionChooseRefusal.NOT_FOUND)
            CollectionOneRead.Unknown -> return refused(current(expected) ?: CollectionChooseRefusal.UNAVAILABLE)
            is CollectionOneRead.Ready -> read.view
        }
        current(expected)?.let { return refused(it) }
        if (!sameRow(row, now)) return refused(CollectionChooseRefusal.CHANGED)
        if (!now.active) return refused(CollectionChooseRefusal.INACTIVE)
        val selector = LibraryCollectionSelector(collectionId)
        val proof = reading { access.platforms(selector) }
        current(expected)?.let { return refused(it) }
        return when (proof) {
            null -> refused(CollectionChooseRefusal.UNAVAILABLE)
            is LibraryPlatformRead.Refused -> refused(if (proof.reason == LibraryPlatformRefusal.CHANGED)
                CollectionChooseRefusal.CHANGED else CollectionChooseRefusal.UNAVAILABLE)
            is LibraryPlatformRead.Ready -> if (proves(proof, now)) CollectionCatalogChoice.Chosen(
                PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, null, selector), expected.stamp)
                else refused(CollectionChooseRefusal.CHANGED)
        }
    }

    /** Cancels only this session's read job and retires every issued Ready; the caller's scope keeps running. */
    fun close() {
        confined()
        if (closed) return
        closed = true
        retire()
        value.value = CollectionCatalogState.Unavailable(CollectionCatalogRefusal.CLOSED, presented())
    }

    /** One owned read: the old authority is retired before the job can suspend, and only this request may publish. */
    private fun read(previous: CollectionCatalogState.Ready?, source: suspend () -> Page) {
        retire()
        val mine = request
        value.value = CollectionCatalogState.Loading(previous)
        job = scope.launch(Dispatchers.Main.immediate) {
            val result = try {
                withContext(io) { source() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Page.Refused(CollectionCatalogRefusal.UNREADABLE)
            }
            if (closed || mine != request) return@launch
            job = null
            when (result) {
                is Page.Accepted -> {
                    issued = result.ready
                    value.value = result.ready
                }
                is Page.Refused -> value.value = CollectionCatalogState.Unavailable(result.reason, previous)
            }
        }
    }

    /** Synchronously invalidates the issued Ready and any in-flight read of this session. */
    private fun retire() {
        request++
        issued = null
        job?.cancel()
        job = null
    }

    private fun presented(): CollectionCatalogState.Ready? = when (val shown = value.value) {
        is CollectionCatalogState.Ready -> shown
        is CollectionCatalogState.Loading -> shown.previous
        is CollectionCatalogState.Unavailable -> shown.previous
    }

    /** Null while [expected] is still the issued instance of an open session; otherwise why it is not. */
    private fun current(expected: CollectionCatalogState.Ready): CollectionChooseRefusal? = when {
        closed -> CollectionChooseRefusal.CLOSED
        expected !== issued -> CollectionChooseRefusal.CHANGED
        else -> null
    }

    /** A public read on IO; a storage failure is null (unavailable), cancellation stays cancellation. */
    private suspend fun <T> reading(block: suspend () -> T): T? = try {
        withContext(io) { block() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /**
     * The displayed row is still the current collection: same canonical UUID, generation, epoch and collections clock,
     * and the same name, draft, order and activity values and revisions. An unrelated ordinary store revision alone
     * does not reject it.
     */
    private fun sameRow(row: LibraryCollectionView, now: LibraryCollectionView): Boolean =
        now.collectionId == row.collectionId && now.stamp.generation == row.stamp.generation &&
            now.stamp.epoch == row.stamp.epoch && now.stamp.collectionsRevision == row.stamp.collectionsRevision &&
            now.revision == row.revision && now.name == row.name && now.nameRevision == row.nameRevision &&
            now.draftName == row.draftName && now.draftRevision == row.draftRevision &&
            now.position == row.position && now.orderRevision == row.orderRevision &&
            now.active == row.active && now.activeRevision == row.activeRevision

    /** The scoped platform read proves exactly this collection at the revalidated generation, epoch and clocks. */
    private fun proves(proof: LibraryPlatformRead.Ready, now: LibraryCollectionView): Boolean {
        val scoped = proof.collection ?: return false
        return proof.summary.collection == scoped && scoped.collectionId == now.collectionId &&
            scoped.generation == now.stamp.generation && scoped.epoch == now.stamp.epoch &&
            scoped.collectionRevision == now.revision && scoped.collectionsRevision == now.stamp.collectionsRevision
    }

    private fun refused(reason: CollectionChooseRefusal) = CollectionCatalogChoice.Refused(reason)

    private fun confined() = check(Looper.myLooper() == Looper.getMainLooper()) {
        "CollectionCatalogSession is confined to the Main thread"
    }

    /** One validated source page, appended to [prior] when continuing. */
    private sealed interface Page {
        class Accepted(val ready: CollectionCatalogState.Ready) : Page
        class Refused(val reason: CollectionCatalogRefusal) : Page
    }

    companion object {
        const val MAX_RETAINED = 256
        const val MAX_PAGE = 48

        /** Acquires only the shared public collection facade; no read starts until refresh. */
        suspend fun open(context: Context, scope: CoroutineScope): CollectionCatalogSession {
            val app = context.applicationContext
            val collections = withContext(Dispatchers.IO) { LibraryCollections.open(app) }
            return CollectionCatalogSession(scope, PublicCollectionCatalogAccess(app, collections), Dispatchers.IO)
        }

        internal fun forTesting(scope: CoroutineScope, access: CollectionCatalogAccess): CollectionCatalogSession =
            CollectionCatalogSession(scope, access, Dispatchers.IO)

        /**
         * Validates one source page: its own consistent stamp, bounded size, no duplicate or repeated UUID, strict
         * (position, canonical UUID) progress past the cursor, active rows only unless inactive were asked for, and a
         * continuation cursor that names this snapshot, mode and last row. Continuing requires the same snapshot.
         */
        private fun page(read: CollectionListRead, includeInactive: Boolean,
            prior: CollectionCatalogState.Ready?): Page {
            val source = when (read) {
                CollectionListRead.Changed -> return Page.Refused(CollectionCatalogRefusal.CHANGED)
                CollectionListRead.Unknown -> return Page.Refused(CollectionCatalogRefusal.UNREADABLE)
                is CollectionListRead.Ready -> read
            }
            if (prior != null && source.stamp != prior.stamp) return Page.Refused(CollectionCatalogRefusal.CHANGED)
            val earlier = prior?.items.orEmpty()
            val rows = source.items
            val start = prior?.next?.let { key(it.afterPosition, it.afterCollectionId) }
            val malformed = rows.size > MAX_PAGE || prior != null && rows.isEmpty() ||
                rows.any { it.stamp != source.stamp || !includeInactive && !it.active } ||
                start != null && rows.isNotEmpty() && compare(start, key(rows.first())) >= 0 ||
                rows.zipWithNext().any { (a, b) -> compare(key(a), key(b)) >= 0 } ||
                (earlier + rows).map { it.collectionId }.toSet().size != earlier.size + rows.size ||
                !continues(source, includeInactive)
            if (malformed) return Page.Refused(CollectionCatalogRefusal.UNREADABLE)
            if (earlier.size + rows.size > MAX_RETAINED) return Page.Refused(CollectionCatalogRefusal.CAPACITY)
            return Page.Accepted(CollectionCatalogState.Ready(source.stamp, includeInactive, earlier + rows,
                source.next))
        }

        private fun continues(source: CollectionListRead.Ready, includeInactive: Boolean): Boolean {
            val cursor = source.next ?: return true
            val last = source.items.lastOrNull() ?: return false
            return cursor.stamp == source.stamp && cursor.includeInactive == includeInactive &&
                cursor.afterPosition == last.position && cursor.afterCollectionId == last.collectionId
        }

        private fun key(row: LibraryCollectionView) = key(row.position, row.collectionId)
        private fun key(position: Long, id: UUID) = position to id.toString()
        private fun compare(a: Pair<Long, String>, b: Pair<Long, String>): Int =
            if (a.first != b.first) a.first.compareTo(b.first) else a.second.compareTo(b.second)
    }
}

/** The production adapter: the existing public collection facade and the public scoped platform read. */
private class PublicCollectionCatalogAccess(private val context: Context,
    private val collections: LibraryCollections) : CollectionCatalogAccess {
    override suspend fun list(includeInactive: Boolean, after: CollectionListCursor?): CollectionListRead =
        collections.list(includeInactive, after)

    override suspend fun one(id: UUID): CollectionOneRead = collections.get(id)

    override suspend fun platforms(selector: LibraryCollectionSelector): LibraryPlatformRead =
        LibrarySearchInput.platforms(context, LibraryBrowseScope.LIBRARY_VISIBLE, null, selector)
}
