/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 302/252 stamped-write regression support.
 */
@RunWith(AndroidJUnit4::class)
class LibraryShelfStampedTest {

    private suspend fun catalog(f: LibraryScanFixture) = LibraryBrowseCatalog.forTesting(f.store, "en-US")

    @Test fun favoriteStampedSavesWithGloballyCommittedRevisionAndStamps() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1); publishSource(f); publishBrowse(f)
            val shelf = LibraryShelf.forTesting(f.store)
            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]
            val snapshot = f.store.snapshot()

            val change = shelf.favoriteStamped(game, true)
            assertEquals(ShelfWrite.Saved, change.write)
            assertNotNull(change.before)
            assertNotNull(change.after)
            assertNotNull(change.fieldRevision)
            assertEquals(snapshot.generation.toString(), change.generation)

            val before = requireNotNull(change.before)
            val after = requireNotNull(change.after)

            // The clocks should increment appropriately
            assertEquals(before.browseClock, after.browseClock)
            assertEquals(before.folderChoices, after.folderChoices)
            assertEquals(before.roots, after.roots)
            assertEquals(before.membership, after.membership)
            assertEquals(before.browseHeadRevision, after.browseHeadRevision)
            assertTrue(after.gameState > before.gameState)

            // Assert fieldRevision equals independently queried library_game_state favoriteRevision
            val actual = f.store.assetTransaction {
                usePrepared("SELECT favorite, favoriteRevision FROM library_game_state WHERE gameId=?") { sql ->
                    sql.bindText(1, game.gameId.toString())
                    assertTrue(sql.step())
                    sql.getLong(0) to sql.getLong(1)
                }
            }
            assertEquals(1L, actual.first)
            assertEquals(change.fieldRevision, actual.second)
        }
    }

    @Test fun hideStampedSavesWithGloballyCommittedRevisionAndStamps() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1); publishSource(f); publishBrowse(f)
            val shelf = LibraryShelf.forTesting(f.store)
            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]
            val snapshot = f.store.snapshot()

            val change = shelf.hideStamped(game, true)
            assertEquals(ShelfWrite.Saved, change.write)
            assertNotNull(change.before)
            assertNotNull(change.after)
            assertNotNull(change.fieldRevision)
            assertEquals(snapshot.generation.toString(), change.generation)

            val before = requireNotNull(change.before)
            val after = requireNotNull(change.after)

            assertEquals(before.browseClock, after.browseClock)
            assertEquals(before.folderChoices, after.folderChoices)
            assertEquals(before.roots, after.roots)
            assertEquals(before.membership, after.membership)
            assertEquals(before.browseHeadRevision, after.browseHeadRevision)
            assertTrue(after.gameState > before.gameState)

            val actual = f.store.assetTransaction {
                usePrepared("SELECT hidden, hiddenRevision FROM library_game_state WHERE gameId=?") { sql ->
                    sql.bindText(1, game.gameId.toString())
                    assertTrue(sql.step())
                    sql.getLong(0) to sql.getLong(1)
                }
            }
            assertEquals(1L, actual.first)
            assertEquals(change.fieldRevision, actual.second)
        }
    }

    @Test fun staleConflictWithoutEvidenceOrWrite() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1); publishSource(f); publishBrowse(f)
            val shelf = LibraryShelf.forTesting(f.store)
            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]

            val success = shelf.favoriteStamped(game, true)
            assertEquals(ShelfWrite.Saved, success.write)

            val beforeConflictState = f.store.assetTransaction {
                usePrepared("SELECT favorite, favoriteRevision, stateRevision FROM library_game_state WHERE gameId=?") { sql ->
                    sql.bindText(1, game.gameId.toString())
                    assertTrue(sql.step())
                    Triple(sql.getLong(0), sql.getLong(1), sql.getLong(2))
                }
            }

            val stale = shelf.favoriteStamped(game, false) // Using the old game object with old revision
            assertEquals(ShelfWrite.ChangedElsewhere, stale.write)
            assertNull(stale.before)
            assertNull(stale.after)
            assertNull(stale.fieldRevision)

            val afterConflictState = f.store.assetTransaction {
                usePrepared("SELECT favorite, favoriteRevision, stateRevision FROM library_game_state WHERE gameId=?") { sql ->
                    sql.bindText(1, game.gameId.toString())
                    assertTrue(sql.step())
                    Triple(sql.getLong(0), sql.getLong(1), sql.getLong(2))
                }
            }
            assertEquals(beforeConflictState, afterConflictState)
        }
    }

    @Test fun busyRetryReturnsSavedWithStamps() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1); publishSource(f); publishBrowse(f)
            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]

            var snapshots = 0
            var waits = 0
            val shelf = LibraryShelf.forTesting(f.store,
                wait = { waits++; if (waits == 1) f.store.releaseWriterForTesting() },
                snapshot = { f.store.snapshot().also { if (++snapshots == 1) f.store.holdWriterForTesting() } })

            try {
                val change = shelf.favoriteStamped(game, true)
                assertEquals(ShelfWrite.Saved, change.write)
                assertNotNull(change.before)
                assertNotNull(change.after)
                assertNotNull(change.fieldRevision)
                assertEquals("tried again once", 1, waits)
            } finally {
                if (f.store.writerHeldForTesting) f.store.releaseWriterForTesting()
            }
        }
    }

    @Test fun plainLegacyMethodsRetainExistingContract() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1); publishSource(f); publishBrowse(f)
            val shelf = LibraryShelf.forTesting(f.store)
            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]

            val result = shelf.favorite(game, true)
            assertEquals(ShelfWrite.Saved, result)
        }
    }

    @Test fun unavailableClockEvidenceCannotUndoVerifiedDurableSave() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1); publishSource(f); publishBrowse(f)
            val shelf = LibraryShelf.forTesting(f.store)
            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]

            val triggerDrop = "DROP TRIGGER library_folder_choice_clock_library_root_include_insert"
            val triggerRestore = LibraryFolderChoiceEpoch.definitions.first { it.contains("library_folder_choice_clock_library_root_include_insert") }

            f.store.assetTransaction {
                usePrepared(triggerDrop) { it.step() }
            }
            try {
                val change = shelf.favoriteStamped(game, true)
                assertEquals(ShelfWrite.Saved, change.write)
                assertNull(change.before)
                assertNull(change.after)
                assertNotNull(change.fieldRevision)

                val actual = f.store.assetTransaction {
                    usePrepared("SELECT favorite, favoriteRevision FROM library_game_state WHERE gameId=?") { sql ->
                        sql.bindText(1, game.gameId.toString())
                        assertTrue(sql.step())
                        sql.getLong(0) to sql.getLong(1)
                    }
                }
                assertEquals(1L, actual.first)
                assertEquals(change.fieldRevision, actual.second)
            } finally {
                f.store.assetTransaction {
                    usePrepared(triggerRestore) { it.step() }
                }
            }
        }
    }

    @Test fun exactCommandReplayLeavesGameStateClockUnchanged() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1); publishSource(f); publishBrowse(f)
            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]
            val snapshot = f.store.snapshot()

            val command = GameStateSet(
                generation = snapshot.generation,
                epoch = snapshot.epoch,
                operationId = UUID.randomUUID(),
                gameId = game.gameId,
                field = GameStateField.Favorite,
                identityLinkRevision = game.identityLinkRevision,
                expectedFieldRevision = game.favoriteRevision,
                value = true
            )

            val first = f.store.setGameStateStamped(command)
            assertTrue(first.write is GameStateWrite.Durable)
            val firstDurable = first.write as GameStateWrite.Durable
            assertNotNull(first.after)

            val replay = f.store.setGameStateStamped(command)
            assertTrue(replay.write is GameStateWrite.Durable)
            val replayDurable = replay.write as GameStateWrite.Durable
            assertNotNull(replay.before)
            assertNotNull(replay.after)

            assertEquals("global revision unchanged", firstDurable.revision, replayDurable.revision)
            assertEquals("field revision unchanged", firstDurable.fieldRevision, replayDurable.fieldRevision)
            assertEquals("state revision unchanged", firstDurable.stateRevision, replayDurable.stateRevision)

            val before = requireNotNull(replay.before)
            val after = requireNotNull(replay.after)
            assertEquals("gameState clock unchanged", before.gameState, after.gameState)
            assertEquals("full stamps equal", before, after)

            val actual = f.store.assetTransaction {
                usePrepared("SELECT favorite, favoriteRevision FROM library_game_state WHERE gameId=?") { sql ->
                    sql.bindText(1, game.gameId.toString())
                    assertTrue(sql.step())
                    sql.getLong(0) to sql.getLong(1)
                }
            }
            assertEquals(1L, actual.first)
            assertEquals(firstDurable.fieldRevision, actual.second)
        }
    }

    private suspend fun publishSource(f: LibraryScanFixture) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) }).scanGames())
        val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val writer = LibraryProjectionProgress.forTesting(f.store, projectionVersion = 2)
        try {
            var result = writer.begin(action.actionId)
            repeat(1000) {
                assertTrue("$result", result is LibraryProjectionResult.Found)
                val state = (result as LibraryProjectionResult.Found).state
                if (state.phase == "published") return
                result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
            }
            error("Source publication did not finish")
        } finally { writer.close() }
    }

    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }
}
