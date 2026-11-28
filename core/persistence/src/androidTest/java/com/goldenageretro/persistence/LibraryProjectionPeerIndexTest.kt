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
import androidx.room.execSQL
import androidx.sqlite.SQLiteStatement
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real production peer statements, not a separately corrected query oracle (baseline409). */
@RunWith(AndroidJUnit4::class)
class LibraryProjectionPeerIndexTest {
    @Test fun actualPeerStatementSearchesGameIndexBeforeSortingMatches() = runBlocking {
        withInputs(overlap = true) { f, _, state ->
            f.store.assetTransaction {
                val game = firstGame(this, state.buildId)
                val statements = mutableListOf<String>()
                // Forward every statement and every result to the genuine pooled connection.
                val observed = object : PooledConnection {
                    override suspend fun <R> usePrepared(sql: String, block: (SQLiteStatement) -> R): R {
                        statements += sql
                        return this@assetTransaction.usePrepared(sql, block)
                    }
                }
                val peers = LibraryProjectionQueries.peers(observed, state.buildId, game)
                assertEquals(2, peers.size)
                val sql = statements.single()
                val plan = usePrepared("EXPLAIN QUERY PLAN $sql") {
                    it.bindText(1, game); it.bindText(2, state.buildId)
                    buildList { while (it.step()) add(it.getText(3)) }
                }
                assertTrue("Per-game lookup must search the game index: $plan", plan.any {
                    it.startsWith("SEARCH library_projection_input") &&
                        "index_library_projection_input_gameId" in it && "gameId=?" in it
                })
                assertFalse("Build-wide ordering must not drive a per-game lookup: $plan", plan.any {
                    "sqlite_autoindex_library_projection_input_1" in it || it.startsWith("SCAN library_projection_input")
                })
            }
        }
    }

    @Test fun overlappingPeersKeepExactValuesOrderAndBuildIsolation() = runBlocking {
        withInputs(overlap = true) { f, progress, old ->
            val game = f.store.assetTransaction { firstGame(this, old.buildId) }
            val original = f.store.assetTransaction { LibraryProjectionQueries.peers(this, old.buildId, game) }
            assertEquals(2, original.size)
            var fresh = found(progress.restart(UUID.fromString(old.actionId), UUID.fromString(old.buildId), old.buildRevision))
            fresh = toInputs(progress, fresh)
            assertNotEquals(old.buildId, fresh.buildId)
            f.store.assetTransaction {
                val historical = LibraryProjectionQueries.peers(this, old.buildId, game)
                val current = LibraryProjectionQueries.peers(this, fresh.buildId, game)
                assertEquals(original, historical)
                assertEquals(original.map { it.copy(buildId = fresh.buildId) }, current)
                val keys = usePrepared("SELECT rootId,documentId FROM library_projection_input " +
                    "WHERE buildId=? AND gameId=? ORDER BY rootId,documentId") {
                    it.bindText(1, fresh.buildId); it.bindText(2, game)
                    buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
                }
                assertEquals(keys, current.map { it.rootId to it.documentId })
                assertEquals(keys.map { (root, document) -> LibraryProjectionQueries.input(this, fresh.buildId, root, document) }, current)
            }
            assertEquals(0L, f.count("library_projection_head"))
        }
    }

    @Test fun malformedAndOverflowPeersStillRefuseWithoutPublishing() = runBlocking {
        for (overflow in listOf(false, true)) withInputs(extra = if (overflow) 20 else 0) { f, _, state ->
            val settings = f.store.snapshot()
            f.store.assetTransaction {
                val game = firstGame(this, state.buildId)
                assertTrue(LibraryProjectionQueries.peers(this, state.buildId, game).isNotEmpty())
                if (overflow) {
                    usePrepared("UPDATE library_projection_input SET gameId=?,kind='bound',reason=NULL WHERE buildId=?") {
                        it.bindText(1, game); it.bindText(2, state.buildId); it.step()
                    }
                    val count = usePrepared("SELECT count(*) FROM library_projection_input WHERE buildId=? AND gameId=?") {
                        it.bindText(1, state.buildId); it.bindText(2, game); check(it.step()); it.getLong(0)
                    }
                    assertTrue(count > 17)
                } else {
                    usePrepared("UPDATE library_projection_input SET rootAvailabilityRevision=CAST(rootAvailabilityRevision AS BLOB) " +
                        "WHERE buildId=? AND gameId=?") {
                        it.bindText(1, state.buildId); it.bindText(2, game); it.step()
                    }
                }
                var refused = false
                try { LibraryProjectionQueries.peers(this, state.buildId, game) }
                catch (_: ObservedOutcomeInvalid) { refused = true }
                assertTrue("Invalid/over-cap rows must not become successful peers", refused)
            }
            assertEquals(settings, f.store.snapshot())
            assertEquals(0L, f.count("library_projection_head"))
            assertEquals(0L, f.count("library_projection_entry"))
        }
    }

    @Test fun missingRequiredIndexRefusesAndRollbackRetainsPriorState() = runBlocking {
        withInputs { f, _, state ->
            val settings = f.store.snapshot()
            val original = f.store.assetTransaction {
                LibraryProjectionQueries.peers(this, state.buildId, firstGame(this, state.buildId))
            }
            var failure: Exception? = null
            try {
                f.store.assetTransaction {
                    execSQL("DROP INDEX index_library_projection_input_gameId")
                    try { LibraryProjectionQueries.peers(this, state.buildId, requireNotNull(original.first().gameId)) }
                    catch (error: Exception) { failure = error }
                    // Always roll back this disposable schema probe, even on the original unpinned query.
                    throw RollbackIndexProbe()
                }
            } catch (_: RollbackIndexProbe) { }
            assertNotNull("Missing required index must refuse rather than fall back to a build scan", failure)
            assertTrue("Require the native missing-index failure, not an unrelated exception: $failure",
                failure?.message?.contains("no such index: index_library_projection_input_gameId") == true)
            f.store.assetTransaction {
                assertEquals(original, LibraryProjectionQueries.peers(this, state.buildId, requireNotNull(original.first().gameId)))
            }
            assertEquals(settings, f.store.snapshot())
            assertEquals(0L, f.count("library_projection_head"))
            assertEquals(0L, f.count("library_projection_entry"))
        }
    }

    private class RollbackIndexProbe : RuntimeException()

    private suspend fun firstGame(db: PooledConnection, build: String): String = db.usePrepared(
        "SELECT gameId FROM library_projection_input WHERE buildId=? AND kind='bound' ORDER BY rootId,documentId LIMIT 1"
    ) { it.bindText(1, build); check(it.step()); it.getText(0) }

    private suspend fun withInputs(overlap: Boolean = false, extra: Int = 0,
        test: suspend (LibraryScanFixture, LibraryProjectionProgress, LibraryProjectionBuildRow) -> Unit) {
        withLibraryScanFixture { f ->
            f.entryDisplayName = "game.rom"; f.overlap = overlap; f.extraOrdinaryDocuments = extra
            f.roots(if (overlap) 2 else 1)
            val verifier = RootScopeProofVerifier { first, second ->
                when (first.treeDocumentId to second.treeDocumentId) {
                    "root-0" to "root-1" -> RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
                    "root-1" to "root-0" -> RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
                    else -> error("Unexpected root proof")
                }
            }
            val status = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) }).scanGames()
            assertEquals(LibraryScanStatus.PreparationFinished, status)
            val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
            val progress = LibraryProjectionProgress.forStore(f.store)
            try { test(f, progress, toInputs(progress, found(progress.begin(action.actionId)))) }
            finally { progress.close() }
        }
    }

    private suspend fun toInputs(progress: LibraryProjectionProgress, initial: LibraryProjectionBuildRow): LibraryProjectionBuildRow {
        var state = initial
        repeat(300) {
            if (state.phase == "entries") return state
            state = found(progress.advance(UUID.fromString(state.buildId), state.buildRevision))
        }
        error("Input preparation did not finish")
    }

    private fun found(result: LibraryProjectionResult): LibraryProjectionBuildRow {
        assertTrue("Expected staged progress, got $result", result is LibraryProjectionResult.Found)
        return (result as LibraryProjectionResult.Found).state
    }
}
