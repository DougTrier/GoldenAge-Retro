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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real 100000-pair admission boundary, using retained absent pairs without materializing them in Kotlin. */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionCapacityTest {
    @Test fun retainedTombstonesConsumeCapacityButExistingPairsRemainEditable() = runBlocking {
        withLibraryScanFixture { fixture ->
            val store = fixture.store
            fixture.roots(1)
            val verifier = RootScopeProofVerifier { _, _ ->
                RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated
            }
            assertEquals(LibraryScanStatus.PreparationFinished,
                fixture.controller(preparation = { LibraryPreparationCoordinator.forStore(store, verifier) }).scanGames())
            val action = (ScanActionMembership.forStore(store).active() as ScanActionMembershipResult.Found).action
            val projection = LibraryProjectionProgress.forTesting(store, projectionVersion = 2)
            try {
                var result = projection.begin(action.actionId)
                var steps = 0
                while (true) {
                    val found = result as? LibraryProjectionResult.Found ?: error("Projection failed: $result")
                    val state = found.state
                    if (state.phase == "published") break
                    check(steps++ < 1000) { "Projection did not finish" }
                    result = projection.advance(UUID.fromString(state.buildId), state.buildRevision)
                }
            } finally { projection.close() }
            assertTrue(LibraryBrowseProgress.forStore(store, "en-US").publish() is LibraryBrowseResult.Published)
            val api = LibraryCollections.forTesting(store)
            val id = UUID.fromString("10000000-0000-0000-0000-000000000001")
            var meta = store.assetTransaction { current -> current }
            val create = CollectionCommand(UUID.fromString(meta.generation), meta.epoch, UUID.randomUUID(), id,
                CollectionAction.CREATE, 0, 1000, name = "Retained capacity", position = 0)
            assertTrue(api.execute(create) is CollectionWrite.Durable)
            val game = store.assetTransaction {
                usePrepared("SELECT g.gameId,g.linkRevision FROM game_identity g JOIN library_browse_entry e " +
                    "ON e.gameId=g.gameId JOIN library_browse_head h ON h.browseId=e.browseId " +
                    "WHERE h.scopeKind='local_library' AND g.canonicalGameId IS NULL AND g.tombstoned=0 " +
                    "AND g.kind='local_library' ORDER BY g.gameId LIMIT 1") {
                    check(it.step()); UUID.fromString(it.getText(0)) to it.getLong(1)
                }
            }
            check(!game.first.toString().startsWith("20000000-0000-0000-0000-"))
            // Fixed valid UUIDs distinct from the fixture's selected game; no per-row list or command receipts.
            store.assetTransaction {
                usePrepared("WITH RECURSIVE n(i) AS (VALUES(0) UNION ALL SELECT i+1 FROM n WHERE i<99999) " +
                    "INSERT INTO game_identity(gameId,kind,canonicalGameId,linkRevision,tombstoned) " +
                    "SELECT printf('20000000-0000-0000-0000-%012x',i),'local_library',NULL,1,0 FROM n") { it.step() }
                usePrepared("INSERT INTO library_collection_member(collectionId,gameId,identityLinkRevision,present,revision) " +
                    "SELECT ?,gameId,1,0,1 FROM game_identity WHERE gameId LIKE '20000000-0000-0000-0000-%'") {
                    it.bindText(1, id.toString()); it.step()
                }
            }
            meta = store.assetTransaction { current -> current }
            val beforeClock = store.assetTransaction { LibraryCollectionEpoch.current(this) }
            val beforeCount = store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM library_collection_member WHERE collectionId=?") {
                    it.bindText(1, id.toString()); check(it.step()); it.getLong(0)
                }
            }
            assertEquals(100000L, beforeCount)
            val add = CollectionCommand(UUID.fromString(meta.generation), meta.epoch, UUID.randomUUID(), id,
                CollectionAction.MEMBER, 0, 2000, gameId = game.first, identityLinkRevision = game.second, present = true)
            assertEquals(CollectionWrite.Capacity, api.execute(add))
            assertEquals(meta, store.assetTransaction { current -> current })
            assertEquals(beforeClock, store.assetTransaction { LibraryCollectionEpoch.current(this) })
            assertEquals(100000L, store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM library_collection_member WHERE collectionId=?") {
                    it.bindText(1, id.toString()); check(it.step()); it.getLong(0)
                }
            })
            val existing = add.copy(operationId = UUID.randomUUID(), expectedRevision = 1,
                gameId = UUID.fromString("20000000-0000-0000-0000-000000000000"),
                identityLinkRevision = 1, present = false)
            assertTrue("retained pair reaffirmation needs no new capacity", api.execute(existing) is CollectionWrite.Durable)
        }
    }
}
