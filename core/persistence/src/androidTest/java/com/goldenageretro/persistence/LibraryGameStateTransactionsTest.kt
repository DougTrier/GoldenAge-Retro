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
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryGameStateTransactionsTest {
    @After fun resetProbe() {
        TransactionProbe.onStep = { _, _ -> }
        TransactionProbe.onFailure = {}
    }

    @Test fun publishedGameEditsKeepIndependentFieldRevisionsAndExactReceipts() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1)
            publish(fixture)
            val gameId = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as
                LibraryBrowseRead.Page).cards.single().gameId
            val game = gameId
            val gameKey = gameId.toString()
            val snapshot = fixture.store.snapshot()
            val link = fixture.store.assetTransaction {
                usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
                    it.bindText(1, gameKey); check(it.step()); it.getLong(0)
                }
            }
            val favorite = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Favorite, link, 0, false)
            val first = fixture.store.setGameState(favorite) as GameStateWrite.Durable
            assertEquals(first.revision, first.fieldRevision)
            assertEquals(first.revision, first.stateRevision)
            val duplicate = fixture.store.setGameState(favorite)
            assertEquals(first, duplicate)
            val hidden = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Hidden, link, 0, true)
            val second = fixture.store.setGameState(hidden) as GameStateWrite.Durable
            assertTrue(second.revision > first.revision)
            val stale = favorite.copy(operationId = UUID.randomUUID(), value = true)
            assertEquals(GameStateWrite.Conflict(first.fieldRevision), fixture.store.setGameState(stale))
            val reused = favorite.copy(value = true)
            assertEquals(GameStateWrite.OperationIdReused, fixture.store.setGameState(reused))
            fixture.store.assetTransaction { meta ->
                usePrepared("SELECT favorite,hidden,favoriteRevision,hiddenRevision,stateRevision FROM library_game_state WHERE gameId=?") {
                    it.bindText(1, gameKey); check(it.step())
                    assertEquals(0L, it.getLong(0)); assertEquals(1L, it.getLong(1))
                    assertEquals(first.revision, it.getLong(2)); assertEquals(second.revision, it.getLong(3))
                    assertEquals(second.revision, it.getLong(4))
                }
                assertEquals(2L, LibraryGameStateEpoch.current(this))
                val head=LibraryBrowseQueries.head(this)!!
                val totals=LibraryBrowseChoiceCounts.read(this,head.browseId,"all")!!
                assertEquals(2L,totals.choiceEpoch)
                assertEquals(1L,totals.sourceCount)
                assertEquals(0L,totals.favoriteCount)
                assertEquals(1L,totals.hiddenCount)
                assertEquals(0L,totals.favoriteHiddenCount)
                assertEquals(2L, meta.receiptCount)
                assertEquals(2L * (124L + 256L), meta.receiptBytes)
                usePrepared("SELECT COUNT(*) FROM library_game_state_undo WHERE gameId=?") {
                    it.bindText(1, gameKey); check(it.step()); assertEquals(2L, it.getLong(0))
                }
            }
        }
    }

    @Test fun failedPreCommitWriteRollsBackAndUncertainCommittedReplyResolvesByReceipt() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1)
            publish(fixture)
            val game = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as
                LibraryBrowseRead.Page).cards.single().gameId
            val snapshot = fixture.store.snapshot()
            val link = fixture.store.assetTransaction {
                usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
                    it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
                }
            }
            val favorite = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Favorite, link, 0, true)
            TransactionProbe.onStep = { step, _ ->
                if (step == TransactionStep.AfterReceiptWrite) error("Injected before COMMIT")
            }
            assertEquals(GameStateWrite.OutcomeUnknown, fixture.store.setGameState(favorite))
            TransactionProbe.onStep = { _, _ -> }
            fixture.store.assetTransaction { meta ->
                assertEquals(snapshot.revision, meta.revision)
                assertEquals(0L, LibraryGameStateEpoch.current(this))
                assertNull(OperationReceipts.find(this, favorite.operationId))
                val head=LibraryBrowseQueries.head(this)!!
                val totals=LibraryBrowseChoiceCounts.read(this,head.browseId,"all")!!
                assertEquals(0L,totals.choiceEpoch)
                assertEquals(0L,totals.favoriteCount)
            }
            val first = fixture.store.setGameState(favorite) as GameStateWrite.Durable
            val hidden = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Hidden, link, 0, false)
            TransactionProbe.onStep = { step, _ ->
                if (step == TransactionStep.AfterCommitBeforeReply) error("Injected uncertain reply")
            }
            assertEquals(GameStateWrite.OutcomeUnknown, fixture.store.setGameState(hidden))
            TransactionProbe.onStep = { _, _ -> }
            val resolved = fixture.store.setGameState(hidden) as GameStateWrite.Durable
            assertTrue(resolved.revision > first.revision)
            fixture.store.assetTransaction { meta ->
                assertEquals(2L, meta.receiptCount)
                assertEquals(2L, LibraryGameStateEpoch.current(this))
                val head=LibraryBrowseQueries.head(this)!!
                val totals=LibraryBrowseChoiceCounts.read(this,head.browseId,"all")!!
                assertEquals(2L,totals.choiceEpoch)
                assertEquals(1L,totals.favoriteCount)
                assertEquals(0L,totals.hiddenCount)
            }
        }
    }

    @Test fun unpublishedAndLinkedIdentitiesCannotCreateUserState() = runBlocking {
        withLibraryScanFixture { fixture ->
            val snapshot = fixture.store.snapshot()
            val game = UUID.randomUUID()
            fixture.store.assetTransaction {
                usePrepared("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)") {
                    it.bindText(1, game.toString()); it.step()
                }
            }
            val command = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Favorite, 1, 0, true)
            assertEquals(GameStateWrite.NotPublished, fixture.store.setGameState(command))
            fixture.store.assetTransaction {
                usePrepared("UPDATE game_identity SET canonicalGameId='' WHERE gameId=?") {
                    it.bindText(1, game.toString()); it.step()
                }
            }
            assertEquals(GameStateWrite.IdentityChanged, fixture.store.setGameState(command))
            fixture.store.assetTransaction {
                usePrepared("UPDATE game_identity SET canonicalGameId=NULL,linkRevision=2,tombstoned=1 WHERE gameId=?") {
                    it.bindText(1, game.toString()); it.step()
                }
            }
            assertEquals(GameStateWrite.IdentityChanged, fixture.store.setGameState(command))
            fixture.store.assetTransaction { meta ->
                assertEquals(snapshot.revision, meta.revision)
                assertEquals(0L, LibraryGameStateEpoch.current(this))
                assertNull(OperationReceipts.find(this, command.operationId))
            }
        }
    }

    @Test fun ignoredCountDeltaCannotAcknowledgeAChoiceOrLeaveItsStateBehind() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val game=(LibraryBrowseReader.forStore(fixture.store,"en-US").begin() as
                LibraryBrowseRead.Page).cards.single().gameId
            val snapshot=fixture.store.snapshot()
            val link=fixture.store.assetTransaction {
                usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
                    it.bindText(1,game.toString()); assertTrue(it.step()); it.getLong(0)
                }
            }
            val command=GameStateSet(snapshot.generation,snapshot.epoch,UUID.randomUUID(),game,
                GameStateField.Favorite,link,0,true)
            fixture.store.assetTransaction {
                execSQL("CREATE TRIGGER ignore_choice_count_update BEFORE UPDATE ON library_browse_choice_count BEGIN SELECT RAISE(IGNORE); END")
            }
            assertEquals(GameStateWrite.OutcomeUnknown,fixture.store.setGameState(command))
            fixture.store.assetTransaction { meta ->
                assertEquals(snapshot.revision,meta.revision)
                assertEquals(0L,LibraryGameStateEpoch.current(this))
                assertNull(OperationReceipts.find(this,command.operationId))
                val head=LibraryBrowseQueries.head(this)!!
                val totals=LibraryBrowseChoiceCounts.read(this,head.browseId,"all")!!
                assertEquals(0L,totals.choiceEpoch)
                assertEquals(0L,totals.favoriteCount)
                usePrepared("SELECT COUNT(*) FROM library_game_state WHERE gameId=?") {
                    it.bindText(1,game.toString()); assertTrue(it.step()); assertEquals(0L,it.getLong(0))
                }
                execSQL("DROP TRIGGER ignore_choice_count_update")
            }
            assertTrue(fixture.store.setGameState(command) is GameStateWrite.Durable)
            fixture.store.assetTransaction {
                val head=LibraryBrowseQueries.head(this)!!
                val totals=LibraryBrowseChoiceCounts.read(this,head.browseId,"all")!!
                assertEquals(1L,totals.choiceEpoch)
                assertEquals(1L,totals.favoriteCount)
            }
        }
    }

    @Test fun undoRestoresOnlyItsFieldAndProtectsAConflictedInverse() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1)
            publish(fixture)
            val game = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as
                LibraryBrowseRead.Page).cards.single().gameId
            val snapshot = fixture.store.snapshot()
            val link = fixture.store.assetTransaction {
                usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
                    it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
                }
            }
            val favorite = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Favorite, link, 0, true)
            val first = fixture.store.setGameState(favorite) as GameStateWrite.Durable
            val hidden = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Hidden, link, 0, false)
            val hiddenResult = fixture.store.setGameState(hidden) as GameStateWrite.Durable
            val undo = GameStateUndo(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
                favorite.operationId, first.revision, game, GameStateField.Favorite, link)
            val restored = fixture.store.undoGameState(undo) as GameStateWrite.Durable
            assertTrue(restored.revision > hiddenResult.revision)
            assertEquals(restored, fixture.store.undoGameState(undo))
            fixture.store.assetTransaction {
                usePrepared("SELECT favorite,hidden,favoriteRevision,hiddenRevision FROM library_game_state WHERE gameId=?") {
                    it.bindText(1, game.toString()); check(it.step())
                    assertTrue(it.isNull(0)); assertEquals(0L, it.getLong(1))
                    assertEquals(restored.revision, it.getLong(2))
                    assertEquals(hiddenResult.revision, it.getLong(3))
                }
                usePrepared("SELECT COUNT(*) FROM library_game_state_undo WHERE operationId=?") {
                    it.bindText(1, favorite.operationId.toString()); check(it.step()); assertEquals(0L, it.getLong(0))
                }
                val head=LibraryBrowseQueries.head(this)!!
                val totals=LibraryBrowseChoiceCounts.read(this,head.browseId,"all")!!
                assertEquals(3L,totals.choiceEpoch)
                assertEquals(0L,totals.favoriteCount)
                assertEquals(0L,totals.hiddenCount)
            }
            val newer = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Favorite, link, restored.revision, false)
            val newerResult = fixture.store.setGameState(newer) as GameStateWrite.Durable
            val staleUndo = GameStateUndo(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
                undo.operationId, restored.revision, game, GameStateField.Favorite, link)
            assertEquals(GameStateWrite.Conflict(newerResult.revision), fixture.store.undoGameState(staleUndo))
            fixture.store.assetTransaction { meta ->
                usePrepared("SELECT protectedRecovery FROM undo_operation WHERE operationId=?") {
                    it.bindText(1, undo.operationId.toString()); check(it.step()); assertEquals(1L, it.getLong(0))
                }
                assertEquals(4L, meta.receiptCount)
                assertEquals(4L, LibraryGameStateEpoch.current(this))
            }
        }
    }

    @Test fun setAndUndoRemainDurableAcrossStoreReopen() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1)
            publish(fixture)
            val game = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as
                LibraryBrowseRead.Page).cards.single().gameId
            val snapshot = fixture.store.snapshot()
            val link = fixture.store.assetTransaction {
                usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
                    it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
                }
            }
            val set = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Favorite, link, 0, true)
            val setResult = fixture.store.setGameState(set) as GameStateWrite.Durable
            val undo = GameStateUndo(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
                set.operationId, setResult.revision, game, GameStateField.Favorite, link)
            val undoResult = fixture.store.undoGameState(undo) as GameStateWrite.Durable
            fixture.store.close()
            val reopened = DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext, fixture.name)
            try {
                assertEquals(undoResult.revision, reopened.snapshot().revision)
                assertEquals(undoResult, reopened.undoGameState(undo))
                reopened.assetTransaction { meta ->
                    assertEquals(2L, meta.receiptCount)
                    assertEquals(2L, LibraryGameStateEpoch.current(this))
                    usePrepared("SELECT favorite,favoriteRevision FROM library_game_state WHERE gameId=?") {
                        it.bindText(1, game.toString()); check(it.step())
                        assertTrue(it.isNull(0)); assertEquals(undoResult.revision, it.getLong(1))
                    }
                }
            } finally { reopened.close() }
        }
    }

    @Test fun cancellationAfterAdmissionKeepsOneDurableReceiptForSameOperationRetry() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1)
            publish(fixture)
            val game = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as
                LibraryBrowseRead.Page).cards.single().gameId
            val snapshot = fixture.store.snapshot()
            val link = fixture.store.assetTransaction {
                usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
                    it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
                }
            }
            val command = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Favorite, link, 0, true)
            var reported: GameStateWrite? = null
            lateinit var client: Job
            TransactionProbe.onStep = { step, _ ->
                if (step == TransactionStep.AfterPreconditions) client.cancel()
            }
            client = launch {
                try { reported = fixture.store.setGameState(command) }
                catch (_: CancellationException) { }
            }
            client.join()
            TransactionProbe.onStep = { _, _ -> }
            assertNull(reported)
            val recovered = fixture.store.setGameState(command) as GameStateWrite.Durable
            fixture.store.assetTransaction { meta ->
                assertEquals(1L, meta.receiptCount)
                assertEquals(1L, LibraryGameStateEpoch.current(this))
                assertTrue(LibraryGameStateTransactions.receiptMatches(this, command.operationId,
                    game, GameStateField.Favorite, link, 0, command.digest(), recovered))
            }
        }
    }

    @Test fun undoRollbackRetainsTargetAndUnknownReplyResolvesConsumedTarget() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1)
            publish(fixture)
            val game = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as
                LibraryBrowseRead.Page).cards.single().gameId
            val snapshot = fixture.store.snapshot()
            val link = fixture.store.assetTransaction {
                usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
                    it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
                }
            }
            val set = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Favorite, link, 0, true)
            val first = fixture.store.setGameState(set) as GameStateWrite.Durable
            val undo = GameStateUndo(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
                set.operationId, first.revision, game, GameStateField.Favorite, link)
            TransactionProbe.onStep = { step, _ ->
                if (step == TransactionStep.AfterReceiptWrite) error("Injected undo rollback")
            }
            assertEquals(GameStateWrite.OutcomeUnknown, fixture.store.undoGameState(undo))
            TransactionProbe.onStep = { _, _ -> }
            fixture.store.assetTransaction { meta ->
                assertEquals(1L, meta.receiptCount)
                assertEquals(1L, LibraryGameStateEpoch.current(this))
                assertNull(OperationReceipts.find(this, undo.operationId))
                usePrepared("SELECT COUNT(*) FROM library_game_state_undo WHERE operationId=?") {
                    it.bindText(1, set.operationId.toString()); check(it.step()); assertEquals(1L, it.getLong(0))
                }
            }
            TransactionProbe.onStep = { step, _ ->
                if (step == TransactionStep.AfterCommitBeforeReply) error("Injected undo unknown reply")
            }
            assertEquals(GameStateWrite.OutcomeUnknown, fixture.store.undoGameState(undo))
            TransactionProbe.onStep = { _, _ -> }
            val resolved = fixture.store.undoGameState(undo) as GameStateWrite.Durable
            assertTrue(resolved.revision > first.revision)
            fixture.store.assetTransaction { meta ->
                assertEquals(2L, meta.receiptCount)
                assertEquals(2L, LibraryGameStateEpoch.current(this))
                usePrepared("SELECT COUNT(*) FROM library_game_state_undo WHERE operationId=?") {
                    it.bindText(1, set.operationId.toString()); check(it.step()); assertEquals(0L, it.getLong(0))
                }
            }
        }
    }

    private suspend fun publish(fixture: LibraryScanFixture) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            fixture.controller(preparation = { LibraryPreparationCoordinator.forStore(fixture.store, verifier) }).scanGames())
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
            assertTrue("$result", result is LibraryProjectionResult.Found &&
                result.state.phase == "published")
        } finally { source.close() }
        assertTrue(LibraryBrowseProgress.forStore(fixture.store, "en-US").publish() is LibraryBrowseResult.Published)
    }
}
