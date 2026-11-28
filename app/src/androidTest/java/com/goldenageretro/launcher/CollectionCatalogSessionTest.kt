/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.CollectionAction
import com.goldenageretro.persistence.CollectionCommand
import com.goldenageretro.persistence.CollectionListCursor
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.CollectionOneRead
import com.goldenageretro.persistence.CollectionOutcome
import com.goldenageretro.persistence.CollectionReadStamp
import com.goldenageretro.persistence.CollectionWrite
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCollectionScopeProof
import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryCollectionView
import com.goldenageretro.persistence.LibraryCollections
import com.goldenageretro.persistence.LibraryGenreEdit
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The read-only collection catalog session (baseline 290; INV-09/89–96/117/118/128/370), driven on the actual Android
 * Main thread. "Actual public store" cases open the session through its production adapter over the public
 * LibraryCollections and LibrarySearchInput of a real fictional GenreEditorFixture store, and write collections only
 * through public LibraryCollections.execute. "Controlled adapter" cases replace the narrow access interface solely to
 * place suspensions, cursors and malformed pages exactly; they qualify session ownership rules, never store reads.
 * Expected UUIDs, orders and counts are planned by each case before it reads.
 */
@RunWith(AndroidJUnit4::class)
class CollectionCatalogSessionTest {
    private lateinit var fixture: GenreEditorFixture
    private lateinit var collections: LibraryCollections
    private lateinit var scope: CoroutineScope
    private val sessions = mutableListOf<CollectionCatalogSession>()

    @Before fun prepare() = runBlocking {
        fixture = GenreEditorFixture(1)
        collections = LibraryCollections.open(fixture.context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    }

    @After fun release() {
        runBlocking { onMain { sessions.forEach { it.close() } } }
        if (::scope.isInitialized) scope.cancel()
        if (::fixture.isInitialized) fixture.close()
    }

    private suspend fun <T> onMain(block: suspend () -> T): T = withContext(Dispatchers.Main) { block() }

    private suspend fun actual(): CollectionCatalogSession =
        CollectionCatalogSession.open(fixture.context, scope).also { sessions += it }

    private fun controlled(access: CollectionCatalogAccess): CollectionCatalogSession =
        CollectionCatalogSession.forTesting(scope, access).also { sessions += it }

    private suspend fun ready(session: CollectionCatalogSession,
        replacing: CollectionCatalogState? = null): CollectionCatalogState.Ready = withTimeout(20_000) {
        session.state.first { it is CollectionCatalogState.Ready && it !== replacing } as CollectionCatalogState.Ready
    }

    private suspend fun unavailable(session: CollectionCatalogSession): CollectionCatalogState.Unavailable =
        withTimeout(20_000) {
            session.state.first { it is CollectionCatalogState.Unavailable } as CollectionCatalogState.Unavailable
        }

    private suspend fun write(id: UUID, action: CollectionAction, revision: Long, name: String? = null,
        position: Long? = null, active: Boolean? = null): CollectionWrite.Durable {
        val identity = fixture.identity()
        val result = collections.execute(CollectionCommand(identity.generation, identity.epoch, UUID.randomUUID(),
            id, action, revision, 7_000, name = name, position = position, active = active))
        assertTrue("actual public write: $result", result is CollectionWrite.Durable)
        return result as CollectionWrite.Durable
    }

    private suspend fun create(name: String, position: Long): UUID =
        UUID.randomUUID().also { write(it, CollectionAction.CREATE, 0, name = name, position = position) }

    private suspend fun stored(id: UUID): LibraryCollectionView = (collections.get(id) as CollectionOneRead.Ready).view

    private suspend fun deactivate(id: UUID) =
        write(id, CollectionAction.ACTIVE, stored(id).activeRevision, active = false)

    private suspend fun rename(id: UUID, name: String) =
        write(id, CollectionAction.NAME, stored(id).draftRevision, name = name)

    private fun ids(ready: CollectionCatalogState.Ready) = ready.items.map { it.collectionId }

    private fun chosen(id: UUID, ready: CollectionCatalogState.Ready) = CollectionCatalogChoice.Chosen(
        PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, null, LibraryCollectionSelector(id)), ready.stamp)

    private fun refused(reason: CollectionChooseRefusal) = CollectionCatalogChoice.Refused(reason)

    // Actual public store.

    /**
     * The opened session holds the constructor's Loading with no previous rows; only an explicit refresh produces a
     * verified read. This shows the opening convention, not the absence of a read over time.
     */
    @Test fun openingIsInertUntilAnExplicitRefreshAndAnEmptyCatalogIsAVerifiedReady() = runBlocking {
        val session = actual()
        assertEquals(CollectionCatalogState.Loading(), session.state.value)
        onMain { session.refresh() }
        val empty = ready(session)
        assertTrue("an empty catalog is a verified Ready, not a failure", empty.items.isEmpty())
        assertNull(empty.next)
        assertEquals(fixture.identity().generation, empty.stamp.generation)
    }

    @Test fun moreThanOnePageOfCollectionsPagesIntoOneBoundedCatalog() = runBlocking {
        val planned = (0 until 60).map { create("Shelf %02d".format(it), it.toLong()) }
        val session = actual()
        onMain { session.refresh() }
        val first = ready(session)
        assertEquals(planned.take(48), ids(first))
        assertTrue(first.next != null && !first.includeInactive)
        onMain { session.next(first) }
        val whole = ready(session, first)
        assertNotSame(first, whole)
        assertEquals(planned, ids(whole))
        assertNull(whole.next)
        assertEquals(first.stamp, whole.stamp)
        assertTrue(whole.items.all { it.stamp == whole.stamp })
        assertEquals("the continued page retired its predecessor", refused(CollectionChooseRefusal.CHANGED),
            onMain { session.choose(first, planned[0]) })
        assertEquals(chosen(planned[59], whole), onMain { session.choose(whole, planned[59]) })
    }

    @Test fun activeAndInactiveListsAreExact() = runBlocking {
        val kept = create("Kept", 0)
        val archived = create("Archived", 1)
        val later = create("Later", 2)
        deactivate(archived)
        val session = actual()
        onMain { session.refresh() }
        val active = ready(session)
        assertEquals(listOf(kept, later), ids(active))
        assertTrue(!active.includeInactive && active.items.all { it.active })
        onMain { session.refresh(includeInactive = true) }
        val all = ready(session, active)
        assertEquals(listOf(kept, archived, later), ids(all))
        assertTrue(all.includeInactive)
        assertEquals(listOf(true, false, true), all.items.map { it.active })
    }

    @Test fun sameNamedCollectionsKeepDistinctCanonicalChoices() = runBlocking {
        val first = create("Shared name", 0)
        val second = create("Shared name", 1)
        val session = actual()
        onMain { session.refresh() }
        val catalog = ready(session)
        assertEquals(listOf(first, second), ids(catalog))
        assertEquals(listOf("Shared name", "Shared name"), catalog.items.map { it.name })
        assertEquals(chosen(first, catalog), onMain { session.choose(catalog, first) })
        assertEquals(chosen(second, catalog), onMain { session.choose(catalog, second) })
    }

    @Test fun anExplicitChooseReturnsOnlyTheVisibleScopedViewAndChangesNothing() = runBlocking {
        val id = create("Weekend", 0)
        val session = actual()
        onMain { session.refresh() }
        val catalog = ready(session)
        val before = stored(id)
        assertEquals(chosen(id, catalog), onMain { session.choose(catalog, id) })
        assertSame("choosing publishes nothing", catalog, session.state.value)
        assertEquals("choosing writes nothing", before, stored(id))
        assertEquals("the issued catalog can be chosen from again", chosen(id, catalog),
            onMain { session.choose(catalog, id) })
    }

    @Test fun missingInactiveAndChangedRowsAreRefusedNotSubstituted() = runBlocking {
        val active = create("Shared name", 0)
        val archived = create("Shared name", 1)
        deactivate(archived)
        val session = actual()
        onMain { session.refresh(includeInactive = true) }
        val catalog = ready(session)
        assertEquals(refused(CollectionChooseRefusal.NOT_FOUND), onMain { session.choose(catalog, UUID.randomUUID()) })
        assertEquals(refused(CollectionChooseRefusal.INACTIVE), onMain { session.choose(catalog, archived) })
        // The displayed active row is deactivated after it was read: refused, and its same-named sibling is not used.
        deactivate(active)
        assertEquals(refused(CollectionChooseRefusal.CHANGED), onMain { session.choose(catalog, active) })
        assertSame(catalog, session.state.value)
    }

    @Test fun aSameCountMetadataChangeIssuesANewReadyAndRetiresTheOld() = runBlocking {
        val first = create("Couch", 0)
        val second = create("Racing", 1)
        val session = actual()
        onMain { session.refresh() }
        val old = ready(session)
        rename(second, "Racing nights")
        onMain { session.refresh() }
        val replaced = ready(session, old)
        assertNotSame(old, replaced)
        assertEquals("same count", listOf(first, second), ids(replaced))
        assertEquals(listOf("Couch", "Racing nights"), replaced.items.map { it.name })
        assertEquals(refused(CollectionChooseRefusal.CHANGED), onMain { session.choose(old, first) })
        assertEquals(chosen(second, replaced), onMain { session.choose(replaced, second) })
    }

    /** A real public genre edit of the fixture's game moves the ordinary store revision, not the collections clock. */
    @Test fun anUnrelatedStoreRevisionDoesNotRejectAChoice() = runBlocking {
        val id = create("Steady", 0)
        val session = actual()
        onMain { session.refresh() }
        val catalog = ready(session)
        val row = catalog.items.single()
        val genres = fixture.editor()
        try {
            assertEquals(LibraryGenreEdit.Accepted, genres.edit(emptyList()))
            val kept = withTimeout(20_000) {
                genres.state.first { it.status == LibraryGenreStatus.KEPT && it.durableKnown }
            }
            assertEquals(emptyList<String>(), kept.desired)
            assertEquals(emptyList<String>(), kept.durable)
        } finally {
            genres.close()
        }
        val now = stored(id)
        assertTrue("the ordinary store revision moved", now.stamp.storeRevision > row.stamp.storeRevision)
        assertEquals("the collections clock did not", row.stamp.collectionsRevision, now.stamp.collectionsRevision)
        assertEquals(chosen(id, catalog), onMain { session.choose(catalog, id) })
    }

    @Test fun aPopulatedCollectionIsChosenWithItsExactCanonicalScopedProof() = runBlocking {
        val id = create("Populated", 0)
        val game = fixture.games[0]
        val identity = fixture.identity()
        val added = collections.execute(CollectionCommand(identity.generation, identity.epoch, UUID.randomUUID(), id,
            CollectionAction.MEMBER, 0, 7_000, gameId = game.gameId,
            identityLinkRevision = game.identityLinkRevision, present = true))
        assertTrue("actual public member write: $added", added is CollectionWrite.Durable)
        assertEquals(CollectionOutcome.APPLIED, (added as CollectionWrite.Durable).outcome)
        val session = actual()
        onMain { session.refresh() }
        val catalog = ready(session)
        val row = catalog.items.single()
        assertEquals(id, row.collectionId)
        assertEquals(1L, row.memberCount)
        val before = stored(id)
        val selector = LibraryCollectionSelector(id)
        assertEquals(chosen(id, catalog), onMain { session.choose(catalog, id) })
        // Independently, the public scoped read counts the one member under exactly this collection's proof.
        val scoped = LibrarySearchInput.platforms(fixture.context, LibraryBrowseScope.LIBRARY_VISIBLE, null,
            selector) as LibraryPlatformRead.Ready
        val proof = LibraryCollectionScopeProof(row.stamp.generation, row.stamp.epoch, id,
            row.stamp.collectionsRevision, row.revision)
        assertEquals(1L, scoped.summary.visibleCount)
        assertEquals(proof, scoped.collection)
        assertEquals(proof, scoped.summary.collection)
        assertEquals("choosing changed no row or revision", before, stored(id))
        assertSame(catalog, session.state.value)
    }

    // Hybrid: actual public reads, one altered platform proof.

    @Test fun aPlatformProofForAnotherCollectionRevisionIsRefused() = runBlocking {
        val id = create("Proof", 0)
        val session = controlled(CatalogTestAccess(
            list = { inactive, after -> collections.list(inactive, after) },
            one = { collections.get(it) },
            platforms = { selector ->
                val real = LibrarySearchInput.platforms(fixture.context, LibraryBrowseScope.LIBRARY_VISIBLE, null,
                    selector) as LibraryPlatformRead.Ready
                val altered = requireNotNull(real.collection).let {
                    it.copy(collectionRevision = it.collectionRevision + 1)
                }
                real.copy(summary = real.summary.copy(collection = altered), collection = altered)
            }))
        onMain { session.refresh() }
        val catalog = ready(session)
        assertEquals(refused(CollectionChooseRefusal.CHANGED), onMain { session.choose(catalog, id) })
    }

    // Controlled adapter: exact pages and suspensions; session ownership only, not store qualification.

    @Test fun aMismatchedCursorOrChangedSourceRefusesAndKeepsOnlyPresentation() = runBlocking {
        val stamp = catalogTestStamp()
        val first = catalogTestRows(stamp, 0 until 48)
        val wrongCursor = CollectionListRead.Ready(stamp, first,
            CollectionListCursor(catalogTestStamp(), false, 47, first.last().collectionId))
        val malformed = controlled(CatalogTestAccess(list = { _, _ -> wrongCursor }))
        onMain { malformed.refresh() }
        assertEquals(CollectionCatalogState.Unavailable(CollectionCatalogRefusal.UNREADABLE, null), unavailable(malformed))
        // A continuation whose source snapshot moved is CHANGED; the old rows stay only as presentation.
        val moved = controlled(CatalogTestAccess(list = { _, after ->
            if (after == null) catalogTestPage(stamp, 0 until 48, more = true)
            else catalogTestPage(catalogTestStamp(), 48 until 50, more = false)
        }))
        onMain { moved.refresh() }
        val shown = ready(moved)
        onMain { moved.next(shown) }
        val refusal = unavailable(moved)
        assertEquals(CollectionCatalogRefusal.CHANGED, refusal.reason)
        assertSame(shown, refusal.previous)
        assertEquals(refused(CollectionChooseRefusal.CHANGED), onMain { moved.choose(shown, shown.items[0].collectionId) })
        onMain { moved.next(shown) }
        assertSame("a retired Ready cannot continue", refusal, moved.state.value)
    }

    @Test fun duplicateNoProgressAndOverCapacityPagesAreRefused() = runBlocking {
        val stamp = catalogTestStamp()
        val rows = catalogTestRows(stamp, 0 until 3)
        val duplicate = controlled(CatalogTestAccess(list = { _, _ ->
            CollectionListRead.Ready(stamp, rows + rows[0].copy(position = 9), null)
        }))
        onMain { duplicate.refresh() }
        assertEquals(CollectionCatalogRefusal.UNREADABLE, unavailable(duplicate).reason)
        // An empty continuation page that still names a cursor makes no progress.
        val stalled = controlled(CatalogTestAccess(list = { _, after ->
            if (after == null) catalogTestPage(stamp, 0 until 48, more = true)
            else CollectionListRead.Ready(stamp, emptyList(), after)
        }))
        onMain { stalled.refresh() }
        val head = ready(stalled)
        onMain { stalled.next(head) }
        assertEquals(CollectionCatalogRefusal.UNREADABLE, unavailable(stalled).reason)
        // Six full pages would exceed the 256 retained rows: the sixth is refused CAPACITY.
        val large = controlled(CatalogTestAccess(list = { _, after ->
            val page = if (after == null) 0 else (after.afterPosition / 48 + 1).toInt()
            catalogTestPage(stamp, page * 48 until page * 48 + 48, more = true)
        }))
        onMain { large.refresh() }
        var current = ready(large)
        repeat(4) {
            onMain { large.next(current) }
            current = ready(large, current)
        }
        assertEquals(240, current.items.size)
        onMain { large.next(current) }
        val over = unavailable(large)
        assertEquals(CollectionCatalogRefusal.CAPACITY, over.reason)
        assertSame(current, over.previous)
    }

    @Test fun aReplacedRefreshCannotPublishItsLateResult() = runBlocking {
        val stamp = catalogTestStamp()
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val session = controlled(CatalogTestAccess(list = { _, _ ->
            if (calls.incrementAndGet() == 1) {
                // A slow first read that finishes after it was replaced.
                withContext(NonCancellable) { entered.complete(Unit); gate.await() }
                returned.complete(Unit)
                catalogTestPage(stamp, 0 until 1, more = false)
            } else catalogTestPage(stamp, 10 until 12, more = false)
        }))
        onMain { session.refresh() }
        withTimeout(20_000) { entered.await() }
        // The session's own retained job for the first read, captured before it is replaced (test-only reflection).
        val first = onMain { catalogTestJob(session) }
        onMain { session.refresh() }
        val replacement = ready(session)
        assertEquals(listOf(10L, 11L), replacement.items.map { it.position })
        gate.complete(Unit)
        withTimeout(20_000) { returned.await() }
        withTimeout(20_000) { first.join() }
        assertTrue("the replaced read was cancelled", first.isCancelled)
        assertSame("the late first result never published", replacement, session.state.value)
        assertEquals("exactly the replaced and replacing reads ran", 2, calls.get())
    }

    @Test fun closeCancelsOnlyTheOwnedReadAndRetiresAuthority() = runBlocking {
        val stamp = catalogTestStamp()
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val reads = AtomicInteger()
        val blocking = AtomicBoolean(false)
        val session = controlled(CatalogTestAccess(list = { _, _ ->
            reads.incrementAndGet()
            if (!blocking.get()) catalogTestPage(stamp, 0 until 2, more = false)
            else try {
                entered.complete(Unit)
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }))
        onMain { session.refresh() }
        val issued = ready(session)
        blocking.set(true)
        onMain { session.refresh() }
        withTimeout(20_000) { entered.await() }
        val sibling = scope.launch { awaitCancellation() }
        onMain { session.close() }
        withTimeout(20_000) { cancelled.await() }
        assertEquals(CollectionCatalogState.Unavailable(CollectionCatalogRefusal.CLOSED, issued), session.state.value)
        assertTrue("the caller's scope is not cancelled", scope.isActive && sibling.isActive)
        sibling.cancel()
        assertEquals(refused(CollectionChooseRefusal.CLOSED),
            onMain { session.choose(issued, issued.items[0].collectionId) })
        onMain { session.refresh(); session.next(issued) }
        assertEquals("closed sessions start no reads", 2, reads.get())
        assertEquals(CollectionCatalogRefusal.CLOSED, (session.state.value as CollectionCatalogState.Unavailable).reason)
    }

    @Test fun aChoiceRetiredWhileItsReadIsSuspendedIsRefused() = runBlocking {
        val stamp = catalogTestStamp()
        val row = catalogTestRows(stamp, 0 until 1).single()
        for (retire in listOf("refresh", "close")) {
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val session = controlled(CatalogTestAccess(
                list = { _, _ -> CollectionListRead.Ready(stamp, listOf(row), null) },
                one = { entered.complete(Unit); gate.await(); CollectionOneRead.Ready(row) }))
            onMain { session.refresh() }
            val catalog = ready(session)
            val choice = scope.async { session.choose(catalog, row.collectionId) }
            withTimeout(20_000) { entered.await() }
            onMain { if (retire == "refresh") session.refresh() else session.close() }
            gate.complete(Unit)
            val expected = if (retire == "refresh") CollectionChooseRefusal.CHANGED else CollectionChooseRefusal.CLOSED
            assertEquals(retire, refused(expected), withTimeout(20_000) { choice.await() })
        }
    }

    @Test fun callsOffTheMainThreadAreRejected() = runBlocking {
        val session = controlled(CatalogTestAccess())
        val off = withContext(Dispatchers.Default) { runCatching { session.refresh() }.exceptionOrNull() }
        assertTrue("$off", off is IllegalStateException)
        assertEquals(CollectionCatalogState.Loading(), session.state.value)
    }
}

/** Controlled access for session-ownership cases only; unset reads fail loudly rather than inventing data. */
private class CatalogTestAccess(
    private val list: suspend (Boolean, CollectionListCursor?) -> CollectionListRead = { _, _ -> error("no list") },
    private val one: suspend (UUID) -> CollectionOneRead = { error("no one") },
    private val platforms: suspend (LibraryCollectionSelector) -> LibraryPlatformRead = { error("no platforms") },
) : CollectionCatalogAccess {
    override suspend fun list(includeInactive: Boolean, after: CollectionListCursor?) = list.invoke(includeInactive, after)
    override suspend fun one(id: UUID) = one.invoke(id)
    override suspend fun platforms(selector: LibraryCollectionSelector) = platforms.invoke(selector)
}

private fun catalogTestStamp() = CollectionReadStamp(UUID.randomUUID(), 1, 1, 1)

/** Test-only reflection of the session's existing private read job; call on Main, where the session owns it. */
private fun catalogTestJob(session: CollectionCatalogSession): Job {
    val field = CollectionCatalogSession::class.java.getDeclaredField("job")
    field.isAccessible = true
    return requireNotNull(field.get(session) as Job?) { "the session has an owned read in flight" }
}

/** Active rows at [positions], with ascending canonical UUIDs so position order is also key order. */
private fun catalogTestRows(stamp: CollectionReadStamp, positions: IntRange): List<LibraryCollectionView> =
    positions.map { position ->
        LibraryCollectionView(stamp, UUID.fromString("00000000-0000-4000-8000-%012d".format(position)),
            "Row $position", "Row $position", 1, 1, 1, position.toLong(), 1, true, 1, 1_000, 0)
    }

/** One well-formed page of [positions]; [more] names the cursor after its last row. */
private fun catalogTestPage(stamp: CollectionReadStamp, positions: IntRange, more: Boolean): CollectionListRead.Ready {
    val rows = catalogTestRows(stamp, positions)
    val last = rows.last()
    return CollectionListRead.Ready(stamp, rows,
        if (more) CollectionListCursor(stamp, false, last.position, last.collectionId) else null)
}
