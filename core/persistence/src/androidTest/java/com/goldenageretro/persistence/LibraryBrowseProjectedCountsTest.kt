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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The projected count path must never disagree with the exact joined aggregate, and must decline
 * itself whenever currentness cannot be proven. Every case here compares the two paths directly
 * rather than against a hand-computed number, so the projection cannot be graded by its own
 * arithmetic.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBrowseProjectedCountsTest {
    private val scopes = LibraryBrowseScope.values().toList()

    /** Scopes whose every subtotal is inside the recorded projection contract. */
    private val alwaysProjected = listOf(LibraryBrowseScope.SOURCE_ALL,
        LibraryBrowseScope.LIBRARY_VISIBLE, LibraryBrowseScope.LOCAL_FAVORITES,
        LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, LibraryBrowseScope.LOCAL_HIDDEN)

    @Test fun projectedTotalsMatchTheExactAggregateAfterEveryRealChoiceCombination() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val game = single(fixture)
            for (favorite in listOf(true, false, null)) for (hidden in listOf(true, false, null)) {
                set(fixture, game, GameStateField.Favorite, favorite)
                set(fixture, game, GameStateField.Hidden, hidden)
                fixture.store.assetTransaction {
                    val head = LibraryBrowseQueries.head(this)!!.browseId
                    for (scope in scopes) {
                        val label = "favorite=$favorite hidden=$hidden scope=$scope"
                        val projected = LibraryBrowseFilteredCounts.projected(this, head, null, scope)
                        if (scope in alwaysProjected) assertNotNull(label, projected)
                        // Whether or not the projection answers, the delivered read must be exact.
                        val delivered = LibraryBrowseFilteredCounts.read(this, head, null, scope)
                        if (projected != null) assertEquals(label, delivered, projected)
                        assertEquals(label, exactly(this, head, scope), delivered)
                    }
                }
            }
        }
    }

    @Test fun aChoiceEpochBehindTheGuardedClockFallsBackInsteadOfReportingStaleCounts() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val game = single(fixture)
            set(fixture, game, GameStateField.Favorite, true)
            val before = totals(fixture)
            fixture.store.assetTransaction {
                // Advance the guarded clock without the projection seeing it; the trigger fires.
                usePrepared("UPDATE library_game_state SET stateRevision=stateRevision+1," +
                    "favoriteRevision=favoriteRevision+1 WHERE gameId=?") {
                    it.bindText(1, game.toString()); it.step()
                }
            }
            fixture.store.assetTransaction {
                val head = LibraryBrowseQueries.head(this)!!.browseId
                for (scope in scopes) {
                    assertNull("$scope", LibraryBrowseFilteredCounts.projected(this, head, null, scope))
                }
            }
            // The exact path still answers, and the stale projected numbers are not what it returns.
            assertEquals(before, totals(fixture))
        }
    }

    @Test fun aHeadWithNoProjectedRowsUsesTheExactAggregate() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val expected = totals(fixture)
            fixture.store.assetTransaction {
                execSQL("DELETE FROM library_browse_choice_count")
            }
            fixture.store.assetTransaction {
                val head = LibraryBrowseQueries.head(this)!!.browseId
                for (scope in scopes) {
                    assertNull("$scope", LibraryBrowseFilteredCounts.projected(this, head, null, scope))
                }
            }
            assertEquals(expected, totals(fixture))
        }
    }

    @Test fun aProjectionDisagreeingWithThePublishedBuildIsNeverUsed() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val expected = totals(fixture)
            fixture.store.assetTransaction {
                execSQL("UPDATE library_browse_choice_count SET sourceCount=sourceCount+1 " +
                    "WHERE scopeKind='all'")
            }
            fixture.store.assetTransaction {
                val head = LibraryBrowseQueries.head(this)!!.browseId
                for (scope in scopes) {
                    assertNull("$scope", LibraryBrowseFilteredCounts.projected(this, head, null, scope))
                }
            }
            assertEquals(expected, totals(fixture))
        }
    }

    @Test fun anUnpublishedBuildIsNeverReadFromTheProjection() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val expected = totals(fixture)
            fixture.store.assetTransaction {
                execSQL("UPDATE library_browse_build SET phase='abandoned'")
            }
            fixture.store.assetTransaction {
                val head = LibraryBrowseQueries.head(this)!!.browseId
                for (scope in scopes) {
                    assertNull("$scope", LibraryBrowseFilteredCounts.projected(this, head, null, scope))
                }
            }
            assertEquals(expected, totals(fixture))
        }
    }

    @Test fun anUnknownBrowseIdentifierNeverProducesProjectedCounts() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            fixture.store.assetTransaction {
                for (id in listOf(UUID.randomUUID().toString(), "not-a-uuid", "")) {
                    assertNull(id, LibraryBrowseFilteredCounts.projected(
                        this, id, null, LibraryBrowseScope.LIBRARY_VISIBLE))
                }
            }
        }
    }

    @Test fun aMalformedProjectedRowStillRaisesInsteadOfSilentlyDegrading() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            fixture.store.assetTransaction {
                execSQL("UPDATE library_browse_choice_count SET favoriteCount=-1 WHERE scopeKind='all'")
            }
            val raised = runCatching {
                fixture.store.assetTransaction {
                    val head = LibraryBrowseQueries.head(this)!!.browseId
                    LibraryBrowseFilteredCounts.projected(this, head, null, LibraryBrowseScope.LOCAL_FAVORITES)
                }
            }
            assertTrue("corruption must surface", raised.isFailure)
        }
    }

    @Test fun hiddenGamesRemainReachableSoHidingIsNotAOneWayTrapdoor() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val game = single(fixture)
            set(fixture, game, GameStateField.Hidden, true)
            fixture.store.assetTransaction {
                val head = LibraryBrowseQueries.head(this)!!.browseId
                val visible = LibraryBrowseFilteredCounts.read(this, head, null,
                    LibraryBrowseScope.LIBRARY_VISIBLE)
                val hidden = LibraryBrowseFilteredCounts.read(this, head, null,
                    LibraryBrowseScope.LOCAL_HIDDEN)
                assertEquals(0L, visible.selected)
                assertEquals(1L, hidden.selected)
                assertEquals(visible.source, hidden.source)
            }
            // The hidden scope must also page the game back, not merely count it.
            val page = LibraryBrowseReader.forStore(fixture.store, "en-US")
                .beginFiltered(LibraryBrowseScope.LOCAL_HIDDEN, null, null)
            assertTrue("$page", page is LibraryBrowseRead.Page)
            assertEquals(game, (page as LibraryBrowseRead.Page).cards.single().gameId)
        }
    }

    @Test fun everyScopePagesExactlyTheGamesItsCountClaims() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val game = single(fixture)
            for (favorite in listOf(true, null)) for (hidden in listOf(true, null)) {
                set(fixture, game, GameStateField.Favorite, favorite)
                set(fixture, game, GameStateField.Hidden, hidden)
                for (scope in scopes) {
                    val expected = fixture.store.assetTransaction {
                        LibraryBrowseFilteredCounts.read(this,
                            LibraryBrowseQueries.head(this)!!.browseId, null, scope).selected
                    }
                    val page = LibraryBrowseReader.forStore(fixture.store, "en-US")
                        .beginFiltered(scope, null, null)
                    val label = "favorite=$favorite hidden=$hidden scope=$scope"
                    assertTrue(label, page is LibraryBrowseRead.Page)
                    assertEquals(label, expected, (page as LibraryBrowseRead.Page).cards.size.toLong())
                }
            }
        }
    }

    private suspend fun exactly(db: androidx.room.PooledConnection, head: String,
        scope: LibraryBrowseScope) = LibraryBrowseFilteredCounts.exact(db, head, null, scope)

    private suspend fun totals(fixture: LibraryScanFixture): List<LibraryBrowseFilteredCounts.Totals> =
        fixture.store.assetTransaction {
            val head = LibraryBrowseQueries.head(this)!!.browseId
            scopes.map { LibraryBrowseFilteredCounts.read(this, head, null, it) }
        }

    private suspend fun single(fixture: LibraryScanFixture): UUID =
        (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as LibraryBrowseRead.Page)
            .cards.single().gameId

    private suspend fun set(fixture: LibraryScanFixture, game: UUID, field: GameStateField,
        value: Boolean?) {
        val snapshot = fixture.store.snapshot()
        val link = fixture.store.assetTransaction {
            usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
                it.bindText(1, game.toString()); assertTrue(it.step()); it.getLong(0)
            }
        }
        val current = fixture.store.assetTransaction {
            usePrepared("SELECT favoriteRevision,hiddenRevision FROM library_game_state WHERE gameId=?") {
                it.bindText(1, game.toString())
                if (!it.step()) 0L to 0L else it.getLong(0) to it.getLong(1)
            }
        }
        val expected = if (field == GameStateField.Favorite) current.first else current.second
        val result = fixture.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch,
            UUID.randomUUID(), game, field, link, expected, value))
        assertTrue("$field=$value -> $result", result is GameStateWrite.Durable)
    }

    private suspend fun publish(fixture: LibraryScanFixture) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            fixture.controller(preparation = { LibraryPreparationCoordinator.forStore(fixture.store, verifier) }).scanGames())
        val action = (ScanActionMembership.forStore(fixture.store).active() as ScanActionMembershipResult.Found).action
        val source = LibraryProjectionProgress.forTesting(fixture.store, projectionVersion = 2)
        var result = source.begin(action.actionId)
        repeat(1000) {
            assertTrue("$result", result is LibraryProjectionResult.Found)
            val state = (result as LibraryProjectionResult.Found).state
            if (state.phase == "published") return@repeat
            result = source.advance(UUID.fromString(state.buildId), state.buildRevision)
        }
        assertTrue("$result", LibraryBrowseProgress.forStore(fixture.store, "en-US").publish()
            is LibraryBrowseResult.Published)
    }
}
