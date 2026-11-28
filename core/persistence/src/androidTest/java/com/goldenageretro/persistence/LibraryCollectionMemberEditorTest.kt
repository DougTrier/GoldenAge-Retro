/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The automatic single-pair MEMBER editor (baseline 289; INV-08/89–96/332/370) opened through the root factory on
 * real disposable stores with published synthetic games: true and retained absence, exact dependent chains on one
 * editor/pair/link, a failed prerequisite that is never written, observer cancellation and close that never cancel
 * admitted work, uncertainty resolved only by an exact retry, newer desired values kept across late completions,
 * strict opening refusals and contradictory refreshes. Expected revisions are planned from the store revision.
 */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionMemberEditorTest {
    @After fun memberEditorResetProbe() {
        TransactionProbe.onStep = { _, _ -> }
        TransactionProbe.onFailure = {}
    }

    /** A store whose library publishes [roots] synthetic games, each a canonical local-library identity. */
    private fun withMemberLibrary(roots: Int = 1,
        test: suspend (DurableStore, List<MemberEditorGame>) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.separateAuthorities = roots > 1
            fixture.roots(roots)
            memberEditorPublish(fixture)
            val cards = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as LibraryBrowseRead.Page).cards
            assertEquals("prerequisite: published games", roots, cards.size)
            test(fixture.store, cards.map { MemberEditorGame(it.gameId, memberEditorLink(fixture.store, it.gameId)) })
        }
    }

    private suspend fun collection(store: DurableStore): UUID {
        val created = LibraryCollectionCreate.forTesting(store, "Members", 0)
        assertTrue("prerequisite: admitted ($created)", created is CollectionCreateAdmission.Accepted)
        val handle = (created as CollectionCreateAdmission.Accepted).handle
        val outcome = handle.await()
        assertTrue("prerequisite: created ($outcome)", outcome is CollectionCreateOutcome.Written &&
            outcome.write is CollectionWrite.Durable)
        return handle.request.collectionId
    }

    private suspend fun open(store: DurableStore, id: UUID, game: MemberEditorGame, link: Long = game.link,
        editorId: UUID = UUID.randomUUID()): LibraryCollectionMemberEditor {
        val opened = LibraryCollectionMemberEditors.forTesting(store, id, game.id, link, editorId)
        assertTrue("prerequisite: opened ($opened)", opened is CollectionMemberEditorOpen.Opened)
        return (opened as CollectionMemberEditorOpen.Opened).editor
    }

    private suspend fun settled(editor: LibraryCollectionMemberEditor): CollectionMemberEditorView =
        withTimeout(30_000) { editor.state.first { it.status != CollectionEditorStatus.PENDING } }

    private suspend fun <T> whileWriterHeld(store: DurableStore, block: suspend () -> T): T {
        store.holdWriterForTesting()
        try { return block() } finally { store.releaseWriterForTesting() }
    }

    /** The editor's current desired, durable, pair revision, status and failure, against the planned values. */
    private fun assertView(editor: LibraryCollectionMemberEditor, desired: Boolean, durable: Boolean, revision: Long,
        status: CollectionEditorStatus, failure: CollectionEditorFailure? = null) {
        val shown = editor.state.value
        assertEquals(listOf(desired, durable, revision, status, failure),
            listOf(shown.desired, shown.durable, shown.pairRevision, shown.status, shown.failure))
    }

    // Absence and automatic edits.

    @Test fun anAbsentPairBecomesPresentThenRetainedAbsenceKeepsItsRevision() = withMemberLibrary { store,
        (game) ->
        val id = collection(store)
        val editorId = UUID.randomUUID()
        val editor = open(store, id, game, editorId = editorId)
        val snapshot = store.snapshot()
        assertEquals(CollectionMemberEditorIdentity(snapshot.generation, snapshot.epoch, id, game.id, game.link,
            editorId), editor.identity)
        assertView(editor, desired = false, durable = false, revision = 0, status = CollectionEditorStatus.KEPT)
        val b = memberEditorMeta(store).revision
        assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(true))
        settled(editor)
        assertView(editor, true, true, b + 1, CollectionEditorStatus.KEPT)
        assertEquals(listOf("$id", "${game.id}", "${game.link}", "1", "${b + 1}"), memberEditorPair(store, id, game.id))
        assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(false))
        settled(editor)
        assertView(editor, false, false, b + 2, CollectionEditorStatus.KEPT)
        assertEquals(listOf("$id", "${game.id}", "${game.link}", "0", "${b + 2}"), memberEditorPair(store, id, game.id))
        // A new editor opens the retained absent pair at its actual positive revision and edits from it.
        val reopened = open(store, id, game)
        assertView(reopened, false, false, b + 2, CollectionEditorStatus.KEPT)
        assertEquals(CollectionEditorEdit.Accepted, reopened.setPresent(true))
        settled(reopened)
        assertView(reopened, true, true, b + 3, CollectionEditorStatus.KEPT)
        assertEquals("1", memberEditorPair(store, id, game.id)!![3])
    }

    @Test fun queuedChangesChainOnThisEditorsExactPair() = withMemberLibrary { store, (game) ->
        val id = collection(store)
        val editor = open(store, id, game)
        val b = memberEditorMeta(store).revision
        whileWriterHeld(store) {
            for (present in listOf(true, false, true)) {
                assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(present))
            }
            assertView(editor, true, false, 0, CollectionEditorStatus.PENDING)
        }
        settled(editor)
        assertView(editor, true, true, b + 3, CollectionEditorStatus.KEPT)
        assertEquals(listOf("1", "${b + 3}"), memberEditorPair(store, id, game.id)!!.subList(3, 5))
        assertEquals(b + 3, memberEditorMeta(store).revision)
    }

    @Test fun aFailedPrerequisiteIsNeverFollowedAndRetryReplaysOnlyItsExactRoot() = withMemberLibrary { store,
        (game) ->
        val id = collection(store)
        val stale = open(store, id, game)
        val other = open(store, id, game)
        val b = memberEditorMeta(store).revision
        assertEquals(CollectionEditorEdit.Accepted, other.setPresent(true))
        settled(other)
        // The stale editor still expects no pair: its first change conflicts and its dependent is never written.
        whileWriterHeld(store) {
            assertEquals(CollectionEditorEdit.Accepted, stale.setPresent(true))
            assertEquals(CollectionEditorEdit.Accepted, stale.setPresent(false))
        }
        settled(stale)
        assertView(stale, false, false, 0, CollectionEditorStatus.FAILED, CollectionEditorFailure.DEPENDENCY)
        assertEquals(listOf("1", "${b + 1}"), memberEditorPair(store, id, game.id)!!.subList(3, 5))
        assertEquals(b + 1, memberEditorMeta(store).revision)
        // Retry replays the exact failed root, which still conflicts; the dependent is not resumed.
        assertEquals(CollectionEditorEdit.Accepted, stale.retry())
        settled(stale)
        assertView(stale, false, false, 0, CollectionEditorStatus.FAILED, CollectionEditorFailure.CONFLICT)
        assertEquals(b + 1, memberEditorMeta(store).revision)
        // A refresh learns the current pair without acknowledging anything; an explicit new change then applies.
        assertEquals(null, stale.refresh())
        assertView(stale, false, true, b + 1, CollectionEditorStatus.FAILED, CollectionEditorFailure.CONFLICT)
        assertEquals(CollectionEditorEdit.Accepted, stale.setPresent(false))
        settled(stale)
        assertView(stale, false, false, b + 2, CollectionEditorStatus.KEPT)
        assertEquals(listOf("0", "${b + 2}"), memberEditorPair(store, id, game.id)!!.subList(3, 5))
    }

    /** Baseline 287's MAUI lesson for membership: no observer or screen owns an admitted write. */
    @Test fun cancellingTheObserverAndClosingNeverCancelAdmittedChanges() = withMemberLibrary { store, (game) ->
        val id = collection(store)
        val editor = open(store, id, game)
        val queue = store.collectionEdits()
        val b = memberEditorMeta(store).revision
        whileWriterHeld(store) {
            coroutineScope {
                val observer = launch(Dispatchers.Default) { editor.state.collect { } }
                assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(true))
                observer.cancelAndJoin()
                editor.close()
                assertEquals(1, queue.activeCount())
            }
        }
        withTimeout(30_000) { while (queue.activeCount() != 0) delay(10) }
        assertEquals(listOf("1", "${b + 1}"), memberEditorPair(store, id, game.id)!!.subList(3, 5))
        assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED), editor.setPresent(false))
        assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED), editor.retry())
        assertEquals(CollectionMemberUnavailable.CLOSED, editor.refresh())
        assertEquals("the closed view is detached", CollectionEditorStatus.PENDING, editor.state.value.status)
    }

    @Test fun aLostReplyStaysUncertainUntilAnExactRetry() = withMemberLibrary { store, (game) ->
        val id = collection(store)
        val editor = open(store, id, game)
        val b = memberEditorMeta(store).revision
        memberEditorFailAt(TransactionStep.AfterCommitBeforeReply, "fixture lost member reply")
        assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(true))
        settled(editor)
        memberEditorResetProbe()
        assertView(editor, true, false, 0, CollectionEditorStatus.FAILED, CollectionEditorFailure.UNKNOWN)
        // The store committed. Reading it advances the durable base but never acknowledges the uncertain intent.
        assertEquals(null, editor.refresh())
        assertView(editor, true, true, b + 1, CollectionEditorStatus.FAILED, CollectionEditorFailure.UNKNOWN)
        // The exact retry is answered from the original receipt without a second write.
        assertEquals(CollectionEditorEdit.Accepted, editor.retry())
        settled(editor)
        assertView(editor, true, true, b + 1, CollectionEditorStatus.KEPT)
        assertEquals(b + 1, memberEditorMeta(store).revision)
        assertEquals(listOf("1", "${b + 1}"), memberEditorPair(store, id, game.id)!!.subList(3, 5))
    }

    /**
     * The collector starts undispatched before any edit, so it has recorded the initial view; the writer is released
     * only after it has observed the newer pending desired value, and it is cancelled only after it has observed the
     * final settled revision. Conflation may skip intermediate views; none it does see may lose the newer value.
     */
    @Test fun anEarlierCompletionNeverReplacesTheNewerDesiredValue() = withMemberLibrary { store, (game) ->
        val id = collection(store)
        val editor = open(store, id, game)
        val b = memberEditorMeta(store).revision
        val seen = mutableListOf<CollectionMemberEditorView>()
        var newer = Long.MAX_VALUE
        coroutineScope {
            val pendingSeen = CompletableDeferred<Unit>()
            val finalSeen = CompletableDeferred<Unit>()
            val recorder = launch(start = CoroutineStart.UNDISPATCHED) {
                editor.state.collect { shown ->
                    synchronized(seen) { seen += shown }
                    if (shown.publication >= newer && shown.status == CollectionEditorStatus.PENDING) {
                        pendingSeen.complete(Unit)
                    }
                    if (shown.status == CollectionEditorStatus.KEPT && shown.pairRevision == b + 2) {
                        finalSeen.complete(Unit)
                    }
                }
            }
            assertEquals("the initial view is recorded before any edit", 1, synchronized(seen) { seen.size })
            whileWriterHeld(store) {
                assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(true))
                assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(false))
                newer = editor.state.value.publication
                withTimeout(30_000) { pendingSeen.await() }
            }
            withTimeout(30_000) { finalSeen.await() }
            recorder.cancelAndJoin()
        }
        assertView(editor, false, false, b + 2, CollectionEditorStatus.KEPT)
        val recorded = synchronized(seen) { seen.toList() }
        val afterNewer = recorded.filter { it.publication >= newer }
        assertTrue("the newer pending and the final views were observed: $recorded", afterNewer.size >= 2)
        assertTrue("every view since the newer change keeps it: $recorded", afterNewer.all { !it.desired })
        assertTrue("publications only increase",
            recorded.zipWithNext().all { (a, z) -> z.publication > a.publication })
        assertEquals(listOf("0", "${b + 2}"), memberEditorPair(store, id, game.id)!!.subList(3, 5))
    }

    /**
     * Publication headroom of this editor (its own counter): starting four short of Long.MAX_VALUE, two admitted
     * changes reserve their callbacks' publications, so a third is refused REVISION_EXHAUSTED without any change,
     * and both real writes still land, their callbacks publishing exactly up to Long.MAX_VALUE.
     */
    @Test fun publicationHeadroomReservesAdmittedCallbacksAndRefusesTheNextChange() = withMemberLibrary { store,
        (game) ->
        val id = collection(store)
        val editor = open(store, id, game)
        memberEditorSetPublication(editor, Long.MAX_VALUE - 4)
        val b = memberEditorMeta(store).revision
        val queue = store.collectionEdits()
        val published = mutableListOf<Long>()
        coroutineScope {
            val finalSeen = CompletableDeferred<Unit>()
            val recorder = launch(start = CoroutineStart.UNDISPATCHED) {
                editor.state.collect { shown ->
                    synchronized(published) { published += shown.publication }
                    if (shown.publication == Long.MAX_VALUE) finalSeen.complete(Unit)
                }
            }
            whileWriterHeld(store) {
                assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(true))
                assertEquals(Long.MAX_VALUE - 3, editor.state.value.publication)
                assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(false))
                assertEquals(Long.MAX_VALUE - 2, editor.state.value.publication)
                val reserved = editor.state.value
                assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED),
                    editor.setPresent(true))
                assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED), editor.retry())
                assertEquals("refusals change nothing", reserved, editor.state.value)
                assertEquals("only the two admitted changes are queued", 2, queue.activeCount())
            }
            withTimeout(30_000) { finalSeen.await() }
            recorder.cancelAndJoin()
        }
        assertView(editor, false, false, b + 2, CollectionEditorStatus.KEPT)
        assertEquals(Long.MAX_VALUE, editor.state.value.publication)
        val recorded = synchronized(published) { published.toList() }
        assertTrue("monotonic without overflow: $recorded", recorded.zipWithNext().all { (a, z) -> z > a })
        assertEquals(Long.MAX_VALUE, recorded.last())
        // Both admitted writes, and only they, reached the store.
        assertEquals(listOf("0", "${b + 2}"), memberEditorPair(store, id, game.id)!!.subList(3, 5))
        assertEquals(b + 2, memberEditorMeta(store).revision)
        // At the limit every further change is refused, and the view stays exact.
        val limit = editor.state.value
        assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED), editor.setPresent(true))
        assertEquals(limit, editor.state.value)
        assertEquals(b + 2, memberEditorMeta(store).revision)
    }

    // Opening and refresh refusals.

    @Test fun openingRefusesARelinkedForeignMissingOrInactivePair() = withMemberLibrary(roots = 2) { store, games ->
        val (game, relinked) = games
        val id = collection(store)
        fun unavailable(reason: CollectionMemberUnavailable) = CollectionMemberEditorOpen.Unavailable(reason)
        assertEquals(unavailable(CollectionMemberUnavailable.IDENTITY_CHANGED),
            LibraryCollectionMemberEditors.forTesting(store, id, game.id, game.link + 1))
        assertEquals(unavailable(CollectionMemberUnavailable.IDENTITY_CHANGED),
            LibraryCollectionMemberEditors.forTesting(store, id, UUID.randomUUID(), 1))
        // A retained pair recorded under another link is refused, never adopted.
        store.assetTransaction {
            usePrepared("INSERT INTO library_collection_member VALUES (?,?,?,1,1)") {
                it.bindText(1, "$id"); it.bindText(2, "${relinked.id}"); it.bindLong(3, relinked.link + 1); it.step()
            }
        }
        assertEquals(unavailable(CollectionMemberUnavailable.IDENTITY_CHANGED),
            LibraryCollectionMemberEditors.forTesting(store, id, relinked.id, relinked.link))
        assertEquals(unavailable(CollectionMemberUnavailable.NOT_FOUND),
            LibraryCollectionMemberEditors.forTesting(store, UUID.randomUUID(), game.id, game.link))
        val current = (LibraryCollections.forTesting(store).get(id) as CollectionOneRead.Ready).view
        val snapshot = store.snapshot()
        val off = LibraryCollections.forTesting(store).execute(CollectionCommand(snapshot.generation, snapshot.epoch,
            UUID.randomUUID(), id, CollectionAction.ACTIVE, current.activeRevision, 9_000, active = false))
        assertTrue("prerequisite: deactivated ($off)", off is CollectionWrite.Durable)
        assertEquals(unavailable(CollectionMemberUnavailable.INACTIVE),
            LibraryCollectionMemberEditors.forTesting(store, id, game.id, game.link))
    }

    @Test fun aContradictoryOrOlderPairRefreshesAsChangedWithoutAdoptingIt() = withMemberLibrary { store, (game) ->
        val id = collection(store)
        val editor = open(store, id, game)
        val b = memberEditorMeta(store).revision
        editor.setPresent(true)
        settled(editor)
        editor.setPresent(false)
        settled(editor)
        assertView(editor, false, false, b + 2, CollectionEditorStatus.KEPT)
        val saved = memberEditorPair(store, id, game.id)!!
        for (tamper in listOf("present=1", "revision=${b + 1}")) {
            store.assetTransaction {
                execSQL("UPDATE library_collection_member SET $tamper WHERE collectionId='$id' AND gameId='${game.id}'")
            }
            assertEquals(tamper, CollectionMemberUnavailable.CHANGED, editor.refresh())
            assertView(editor, false, false, b + 2, CollectionEditorStatus.KEPT)
            store.assetTransaction {
                usePrepared("UPDATE library_collection_member SET present=?,revision=? " +
                    "WHERE collectionId=? AND gameId=?") {
                    it.bindLong(1, saved[3]!!.toLong()); it.bindLong(2, saved[4]!!.toLong())
                    it.bindText(3, "$id"); it.bindText(4, "${game.id}"); it.step()
                }
            }
            assertEquals(saved, memberEditorPair(store, id, game.id))
        }
        assertEquals(null, editor.refresh())
    }

    @Test fun membershipEditsLeaveSourcesAndOtherUserStateUnchanged() = withMemberLibrary { store, (game) ->
        val identities = memberEditorRows(store, "SELECT * FROM game_identity ORDER BY gameId")
        val states = memberEditorRows(store, "SELECT * FROM library_game_state ORDER BY gameId")
        val fields = store.snapshot().fields
        val id = collection(store)
        val editor = open(store, id, game)
        for (present in listOf(true, false, true)) {
            editor.setPresent(present)
            settled(editor)
        }
        assertEquals(CollectionEditorStatus.KEPT, editor.state.value.status)
        assertEquals(identities, memberEditorRows(store, "SELECT * FROM game_identity ORDER BY gameId"))
        assertEquals(states, memberEditorRows(store, "SELECT * FROM library_game_state ORDER BY gameId"))
        assertEquals(fields, store.snapshot().fields)
    }
}

/** A published game as this fixture uses it: canonical ID and current identity link. */
private data class MemberEditorGame(val id: UUID, val link: Long)

private suspend fun memberEditorMeta(store: DurableStore): StoreMeta = store.assetTransaction { meta -> meta }

private suspend fun memberEditorLink(store: DurableStore, game: UUID): Long = store.assetTransaction {
    usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
        it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
    }
}

/** Every column of [query]'s rows as SQL holds them, as text. */
private suspend fun memberEditorRows(store: DurableStore, query: String): List<List<String?>> =
    store.assetTransaction {
        usePrepared(query) { s ->
            buildList {
                while (s.step()) add((0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) })
            }
        }
    }

/** The stored pair in column order, as text, or null. */
private suspend fun memberEditorPair(store: DurableStore, id: UUID, game: UUID): List<String?>? =
    memberEditorRows(store, "SELECT collectionId,gameId,identityLinkRevision,present,revision " +
        "FROM library_collection_member WHERE collectionId='$id' AND gameId='$game'").singleOrNull()

/** Fixture-only: sets this editor's own publication counter, as the existing metadata editor fixture does. */
private fun memberEditorSetPublication(editor: LibraryCollectionMemberEditor, value: Long) {
    val field = LibraryCollectionMemberEditor::class.java.getDeclaredField("publication")
    field.isAccessible = true
    field.setLong(editor, value)
}

/** Throws [message] at [step] once, through the store's own transaction probe. */
private fun memberEditorFailAt(step: TransactionStep, message: String) {
    val armed = AtomicBoolean(true)
    TransactionProbe.onStep = { reached, _ ->
        if (reached == step && armed.compareAndSet(true, false)) error(message)
    }
}

private suspend fun memberEditorPublish(fixture: LibraryScanFixture) {
    val verifier = RootScopeProofVerifier { _, _ ->
        RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated
    }
    assertEquals(LibraryScanStatus.PreparationFinished,
        fixture.controller(preparation = { LibraryPreparationCoordinator.forStore(fixture.store, verifier) })
            .scanGames())
    val action = (ScanActionMembership.forStore(fixture.store).active() as ScanActionMembershipResult.Found).action
    val source = LibraryProjectionProgress.forTesting(fixture.store, projectionVersion = 2)
    try {
        var result = source.begin(action.actionId)
        repeat(1000) {
            assertTrue("$result", result is LibraryProjectionResult.Found)
            val state = (result as LibraryProjectionResult.Found).state
            if (state.phase == "published") return@repeat
            result = source.advance(UUID.fromString(state.buildId), state.buildRevision)
        }
        assertTrue("$result", result is LibraryProjectionResult.Found && result.state.phase == "published")
    } finally { source.close() }
    assertTrue(LibraryBrowseProgress.forStore(fixture.store, "en-US").publish() is LibraryBrowseResult.Published)
}
