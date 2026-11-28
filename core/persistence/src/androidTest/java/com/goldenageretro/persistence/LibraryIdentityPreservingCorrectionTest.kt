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
 * SEARCH-AND-IDENTIFICATION requires that a user may correct a classification later "without
 * losing favorites, history or art assignments tied to stable identity". These cases hold the
 * durable half of that promise: a game keeps its identity across a republished browse generation,
 * the user's explicit choices survive with it, and the counts that describe the new generation
 * agree with the choices that were carried forward.
 */
@RunWith(AndroidJUnit4::class)
class LibraryIdentityPreservingCorrectionTest {
    @Test fun explicitChoicesAndIdentitySurviveARepublishedBrowseGeneration() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val first = single(fixture)
            set(fixture, first, GameStateField.Favorite, true)
            set(fixture, first, GameStateField.Hidden, true)
            val identityBefore = identity(fixture, first)
            val epochBefore = fixture.store.assetTransaction { LibraryGameStateEpoch.current(this) }

            val head = fixture.store.assetTransaction { LibraryBrowseQueries.head(this)!!.browseId }
            assertTrue("$head", LibraryBrowseProgress.forStore(fixture.store, "en-US").publish()
                is LibraryBrowseResult.Published)
            val republished = fixture.store.assetTransaction {
                LibraryBrowseQueries.head(this)!!.browseId
            }

            // A republished generation must not invent a new game or reset the user's choices.
            val after = single(fixture, LibraryBrowseScope.LOCAL_HIDDEN)
            assertEquals("stable identity", first, after)
            assertEquals("identity row unchanged", identityBefore, identity(fixture, first))
            assertEquals("choices are not a browse artefact", true to true, choices(fixture, first))
            assertEquals("republishing is not a user action", epochBefore,
                fixture.store.assetTransaction { LibraryGameStateEpoch.current(this) })

            fixture.store.assetTransaction {
                val visible = LibraryBrowseFilteredCounts.read(this, republished, null,
                    LibraryBrowseScope.LIBRARY_VISIBLE)
                val hidden = LibraryBrowseFilteredCounts.read(this, republished, null,
                    LibraryBrowseScope.LOCAL_HIDDEN)
                val favorites = LibraryBrowseFilteredCounts.read(this, republished, null,
                    LibraryBrowseScope.LOCAL_FAVORITES)
                assertEquals("carried-forward hide still applies", 0L, visible.selected)
                assertEquals(1L, hidden.selected)
                assertEquals(1L, favorites.selected)
                assertEquals(0L, visible.invalid)
            }
        }
    }

    @Test fun aRepublishedGenerationCountsTheCarriedChoicesFromItsOwnProjection() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val game = single(fixture)
            set(fixture, game, GameStateField.Favorite, true)
            assertTrue(LibraryBrowseProgress.forStore(fixture.store, "en-US").publish()
                is LibraryBrowseResult.Published)
            fixture.store.assetTransaction {
                val id = LibraryBrowseQueries.head(this)!!.browseId
                // The new generation must project its own counts, not inherit the old head's.
                val projected = LibraryBrowseFilteredCounts.projected(this, id, null,
                    LibraryBrowseScope.LOCAL_FAVORITES)
                assertNotNull("republished generation must be projected", projected)
                assertEquals(LibraryBrowseFilteredCounts.exact(this, id, null,
                    LibraryBrowseScope.LOCAL_FAVORITES), projected)
                assertEquals(1L, projected!!.selected)
            }
        }
    }

    @Test fun aManualPlatformCorrectionIsRecordedWithoutDisturbingChoices() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val game = single(fixture)
            set(fixture, game, GameStateField.Favorite, true)
            val before = choices(fixture, game)
            val epochBefore = fixture.store.assetTransaction { LibraryGameStateEpoch.current(this) }
            val root = fixture.store.assetTransaction {
                usePrepared("SELECT rootId FROM library_root LIMIT 1") {
                    assertTrue(it.step()); UUID.fromString(it.getText(0))
                }
            }
            val result = record(fixture, root, "psx")
            // Recording user evidence is never a state edit, whatever the mapping layer decides.
            assertTrue("$result", result is ManualMappingResult.Recorded)
            assertEquals("correction must not touch choices", before, choices(fixture, game))
            assertEquals("correction must not advance the guarded clock", epochBefore,
                fixture.store.assetTransaction { LibraryGameStateEpoch.current(this) })
        }
    }

    @Test fun aPlatformCorrectionReclassifiesTheGameAndKeepsItsIdentityAndChoices() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publish(fixture)
            val game = single(fixture)
            set(fixture, game, GameStateField.Favorite, true)
            val identityBefore = identity(fixture, game)
            val root = fixture.store.assetTransaction {
                usePrepared("SELECT rootId FROM library_root LIMIT 1") {
                    assertTrue(it.step()); UUID.fromString(it.getText(0))
                }
            }
            // A correction may only name a platform the registry actually knows.
            fixture.store.assetTransaction { execSQL("INSERT INTO platform VALUES ('psx',1)") }
            assertTrue(record(fixture, root, "psx") is ManualMappingResult.Recorded)
            val sourceBefore = sourceBuild(fixture)

            publish(fixture)

            // A correction can only reach entries if the source projection was actually re-derived.
            assertNotEquals("re-derivation must happen for a correction to apply",
                sourceBefore, sourceBuild(fixture))

            assertEquals("identity must survive a correction", identityBefore, identity(fixture, game))
            assertEquals("favorite must survive a correction", true to null, choices(fixture, game))
            assertEquals("the corrected game is the same game", game, single(fixture))
            val platform = fixture.store.assetTransaction {
                val head = LibraryBrowseQueries.head(this)!!.browseId
                usePrepared("SELECT platformId FROM library_browse_entry WHERE browseId=? AND gameId=?") {
                    it.bindText(1, head); it.bindText(2, game.toString())
                    assertTrue(it.step()); if (it.isNull(0)) null else it.getText(0)
                }
            }
            assertEquals("the recorded correction must reach the published entry", "psx", platform)
            fixture.store.assetTransaction {
                val head = LibraryBrowseQueries.head(this)!!.browseId
                assertEquals(1L, LibraryBrowseFilteredCounts.read(this, head, null,
                    LibraryBrowseScope.LOCAL_FAVORITES).selected)
                assertEquals("a corrected game is no longer unresolved", 0L,
                    LibraryBrowseFilteredCounts.read(this, head, null,
                        LibraryBrowseScope.LIBRARY_UNRESOLVED).selected)
            }
        }
    }

    private suspend fun record(fixture: LibraryScanFixture, root: UUID, platformId: String) =
        ManualMappings(fixture.store, fixture.store.snapshot().generation).record(ManualMappingChange(
            operationId = UUID.randomUUID(), mappingId = UUID.randomUUID(),
            sourceRootId = root, scope = ManualMappingScope.Root,
            scopeTargetDigest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(root.toString().toByteArray()).joinToString("") { "%02x".format(it) },
            contentSetId = null, ancestorDocumentId = null,
            selectedPlatformId = platformId, expectedRevision = null))

    private suspend fun sourceBuild(fixture: LibraryScanFixture): String =
        fixture.store.assetTransaction {
            val head = LibraryBrowseQueries.head(this)!!.browseId
            LibraryBrowseQueries.read(this, UUID.fromString(head))!!.sourceBuildId
        }

    private suspend fun identity(fixture: LibraryScanFixture, game: UUID): List<String> =
        fixture.store.assetTransaction {
            usePrepared("SELECT kind,canonicalGameId,linkRevision,tombstoned FROM game_identity WHERE gameId=?") {
                it.bindText(1, game.toString()); assertTrue(it.step())
                listOf(it.getText(0), if (it.isNull(1)) "null" else it.getText(1),
                    it.getLong(2).toString(), it.getLong(3).toString())
            }
        }

    private suspend fun choices(fixture: LibraryScanFixture, game: UUID): Pair<Boolean?, Boolean?> =
        fixture.store.assetTransaction {
            usePrepared("SELECT favorite,hidden FROM library_game_state WHERE gameId=?") {
                it.bindText(1, game.toString())
                if (!it.step()) null to null
                else (if (it.isNull(0)) null else it.getLong(0) == 1L) to
                    (if (it.isNull(1)) null else it.getLong(1) == 1L)
            }
        }

    private suspend fun single(fixture: LibraryScanFixture,
        scope: LibraryBrowseScope = LibraryBrowseScope.SOURCE_ALL): UUID {
        val reader = LibraryBrowseReader.forStore(fixture.store, "en-US")
        val page = if (scope == LibraryBrowseScope.SOURCE_ALL) reader.begin()
            else reader.beginFiltered(scope, null, null)
        assertTrue("$page", page is LibraryBrowseRead.Page)
        return (page as LibraryBrowseRead.Page).cards.single().gameId
    }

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
        assertTrue("$field=$value", fixture.store.setGameState(GameStateSet(snapshot.generation,
            snapshot.epoch, UUID.randomUUID(), game, field, link, expected, value))
            is GameStateWrite.Durable)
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
