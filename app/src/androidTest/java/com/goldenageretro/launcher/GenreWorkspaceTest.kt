/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.lifecycle.SavedStateHandle
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.LibraryGenreEditor
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Seventeen real workspace/recovery/durability journeys; synthetic source graph, actual public writer/search. */
@RunWith(AndroidJUnit4::class)
class GenreWorkspaceTest {
    private lateinit var fixture: GenreEditorFixture
    @Before fun createOwnedStore() { fixture = GenreEditorFixture() }
    @After fun closeOwnedStore() { if (::fixture.isInitialized) fixture.close() }

    private fun restored(draft: GenreDraft): SavedStateHandle = SavedStateHandle(mapOf(
        GenreWorkspace.RECOVERY_KEY to GenreRecovery.encode(listOf(draft))))
    private fun draft(ids: List<String>? = listOf("racing"), revision: Long = 0): GenreDraft =
        checkNotNull(GenreDraft.create(fixture.identity(), revision, ids))

    @Test fun anOrdinaryChoiceReachesRealSearchAndAnotherPublicEditor() {
        val session = fixture.session(fixture.workspace())
        fixture.main { session.choose(listOf("kart-racing")) }
        val saved = fixture.settled(session)
        assertEquals(LibraryGenreStatus.KEPT, saved.stored.status)
        assertTrue(saved.stored.durableRevision > 0)
        assertEquals(listOf("kart-racing"), saved.stored.durable)
        fixture.editor().useGenre { assertEquals(saved.stored.durableRevision, it.state.value.durableRevision) }
        val read = runBlocking { SearchLibrary.read(fixture.context) }
        assertTrue("Actual search reads complete synthetic browse: $read", read is SearchLibraryRead.Ready)
        val game = (read as SearchLibraryRead.Ready).games.single { it.gameId == fixture.games[0].gameId.toString() }
        assertEquals(setOf("kart-racing"), game.genreIds)
    }

    @Test fun rapidPendingChoicesUndoToTheActualPredecessorInTheirReceiptChain() {
        val session = fixture.session(fixture.workspace())
        fixture.database().use { db ->
            db.execSQL("BEGIN IMMEDIATE")
            try {
                fixture.main { session.choose(listOf("action")); session.choose(listOf("racing")) }
                assertEquals(LibraryGenreStatus.PENDING, session.state.value.stored.status)
                assertNull(session.state.value.undo)
            } finally { db.execSQL("ROLLBACK") }
        }
        val saved = fixture.settled(session)
        assertEquals(LibraryGenreStatus.KEPT, saved.stored.status)
        assertEquals(listOf("action"), saved.undo?.before)
        fixture.main { session.undo() }
        assertEquals(listOf("action"), fixture.settled(session).stored.durable)
        assertEquals(3, fixture.receiptCount())
    }

    @Test fun resetAndExplicitEmptyRemainDifferentRealDurableChoices() {
        val session = fixture.session(fixture.workspace())
        fixture.main { session.choose(emptyList()) }
        val empty = fixture.settled(session)
        assertEquals(emptyList<String>(), empty.stored.durable)
        fixture.main { session.choose(null) }
        val reset = fixture.settled(session)
        assertNull(reset.stored.durable)
        assertTrue(reset.stored.durableKnown)
        assertTrue(reset.stored.durableRevision > empty.stored.durableRevision)
        fixture.editor().useGenre { assertNull(it.state.value.durable); assertTrue(it.state.value.durableKnown) }
    }

    @Test fun closingTheScreenKeepsAnAcceptedPendingWriteAndItsOwner() {
        val workspace = fixture.workspace()
        val game = fixture.games[0]
        val acquired = fixture.main { workspace.acquire(game.gameId, 1, true) }
        val session = fixture.session(workspace)
        fixture.database().use { db ->
            db.execSQL("BEGIN IMMEDIATE")
            try {
                fixture.main { session.choose(listOf("puzzle")); workspace.release(game.gameId, acquired) }
                assertEquals(LibraryGenreStatus.PENDING, session.state.value.stored.status)
            } finally { db.execSQL("ROLLBACK") }
        }
        assertEquals(listOf("puzzle"), fixture.settled(session).stored.durable)
        fixture.editor().useGenre { assertEquals(listOf("puzzle"), it.state.value.durable) }
    }

    @Test fun aRealFailedTransactionRetainsIntentAndRetriesOneExactOperation() {
        val saved = SavedStateHandle()
        val workspace = fixture.workspace(saved)
        val session = fixture.session(workspace)
        fixture.failWrites(true)
        fixture.main { session.choose(listOf("racing")) }
        val failed = fixture.settled(session)
        assertEquals(LibraryGenreStatus.FAILED, failed.stored.status)
        assertEquals(listOf("racing"), failed.desired)
        assertNull(failed.undo)
        assertEquals(0, fixture.receiptCount())
        assertNotNull(saved.get<Any>(GenreWorkspace.RECOVERY_KEY))
        fixture.failWrites(false)
        fixture.main { session.retry() }
        assertEquals(listOf("racing"), fixture.settled(session).stored.durable)
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun matchingRecoveredIntentStaysUnsavedUntilExplicitRetryEvenWhenValuesEqual() {
        val session = fixture.session(fixture.workspace(restored(draft(null))))
        assertNotNull(session.state.value.recovered)
        assertNull(session.state.value.desired)
        assertTrue(session.state.value.recoveryMatches)
        assertFalse(session.state.value.stored.durableKnown)
        assertEquals(0, fixture.receiptCount())
        fixture.main { session.checkSavedChoice() }
        runBlocking { withTimeout(10_000) { session.state.first { it.savedChoiceVisible } } }
        assertNotNull(session.state.value.recovered)
        fixture.main { session.retry() }
        val saved = fixture.settled(session)
        assertNull(saved.recovered)
        assertTrue(saved.stored.durableKnown)
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun wrongGenerationRecoveryCannotWriteOrLoseItsUnfinishedSelection() {
        val foreign = checkNotNull(GenreDraft.create(fixture.identity().copy(generation = UUID.randomUUID()),
            0, listOf("racing")))
        val session = fixture.session(fixture.workspace(restored(foreign)))
        assertFalse(session.state.value.editable)
        fixture.main { session.retry(); session.choose(listOf("action")) }
        assertEquals(listOf("racing"), session.state.value.desired)
        assertNotNull(session.state.value.recovered)
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun aNewerDurableBaseRefusesRecoveredReplayInsteadOfRebasingIt() {
        val old = draft()
        fixture.editor().useGenre { editor ->
            runBlocking {
                editor.edit(listOf("puzzle"))
                withTimeout(10_000) { editor.state.first { it.status != LibraryGenreStatus.PENDING } }
            }
        }
        val session = fixture.session(fixture.workspace(restored(old)))
        assertFalse(session.state.value.recoveryMatches)
        fixture.main { session.retry() }
        assertEquals(listOf("racing"), session.state.value.desired)
        assertEquals(listOf("puzzle"), session.state.value.stored.durable)
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun changedLinkRecoveryIsForeignEvenWithTheSameGameId() {
        val changed = checkNotNull(GenreDraft.create(fixture.identity().copy(identityLinkRevision = 2),
            0, listOf("puzzle")))
        val workspace = fixture.workspace(restored(changed))
        val session = fixture.session(workspace)
        assertFalse(session.state.value.editable)
        assertEquals(2L, session.snapshot()?.identity?.identityLinkRevision)
        fixture.main { assertTrue(workspace.discard(fixture.games[0].gameId)) }
        assertNull(fixture.session(workspace).state.value.recovered)
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun aNinthTargetIsRefusedWithoutEvictingAnyOfEightUnfinishedChoices() {
        val drafts = (0..7).map { checkNotNull(GenreDraft.create(fixture.identity(it), 0, listOf("puzzle"))) }
        val saved = SavedStateHandle(mapOf(GenreWorkspace.RECOVERY_KEY to GenreRecovery.encode(drafts)))
        val workspace = fixture.workspace(saved)
        val ninth = fixture.games[8]
        val result = fixture.main { workspace.acquire(ninth.gameId, 1, true) }.value
        assertEquals(GenreOpenState.Unavailable(GenreUnavailable.TOO_MANY_UNFINISHED), result)
        val restored = GenreRecovery.decode(saved.get<Any>(GenreWorkspace.RECOVERY_KEY)) as GenreRestore.Ready
        assertEquals(8, restored.drafts.size)
        assertEquals(listOf("puzzle"), fixture.session(workspace, 0).state.value.desired)
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun damagedRecoveryRefusesEditingUntilExplicitDiscardWithoutChangingDurableRows() {
        val saved = SavedStateHandle(mapOf(GenreWorkspace.RECOVERY_KEY to arrayListOf("malformed")))
        val workspace = fixture.workspace(saved)
        val game = fixture.games[0]
        assertEquals(GenreOpenState.Unavailable(GenreUnavailable.DAMAGED_RECOVERY),
            fixture.main { workspace.acquire(game.gameId, 1, true) }.value)
        assertEquals(arrayListOf("malformed"), saved.get<Any>(GenreWorkspace.RECOVERY_KEY))
        fixture.main { workspace.discardUnreadableRecovery() }
        assertNull(fixture.session(workspace).state.value.recovered)
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun aRefreshedExternalRevisionInvalidatesUndoAndCannotBeOverwrittenByIt() {
        val session = fixture.session(fixture.workspace())
        fixture.main { session.choose(listOf("racing")) }
        assertNotNull(fixture.settled(session).undo)
        fixture.editor().useGenre { editor ->
            runBlocking {
                editor.edit(listOf("puzzle"))
                withTimeout(10_000) { editor.state.first { it.status != LibraryGenreStatus.PENDING } }
            }
        }
        fixture.main { session.checkSavedChoice() }
        runBlocking { withTimeout(10_000) { session.state.first { it.savedChoiceVisible } } }
        assertNull(session.state.value.undo)
        fixture.main { session.undo() }
        fixture.editor().useGenre { assertEquals(listOf("puzzle"), it.state.value.durable) }
        assertEquals(2, fixture.receiptCount())
    }

    @Test fun pendingSnapshotCarriesOnlyBoundedIdsAndTheExactObservedBase() {
        val saved = SavedStateHandle()
        val session = fixture.session(fixture.workspace(saved))
        fixture.database().use { db ->
            db.execSQL("BEGIN IMMEDIATE")
            try {
                fixture.main { session.choose(listOf("racing")); session.position("racing", "sports", 12) }
                val decoded = GenreRecovery.decode(saved.get<Any>(GenreWorkspace.RECOVERY_KEY)) as GenreRestore.Ready
                val recovered = decoded.drafts.single()
                assertEquals(fixture.identity(), recovered.identity)
                assertEquals(0, recovered.revision)
                assertEquals(listOf("racing"), recovered.desired)
                assertEquals("racing", recovered.focusId)
                assertEquals("sports", recovered.firstId)
                assertEquals(12, recovered.scrollOffset)
            } finally { db.execSQL("ROLLBACK") }
        }
        assertEquals(LibraryGenreStatus.KEPT, fixture.settled(session).stored.status)
    }

    @Test fun anUnavailableOrOldAcquisitionCannotReleaseAnotherTargetLease() {
        val workspace = fixture.workspace()
        val game = fixture.games[0]
        val session = fixture.session(workspace)
        val wrong = fixture.main { workspace.acquire(game.gameId, 2, true) }
        fixture.main { workspace.release(game.gameId, wrong) }
        val again = fixture.session(workspace)
        assertTrue("Failed lease disposal did not retire the current session", session === again)
        assertEquals(GenreOpenState.Unavailable(GenreUnavailable.GAME_CHANGED), wrong.value)
    }

    @Test fun recoveryRejectsDuplicatesOversizeAndNoncanonicalRecordsAndFreezesValidIds() {
        val mutable = arrayListOf("racing", "action")
        val frozen = checkNotNull(GenreDraft.create(fixture.identity(), 0, mutable))
        mutable.clear()
        assertEquals(listOf("action", "racing"), frozen.desired)
        assertEquals(GenreRestore.Unavailable, GenreRecovery.decode(arrayListOf(frozen.encoded(), frozen.encoded())))
        assertEquals(GenreRestore.Unavailable,
            GenreRecovery.decode(arrayListOf("x".repeat(GenreRecovery.MAX_BYTES + 1))))
        assertNull(GenreDraft.decode(frozen.encoded().replace("\t0\tset", "\t00\tset")))
        assertTrue(GenreRecovery.decode(GenreRecovery.encode(listOf(frozen))) is GenreRestore.Ready)
        assertNull(GenreDraft.create(fixture.identity(), 0, listOf("unknown")))
    }

    @Test fun clearingTheActualViewModelDoesNotCancelAnAlreadyAcceptedWrite() {
        val workspace = fixture.workspace()
        val session = fixture.session(workspace)
        fixture.database().use { db ->
            db.execSQL("BEGIN IMMEDIATE")
            try {
                fixture.main { session.choose(listOf("racing")) }
                assertEquals(LibraryGenreStatus.PENDING, session.state.value.stored.status)
                fixture.clearWorkspace(workspace)
            } finally { db.execSQL("ROLLBACK") }
        }
        fixture.drain()
        fixture.editor().useGenre { editor ->
            assertEquals(listOf("racing"), editor.state.value.durable)
            assertTrue(editor.state.value.durableKnown)
        }
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun completedInactiveTargetsAreReleasedSoOrdinaryNavigationNeverFillsTheUnfinishedBound() {
        val workspace = fixture.workspace()
        fixture.games.forEachIndexed { index, game ->
            val acquired = fixture.main { workspace.acquire(game.gameId, 1, true) }
            runBlocking { withTimeout(10_000) { acquired.first { it != GenreOpenState.Loading } } }
            assertTrue("Target $index opened", acquired.value is GenreOpenState.Opened)
            fixture.main { workspace.release(game.gameId, acquired) }
        }
        assertEquals(0, fixture.receiptCount())
    }
}

/** The public facade is detached in all test outcomes; the fixture later drains/closes its actual owner. */
private inline fun <T> LibraryGenreEditor.useGenre(test: (LibraryGenreEditor) -> T): T =
    try { test(this) } finally { close() }
