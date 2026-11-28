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
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real disposable-store tests for unified library browse groups (baseline 301).
 * Tests independent selection/collection narrowing, only positive selected groups,
 * 512 acceptance and 513 group boundary wholesale rejection, deterministic games DESC then category
 * (RetroPlatform=1, ProviderKind=2, UnresolvedLocal=3) then exact wire unsigned BINARY sorting,
 * distinct provider kinds vs retro platform keys, null retro group truth, and exact Totals equality.
 * AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryBrowseGroupsTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val titles = LibraryBrowseTitles("en-US")

    @Test fun groupsIndependentlyNarrowExactSelectorCollectionAndCurrentChoices() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)

        val game1 = UUID.randomUUID()
        val game2 = UUID.randomUUID()
        write(store, admit(source, configured.revision, game1, "group-1", 0, 0, listOf(birthTarget("Game 1"))))
        write(store, admit(source, configured.revision, game2, "group-2", 0, 0, listOf(birthTarget("Game 2"))))

        publisher(store).publish()
        val viewPin = pin(store)

        // All selector returns provider groups with positive games
        val allGroups = store.assetTransaction {
            UnifiedLibraryBrowseGroupsReader.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(1, allGroups.groups.size)
        assertEquals(UnifiedLibrarySelector.ProviderKind(GameProviderKind.ANDROID), allGroups.groups[0].selector)
        assertEquals(2L, allGroups.groups[0].games)

        // Hide game 1 -> Library visible scope has 1 game in the group
        setGameState(store, game1, GameStateField.Hidden, true)
        val visibleGroups = store.assetTransaction {
            UnifiedLibraryBrowseGroupsReader.read(this, viewPin, UnifiedLibraryChoiceScope.LIBRARY_VISIBLE, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(1, visibleGroups.groups.size)
        assertEquals(1L, visibleGroups.groups[0].games)
    }

    @Test fun onlyPositiveSelectedGroups() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)

        val game1 = UUID.randomUUID()
        write(store, admit(source, configured.revision, game1, "group-1", 0, 0, listOf(birthTarget("Game 1"))))

        publisher(store).publish()
        val viewPin = pin(store)

        // Under FAVORITES scope when no games are favorited, 0 groups are emitted
        val favGroups = store.assetTransaction {
            UnifiedLibraryBrowseGroupsReader.read(this, viewPin, UnifiedLibraryChoiceScope.FAVORITES, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(0, favGroups.groups.size)
        assertEquals(0L, favGroups.totals.games)
    }

    @Test fun deterministicGamesDescThenCategoryThenWireUnsignedBinaryOrdering() = withStore { f ->
        val store = f.store
        val dataBytes = "game.bin\n".toByteArray()
        f.extraDescriptors = mapOf(
            "game-b1.m3u" to dataBytes,
            "game-b2.m3u" to dataBytes,
            "game-c.m3u" to dataBytes,
            "game-a.m3u" to dataBytes
        )
        f.roots(1)
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation = {
                f.store.assetTransaction {
                    execSQL("INSERT OR IGNORE INTO platform (platformId, registryVersion) VALUES ('platform-a', 1)")
                    execSQL("INSERT OR IGNORE INTO platform (platformId, registryVersion) VALUES ('platform-b', 1)")
                    execSQL("INSERT OR IGNORE INTO platform (platformId, registryVersion) VALUES ('platform-c', 1)")
                }
                val candidates = f.currentCandidates()
                assertEquals(5, candidates.size)

                // Map candidates to platforms to establish deterministic multi-category, multi-group counts
                f.mapping(candidates[0], ManualMappingScope.ContentSet, "platform-b")
                f.mapping(candidates[1], ManualMappingScope.ContentSet, "platform-b")
                f.mapping(candidates[2], ManualMappingScope.ContentSet, "platform-c")
                f.mapping(candidates[3], ManualMappingScope.ContentSet, "platform-a")
                // candidates[4] left unmapped -> platform is null (UnresolvedLocal)

                LibraryPreparationCoordinator.forStore(store, verifier)
            }).scanGames())

        val action = (ScanActionMembership.forStore(store).active() as ScanActionMembershipResult.Found).action
        val writer = LibraryProjectionProgress.forTesting(store, projectionVersion = 2)
        try {
            var result = writer.begin(action.actionId)
            repeat(1000) {
                assertTrue("$result", result is LibraryProjectionResult.Found)
                val state = (result as LibraryProjectionResult.Found).state
                if (state.phase == "published") return@repeat
                result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
            }
        } finally { writer.close() }

        publishBrowse(f)

        // Add 1 provider game
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val providerGame = UUID.randomUUID()
        write(store, admit(source, configured.revision, providerGame, "group-prov", 0, 0, listOf(birthTarget("Prov Game"))))

        val published = publisher(store).publish() as UnifiedLibraryPublication.Published
        assertEquals(6L, published.gameCount)

        val viewPin = pin(store)
        val result = store.assetTransaction {
            UnifiedLibraryBrowseGroupsReader.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }

        // Expected deterministic ordering:
        // 1. platform-b: 2 games (games DESC primary sort)
        // For remaining 1-game ties: Category 1 (RetroPlatform) < Category 2 (ProviderKind) < Category 3 (UnresolvedLocal)
        // Within Category 1: unsigned wire BINARY "platform-a" < "platform-c"
        // 2. platform-a: 1 game (Category 1, wire binary first)
        // 3. platform-c: 1 game (Category 1, wire binary second)
        // 4. ProviderKind(ANDROID): 1 game (Category 2)
        // 5. UnresolvedLocal: 1 game (Category 3)
        assertEquals(5, result.groups.size)

        assertEquals(UnifiedLibrarySelector.RetroPlatform("platform-b"), result.groups[0].selector)
        assertEquals(2L, result.groups[0].games)

        assertEquals(UnifiedLibrarySelector.RetroPlatform("platform-a"), result.groups[1].selector)
        assertEquals(1L, result.groups[1].games)

        assertEquals(UnifiedLibrarySelector.RetroPlatform("platform-c"), result.groups[2].selector)
        assertEquals(1L, result.groups[2].games)

        assertEquals(UnifiedLibrarySelector.ProviderKind(GameProviderKind.ANDROID), result.groups[3].selector)
        assertEquals(1L, result.groups[3].games)

        assertEquals(UnifiedLibrarySelector.UnresolvedLocal, result.groups[4].selector)
        assertEquals(1L, result.groups[4].games)
    }

    @Test fun registeredProviderKindGroupsRemainDistinctFromRetroPlatformKeys() = withStore { f ->
        val store = f.store
        f.roots(1)
        scanAndMap(f, "android-game")
        publishBrowse(f)

        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val providerGame = UUID.randomUUID()
        write(store, admit(source, configured.revision, providerGame, "group-prov", 0, 0, listOf(birthTarget("Android Game"))))

        val published = publisher(store).publish() as UnifiedLibraryPublication.Published
        assertEquals(2L, published.gameCount)

        val viewPin = pin(store)
        val result = store.assetTransaction {
            UnifiedLibraryBrowseGroupsReader.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }

        // Both groups must be emitted distinctly:
        // Group 0: Category 1: RetroPlatform("android-game"), games = 1
        // Group 1: Category 2: ProviderKind(GameProviderKind.ANDROID), games = 1
        assertEquals(2, result.groups.size)
        assertEquals(UnifiedLibrarySelector.RetroPlatform("android-game"), result.groups[0].selector)
        assertEquals(1L, result.groups[0].games)

        assertEquals(UnifiedLibrarySelector.ProviderKind(GameProviderKind.ANDROID), result.groups[1].selector)
        assertEquals(1L, result.groups[1].games)
    }

    @Test fun nullRetroGroupRepresentsUnresolvedLocalNotProviderOnlyGames() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)

        // Admitting a pure provider-only game (platformId is null for provider games)
        val providerId = UUID.randomUUID()
        write(store, admit(source, configured.revision, providerId, "group-p", 0, 0, listOf(birthTarget("Pure Prov"))))

        publisher(store).publish()
        val viewPin = pin(store)

        val result = store.assetTransaction {
            UnifiedLibraryBrowseGroupsReader.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }
        // Result must have ProviderKind group, NOT UnresolvedLocal!
        assertEquals(1, result.groups.size)
        assertEquals(UnifiedLibrarySelector.ProviderKind(GameProviderKind.ANDROID), result.groups[0].selector)
        assertTrue(result.groups.none { it.selector == UnifiedLibrarySelector.UnresolvedLocal })
    }

    @Test fun totalsMustEqualCountsReadExactResult() = withStore { f ->
        val store = f.store
        f.roots(1)
        publishSource(f)
        publishBrowse(f)

        val source = UUID.randomUUID()
        val configured = configure(store, source)
        write(store, admit(source, configured.revision, UUID.randomUUID(), "group-t", 0, 0, listOf(birthTarget("Game T"))))

        publisher(store).publish()
        val viewPin = pin(store)

        store.assetTransaction {
            val countsTotals = UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
            val groups = UnifiedLibraryBrowseGroupsReader.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
            assertEquals(countsTotals, groups.totals)
        }
    }

    @Test fun max512GroupsBoundarySucceedsAnd513OverflowRejectsWholesale() {
        val dataBytes = "game.bin\n".toByteArray()
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }

        // 1. Independent fresh store for exact 512 boundary acceptance
        withStore { f ->
            val store = f.store
            f.roots(1)
            f.extraDescriptors = (1..511).associate { i ->
                String.format("game-%04d.m3u", i) to dataBytes
            }
            assertEquals(LibraryScanStatus.PreparationFinished,
                f.controller(preparation = {
                    val candidates = f.currentCandidates()
                    assertEquals(512, candidates.size)
                    f.store.assetTransaction {
                        for (i in 0 until 512) {
                            val plat = String.format("plat-%04d", i)
                            execSQL("INSERT OR IGNORE INTO platform (platformId, registryVersion) VALUES ('$plat', 1)")
                        }
                    }
                    for (i in 0 until 512) {
                        val plat = String.format("plat-%04d", i)
                        f.mapping(candidates[i], ManualMappingScope.ContentSet, plat)
                    }
                    LibraryPreparationCoordinator.forStore(store, verifier)
                }).scanGames())

            val action512 = (ScanActionMembership.forStore(store).active() as ScanActionMembershipResult.Found).action
            projectBoundary(store, action512.actionId, 512)
            publishBrowse(f)

            val published512 = publisher(store).publish() as UnifiedLibraryPublication.Published
            assertEquals(512L, published512.gameCount)

            val viewPin512 = pin(store)
            val result512 = store.assetTransaction {
                UnifiedLibraryBrowseGroupsReader.read(this, viewPin512, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
            }
            assertEquals(512, result512.groups.size)
            assertEquals(512L, result512.totals.games)
        }

        // 2. Second independent fresh store for wholesale 513 overflow rejection
        withStore { f ->
            val store = f.store
            f.roots(1)
            f.extraDescriptors = (1..512).associate { i ->
                String.format("game-%04d.m3u", i) to dataBytes
            }
            assertEquals(LibraryScanStatus.PreparationFinished,
                f.controller(preparation = {
                    val candidates = f.currentCandidates()
                    assertEquals(513, candidates.size)
                    f.store.assetTransaction {
                        for (i in 0 until 513) {
                            val plat = String.format("plat-%04d", i)
                            execSQL("INSERT OR IGNORE INTO platform (platformId, registryVersion) VALUES ('$plat', 1)")
                        }
                    }
                    for (i in 0 until 513) {
                        val plat = String.format("plat-%04d", i)
                        f.mapping(candidates[i], ManualMappingScope.ContentSet, plat)
                    }
                    LibraryPreparationCoordinator.forStore(store, verifier)
                }).scanGames())

            val action513 = (ScanActionMembership.forStore(store).active() as ScanActionMembershipResult.Found).action
            projectBoundary(store, action513.actionId, 513)
            publishBrowse(f)

            val published513 = publisher(store).publish() as UnifiedLibraryPublication.Published
            assertEquals(513L, published513.gameCount)

            val viewPin513 = pin(store)
            try {
                store.assetTransaction {
                    UnifiedLibraryBrowseGroupsReader.read(this, viewPin513, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
                }
                fail("Expected ObservedOutcomeInvalid on 513 groups overflow")
            } catch (_: ObservedOutcomeInvalid) {}
        }
    }

    @Test fun corruptedChoiceRefusesWholeEvenWhenFilterExcludesRow() = withStore { f ->
        val store = f.store
        f.roots(1)
        publishSource(f)
        publishBrowse(f)

        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game1 = UUID.randomUUID()
        val game2 = UUID.randomUUID()
        write(store, admit(source, configured.revision, game1, "group-1", 0, 0, listOf(birthTarget("G1"))))
        write(store, admit(source, configured.revision, game2, "group-2", 0, 0, listOf(birthTarget("G2"))))

        publisher(store).publish()
        val viewPin = pin(store)

        // Corrupt choice for game 2 using controlled disposable damage
        setGameState(store, game2, GameStateField.Hidden, true)
        damage(f, "library_game_state", "UPDATE library_game_state SET hidden=7 WHERE gameId='${game2}'")
        val damaged = rows(store, "SELECT hidden FROM library_game_state WHERE gameId=?", game2.toString())
        assertEquals("Damage prerequisite must be established", listOf(listOf("7")), damaged)

        try {
            store.assetTransaction {
                UnifiedLibraryBrowseGroupsReader.read(this, viewPin, UnifiedLibraryChoiceScope.FAVORITES,
                    UnifiedLibrarySelector.RetroPlatform("nonexistent"), null) {}
            }
            fail("Expected ObservedOutcomeInvalid on corrupted choice")
        } catch (_: ObservedOutcomeInvalid) {}
    }

    // Fixture helper methods

    /** Controlled damage only in this disposable database; every exact trigger is restored before the write/read. */
    private fun damage(fixture: LibraryScanFixture, table: String, sql: String) {
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.name).path).use { db ->
            val guards = db.prepare("SELECT name,sql FROM sqlite_master WHERE type='trigger' AND tbl_name=?").use {
                it.bindText(1, table)
                buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
            }
            db.execSQL("PRAGMA foreign_keys=OFF")
            try {
                guards.forEach { (name, _) -> db.execSQL("DROP TRIGGER \"$name\"") }
                db.execSQL(sql)
            } finally {
                // The live store may already have put a missing guard back (found October 15, 2026: "trigger ... already
                // exists"); the exact original replaces whatever stands there.
                guards.forEach { (name, definition) -> db.execSQL("DROP TRIGGER IF EXISTS \"$name\""); db.execSQL(definition) }
            }
        }
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking {
        withLibraryScanFixture(test)
    }

    private fun publisher(store: DurableStore) = UnifiedLibraryPublicationProgress.forStore(store, "en-US")

    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 1000): ProviderWrite.Durable {
        val meta = store.assetTransaction { it }
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), at, action)) as ProviderWrite.Durable
    }

    private suspend fun configure(store: DurableStore, source: UUID): ProviderWrite.Durable = write(store,
        ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID, "Android profile"), 0))

    private fun admit(source: UUID, configuration: Long, game: UUID, group: String, binding: Long, link: Long,
        targets: List<ProviderBirthTarget>) = ProviderAction.Admit(source, configuration, game, group, binding, link, targets)

    private fun birthTarget(label: String, activity: String = "games.sample.Main"): ProviderBirthTarget {
        val target = UUID.randomUUID()
        return ProviderBirthTarget(target, "item-$target", label, AndroidGameLocator("games.sample", activity, 0), 0)
    }

    private suspend fun scanAndMap(f: LibraryScanFixture, platform: String? = null) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation = {
                if (platform != null) {
                    f.store.assetTransaction {
                        execSQL("INSERT OR IGNORE INTO platform (platformId, registryVersion) VALUES ('$platform', 1)")
                    }
                    val candidates = f.currentCandidates()
                    assertTrue(candidates.isNotEmpty())
                    f.mapping(candidates[0], ManualMappingScope.ContentSet, platform)
                }
                LibraryPreparationCoordinator.forStore(f.store, verifier)
            }).scanGames())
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

    private suspend fun projectBoundary(store: DurableStore, actionId: UUID, expectedDescriptors: Int) {
        val writer = LibraryProjectionProgress.forTesting(store, projectionVersion = 2)
        try {
            var result = writer.begin(actionId)
            val maxIterations = expectedDescriptors * 8 + 128
            var initialBuildId: String? = null
            var lastRevision = -1L

            for (step in 0 until maxIterations) {
                assertTrue("Expected Found at step $step, got: $result", result is LibraryProjectionResult.Found)
                val state = (result as LibraryProjectionResult.Found).state
                if (initialBuildId == null) {
                    initialBuildId = state.buildId
                } else {
                    assertEquals("Exact same buildId required across projection steps", initialBuildId, state.buildId)
                }
                assertTrue("Monotonic revision progression required: last=$lastRevision, current=${state.buildRevision}", state.buildRevision > lastRevision)
                lastRevision = state.buildRevision

                if (state.phase == "published") return

                result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
            }
            fail("Projection did not reach 'published' within $maxIterations steps; last state: $result")
        } finally {
            writer.close()
        }
    }

    private suspend fun publishSource(f: LibraryScanFixture) = scanAndMap(f, null)

    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }

    private suspend fun link(store: DurableStore, game: UUID): Long = store.assetTransaction {
        usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
            it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
        }
    }

    private suspend fun setGameState(store: DurableStore, gameId: UUID, field: GameStateField, value: Boolean?): GameStateWrite.Durable {
        val snap = store.snapshot()
        val link = link(store, gameId)
        val curRev = rows(store, "SELECT ${if (field == GameStateField.Favorite) "favoriteRevision" else "hiddenRevision"} FROM library_game_state WHERE gameId=?", gameId.toString()).singleOrNull()?.get(0)?.toLong() ?: 0L
        val cmd = GameStateSet(snap.generation, snap.epoch, UUID.randomUUID(), gameId, field, link, curRev, value)
        return store.setGameState(cmd) as GameStateWrite.Durable
    }

    private suspend fun pin(store: DurableStore, collection: LibraryCollectionSelector? = null): UnifiedLibraryViewPin =
        store.assetTransaction { meta ->
            checkNotNull(UnifiedLibraryViewAuthority.read(this, meta, titles, collection))
        }

    private suspend fun rows(store: DurableStore, sql: String, vararg args: String): List<List<String?>> =
        store.assetTransaction {
            usePrepared(sql) { s ->
                args.forEachIndexed { index, value -> s.bindText(index + 1, value) }
                buildList {
                    while (s.step()) add((0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) })
                }
            }
        }
}
