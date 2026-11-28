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
 * Real disposable-store tests for unified library browse counts (baseline 301).
 * Tests source integrity, selected sums, shared canonical identity, choices, null truth,
 * collections, retained targets, and wholesale refusal on corruption.
 * AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryBrowseCountsTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val titles = LibraryBrowseTitles("en-US")

    @Test fun localProviderAndSharedIdentityTotalOnce() = withStore { f ->
        val store = f.store
        f.roots(1)
        scanAndMap(f, "snes")
        publishBrowse(f)

        val localGames = rows(store, "SELECT gameId FROM library_browse_entry WHERE browseId=" +
            "(SELECT browseId FROM library_browse_head WHERE scopeKind='local_library') ORDER BY gameId")
        assertTrue(localGames.isNotEmpty())
        val localGameId = UUID.fromString(localGames[0][0]!!)

        val source = UUID.randomUUID()
        val configured = configure(store, source)

        // 1. Shared game: add provider target to the existing local game via ProviderAction.Observe with actual local link
        val link = link(store, localGameId)
        val observation = ProviderObservation(UUID.randomUUID(), localGameId, link, "item-shared", "Shared Title",
            AndroidGameLocator("games.local", "games.local.Main", 0), 0)
        val observedShared = write(store, ProviderAction.Observe(source, configured.revision, listOf(observation)))
        assertTrue(observedShared.revision > 0)

        // 2. Pure provider game
        val providerOnlyId = UUID.randomUUID()
        val providerTarget = birthTarget("Provider Pure Title")
        val admittedProvider = write(store, admit(source, configured.revision, providerOnlyId, "group-pure", 0, 0, listOf(providerTarget)))
        assertTrue(admittedProvider.revision > 0)

        val published = publisher(store).publish() as UnifiedLibraryPublication.Published
        val totalExpected = (localGames.size + 1).toLong()
        assertEquals(totalExpected, published.gameCount)

        val viewPin = pin(store)
        val totals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(totalExpected, totals.games)
    }

    @Test fun canonicalFavoriteHideAndExplicitFalseReset() = withStore { f ->
        val store = f.store
        f.roots(1)
        publishSource(f)
        publishBrowse(f)

        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val providerId1 = UUID.randomUUID()
        val providerId2 = UUID.randomUUID()
        write(store, admit(source, configured.revision, providerId1, "group-1", 0, 0, listOf(birthTarget("Game 1"))))
        write(store, admit(source, configured.revision, providerId2, "group-2", 0, 0, listOf(birthTarget("Game 2"))))

        publisher(store).publish()
        val viewPin = pin(store)

        // Set favorite on game 1
        setGameState(store, providerId1, GameStateField.Favorite, true)
        val favTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.FAVORITES, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(1L, favTotals.games)

        // Set hidden on game 2
        setGameState(store, providerId2, GameStateField.Hidden, true)
        val hiddenTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.HIDDEN, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(1L, hiddenTotals.games)

        val visibleTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.LIBRARY_VISIBLE, UnifiedLibrarySelector.All, null) {}
        }
        val allTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(allTotals.games - 1L, visibleTotals.games)

        // Reset favorite to false (explicit false choice)
        setGameState(store, providerId1, GameStateField.Favorite, false)
        val resetFavTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.FAVORITES, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(0L, resetFavTotals.games)
    }

    @Test fun providerKindVersusRetroPlatformExactKeys() = withStore { f ->
        val store = f.store
        f.roots(1)
        scanAndMap(f, "snes")
        publishBrowse(f)

        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val providerGameId = UUID.randomUUID()
        write(store, admit(source, configured.revision, providerGameId, "group-prov", 0, 0, listOf(birthTarget("Prov Game"))))

        publisher(store).publish()
        val viewPin = pin(store)

        val platformRows = rows(store, "SELECT DISTINCT platformId FROM unified_library_entry WHERE origin='local' AND platformId IS NOT NULL")
        assertEquals("Local library must contain exactly the mapped platform", listOf(listOf("snes")), platformRows)
        val platformTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL,
                UnifiedLibrarySelector.RetroPlatform("snes"), null) {}
        }
        assertEquals(1L, platformTotals.games)

        val providerTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL,
                UnifiedLibrarySelector.ProviderKind(GameProviderKind.ANDROID), null) {}
        }
        assertEquals(1L, providerTotals.games)
    }

    @Test fun hiddenUnavailableAndUnresolvedNullTruth() = withStore { f ->
        val store = f.store
        f.roots(1)
        publishSource(f)
        publishBrowse(f)

        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val providerOnlyId = UUID.randomUUID()
        write(store, admit(source, configured.revision, providerOnlyId, "group-prov", 0, 0, listOf(birthTarget("Prov Game"))))

        publisher(store).publish()
        val viewPin = pin(store)

        // Provider-only games with null ROM fields never count as unavailable or unresolved
        val providerOnlyTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL,
                UnifiedLibrarySelector.ProviderKind(GameProviderKind.ANDROID), null) {}
        }
        assertEquals(1L, providerOnlyTotals.games)
        assertEquals(0L, providerOnlyTotals.unavailable)
        assertEquals(0L, providerOnlyTotals.unresolvedLocal)

        // Whole library check
        val allTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(2L, allTotals.games)
        assertEquals(0L, allTotals.unavailable)
        assertEquals(1L, allTotals.unresolvedLocal)
    }

    @Test fun sameTitleDistinctUUIDs() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val g1 = UUID.randomUUID()
        val g2 = UUID.randomUUID()
        write(store, admit(source, configured.revision, g1, "group-1", 0, 0, listOf(birthTarget("Same Title"))))
        write(store, admit(source, configured.revision, g2, "group-2", 0, 0, listOf(birthTarget("Same Title"))))

        publisher(store).publish()
        val viewPin = pin(store)

        val totals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(2L, totals.games)
    }

    @Test fun collectionExactMembership() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game1 = UUID.randomUUID()
        val game2 = UUID.randomUUID()
        val game3 = UUID.randomUUID()

        write(store, admit(source, configured.revision, game1, "group-1", 0, 0, listOf(birthTarget("G1"))))
        write(store, admit(source, configured.revision, game2, "group-2", 0, 0, listOf(birthTarget("G2"))))
        write(store, admit(source, configured.revision, game3, "group-3", 0, 0, listOf(birthTarget("G3"))))

        publisher(store).publish()

        val collId = UUID.randomUUID()
        createCollection(store, collId, "Hits")
        addMember(store, collId, game1)
        addMember(store, collId, game2)

        val selector = LibraryCollectionSelector(collId)
        val viewPin = pin(store, collection = selector)

        val collTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, selector) {}
        }
        assertEquals(2L, collTotals.games)

        val emptyCollId = UUID.randomUUID()
        createCollection(store, emptyCollId, "Empty")
        val emptySelector = LibraryCollectionSelector(emptyCollId)
        val emptyPin = pin(store, collection = emptySelector)
        val emptyTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, emptyPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, emptySelector) {}
        }
        assertEquals(0L, emptyTotals.games)
    }

    @Test fun localRootRemovedWhileRetainedProviderTargetKeepsTitle() = withStore { f ->
        val store = f.store
        f.roots(1)
        publishSource(f)
        publishBrowse(f)

        val localGames = rows(store, "SELECT gameId FROM library_browse_entry ORDER BY gameId")
        val targetGameId = UUID.fromString(localGames[0][0]!!)

        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val targetId = UUID.randomUUID()
        val linkRev = link(store, targetGameId)
        val observation = ProviderObservation(targetId, targetGameId, linkRev, "item-$targetId", "Retained Target",
            AndroidGameLocator("games.sample", "games.sample.Main", 0), 0)
        write(store, ProviderAction.Observe(source, configured.revision, listOf(observation)))

        publisher(store).publish()
        val viewPin = pin(store)

        // Mark local root availability as 'removed' using controlled disposable damage
        damage(f, "library_root", "UPDATE library_root SET availability='removed'")
        val updated = rows(store, "SELECT availability FROM library_root")
        assertEquals("Root update prerequisite must be established", listOf(listOf("removed")), updated)

        val totals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }
        // Retained target keeps the game as an admitted member
        assertEquals(1L, totals.games)
        // Since localShown is false, unavailable and unresolvedLocal for that root become 0
        assertEquals(0L, totals.unavailable)
        assertEquals(0L, totals.unresolvedLocal)

        // Discriminating regression: republish when local root is removed; origin becomes provider for local_library identity
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        val repubPin = pin(store)
        val repubTotals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, repubPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(1L, repubTotals.games)
        assertEquals(0L, repubTotals.unavailable)
        assertEquals(0L, repubTotals.unresolvedLocal)
    }

    @Test fun sourceAndSelectedSums() = withStore { f ->
        val store = f.store
        f.roots(1)
        publishSource(f)
        publishBrowse(f)

        val source = UUID.randomUUID()
        val configured = configure(store, source)
        write(store, admit(source, configured.revision, UUID.randomUUID(), "group-s", 0, 0, listOf(birthTarget("P1"))))

        val published = publisher(store).publish() as UnifiedLibraryPublication.Published
        val viewPin = pin(store)

        assertEquals(published.gameCount, viewPin.build.gameCount)
        assertEquals(published.gameCount, viewPin.build.localCount + viewPin.build.providerOnlyCount)

        val totals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
        }
        assertEquals(published.gameCount, totals.games)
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

        // Deliberately corrupt choice for game 2 (hidden = 7 is invalid integer enum)
        setGameState(store, game2, GameStateField.Hidden, true)
        damage(f, "library_game_state", "UPDATE library_game_state SET hidden=7 WHERE gameId='${game2}'")
        val damaged = rows(store, "SELECT hidden FROM library_game_state WHERE gameId=?", game2.toString())
        assertEquals("Damage prerequisite must be established", listOf(listOf("7")), damaged)

        // Querying for a selector or scope that excludes game 2 must still refuse wholesale
        try {
            store.assetTransaction {
                UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.FAVORITES,
                    UnifiedLibrarySelector.RetroPlatform("nonexistent"), null) {}
            }
            fail("Expected ObservedOutcomeInvalid on corrupted state")
        } catch (_: ObservedOutcomeInvalid) {}
    }

    @Test fun declaredBindingsForSelectorPlusCollectionZeroLegitimateMatches() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        write(store, admit(source, configured.revision, UUID.randomUUID(), "group-z", 0, 0, listOf(birthTarget("Z"))))

        publisher(store).publish()

        val collId = UUID.randomUUID()
        createCollection(store, collId, "Empty")
        val selector = LibraryCollectionSelector(collId)
        val viewPin = pin(store, collection = selector)

        val totals = store.assetTransaction {
            UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL,
                UnifiedLibrarySelector.RetroPlatform("nonexistent"), selector) {}
        }
        assertEquals(0L, totals.games)
        assertEquals(0L, totals.unavailable)
        assertEquals(0L, totals.unresolvedLocal)
    }

    @Test fun excludedRowBadTitleOriginRefusesWhole() = withStore { f ->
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

        // Corrupt titleOrigin on game 2 using controlled disposable damage
        damage(f, "unified_library_entry", "UPDATE unified_library_entry SET titleOrigin='bad-origin' WHERE gameId='$game2'")
        val damaged = rows(store, "SELECT titleOrigin FROM unified_library_entry WHERE gameId=?", game2.toString())
        assertEquals("Damage prerequisite must be established", listOf(listOf("bad-origin")), damaged)

        // Querying for a selector that excludes game 2 must still refuse wholesale
        try {
            store.assetTransaction {
                UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL,
                    UnifiedLibrarySelector.RetroPlatform("nonexistent"), null) {}
            }
            fail("Expected ObservedOutcomeInvalid on bad titleOrigin")
        } catch (_: ObservedOutcomeInvalid) {}
    }

    @Test fun excludedRowBalancedWrongPerGameKindCountsRefusesWhole() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game1 = UUID.randomUUID()
        val game2 = UUID.randomUUID()
        write(store, admit(source, configured.revision, game1, "group-1", 0, 0, listOf(birthTarget("G1"))))
        write(store, admit(source, configured.revision, game2, "group-2", 0, 0, listOf(birthTarget("G2"))))

        publisher(store).publish()
        val viewPin = pin(store)

        // Balanced redistribution: set game1 providerKindCount = 2, game2 providerKindCount = 0.
        // Global providerKindCount remains 2, but per-game kind counts do not match unified_library_kind rows.
        damage(f, "unified_library_entry", "UPDATE unified_library_entry SET providerKindCount=2 WHERE gameId='$game1'")
        damage(f, "unified_library_entry", "UPDATE unified_library_entry SET providerKindCount=0 WHERE gameId='$game2'")
        val damaged = rows(store, "SELECT providerKindCount FROM unified_library_entry WHERE gameId IN (?, ?) ORDER BY gameId", game1.toString(), game2.toString())
        assertEquals("Damage prerequisite must be established", listOf(listOf("2"), listOf("0")).sortedBy { it[0] }, damaged.sortedBy { it[0] })

        try {
            store.assetTransaction {
                UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null) {}
            }
            fail("Expected ObservedOutcomeInvalid on balanced wrong per-game kind counts")
        } catch (_: ObservedOutcomeInvalid) {}
    }

    @Test fun excludedRowBadBirthTypingOrNullabilityRefusesWhole() = withStore { f ->
        val store = f.store
        val source = UUID.randomUUID()
        val configured = configure(store, source)
        val game1 = UUID.randomUUID()
        val game2 = UUID.randomUUID()
        write(store, admit(source, configured.revision, game1, "group-1", 0, 0, listOf(birthTarget("G1"))))
        write(store, admit(source, configured.revision, game2, "group-2", 0, 0, listOf(birthTarget("G2"))))

        publisher(store).publish()
        val viewPin = pin(store)

        // Corrupt birth record for game 2 (negative birthRevision) using controlled disposable damage
        damage(f, "game_library_birth", "UPDATE game_library_birth SET birthRevision=-1 WHERE gameId='$game2'")
        val damaged = rows(store, "SELECT birthRevision FROM game_library_birth WHERE gameId=?", game2.toString())
        assertEquals("Damage prerequisite must be established", listOf(listOf("-1")), damaged)

        try {
            store.assetTransaction {
                UnifiedLibraryBrowseCounts.read(this, viewPin, UnifiedLibraryChoiceScope.SOURCE_ALL,
                    UnifiedLibrarySelector.RetroPlatform("nonexistent"), null) {}
            }
            fail("Expected ObservedOutcomeInvalid on bad birth typing")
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

    private suspend fun createCollection(store: DurableStore, id: UUID, name: String): CollectionWrite.Durable {
        val snap = store.snapshot()
        val cmd = CollectionCommand(snap.generation, snap.epoch, UUID.randomUUID(), id, CollectionAction.CREATE, 0, 1000, name, 0, null, null, null, null)
        return LibraryCollections.forTesting(store).execute(cmd) as CollectionWrite.Durable
    }

    private suspend fun addMember(store: DurableStore, collectionId: UUID, gameId: UUID): CollectionWrite.Durable {
        val snap = store.snapshot()
        val link = link(store, gameId)
        val cmd = CollectionCommand(snap.generation, snap.epoch, UUID.randomUUID(), collectionId, CollectionAction.MEMBER, 0, 1000, null, null, null, gameId, link, true)
        return LibraryCollections.forTesting(store).execute(cmd) as CollectionWrite.Durable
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
