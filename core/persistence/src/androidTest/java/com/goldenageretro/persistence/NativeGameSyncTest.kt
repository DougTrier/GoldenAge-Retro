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
import com.goldenageretro.persistence.providers.AndroidGameCandidate
import com.goldenageretro.persistence.providers.AndroidGameCatalog
import com.goldenageretro.persistence.providers.AndroidGameInventory
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-07.07 slice 1 (baseline 569): installed game-tagged apps reach the provider store through one Android source,
 * reading the same apps again writes nothing (INV-504), and no read ever removes a game. Each case uses its own
 * disposable store; results are read back with independent SQL.
 */
@RunWith(AndroidJUnit4::class)
class NativeGameSyncTest {
    @Test fun theFirstSyncConfiguresOneAndroidSourceAndImportsEachGame() = withStore { store ->
        val result = NativeGameSync.forTesting(store).sync(complete(PUZZLE to "Puzzle Quest", RACER to "Road Racer"))
        assertEquals(NativeGameSyncResult.Done(imported = 2, unchanged = 0, refused = 0, partial = false), result)
        assertEquals("one Android source", listOf(listOf(GameProviderKind.ANDROID.wire, "Android")),
            rows(store, "SELECT kind,label FROM game_provider_instance"))
        assertEquals("one binding per package and profile", listOf(listOf("2")),
            rows(store, "SELECT COUNT(*) FROM game_provider_library_binding"))
        assertEquals("each game keeps its observed title", listOf(listOf("Puzzle Quest"), listOf("Road Racer")),
            rows(store, "SELECT observedLabel FROM game_provider_target ORDER BY observedLabel"))
    }

    /** INV-504: an unchanged read writes no revision, receipt or row; the store is byte-for-byte the same. */
    @Test fun readingTheSameAppsAgainWritesNothing() = withStore { store ->
        val sync = NativeGameSync.forTesting(store)
        val apps = complete(PUZZLE to "Puzzle Quest", RACER to "Road Racer")
        sync.sync(apps)
        val before = meta(store); val state = everything(store)
        assertEquals(NativeGameSyncResult.Done(imported = 0, unchanged = 2, refused = 0, partial = false), sync.sync(apps))
        assertEquals("the store revision is unchanged", before, meta(store))
        assertEquals("no row or receipt was written", state, everything(store))
    }

    @Test fun aRenamedAppKeepsItsGameAndTakesTheNewTitle() = withStore { store ->
        val sync = NativeGameSync.forTesting(store)
        sync.sync(complete(PUZZLE to "Puzzle Quest"))
        val game = rows(store, "SELECT gameId FROM game_provider_library_binding").single().single()
        assertEquals(NativeGameSyncResult.Done(imported = 1, unchanged = 0, refused = 0, partial = false),
            sync.sync(complete(PUZZLE to "Puzzle Quest Deluxe")))
        assertEquals("the same canonical game", listOf(listOf(game)),
            rows(store, "SELECT gameId FROM game_provider_library_binding"))
        assertEquals("the new title", listOf(listOf("Puzzle Quest Deluxe")),
            rows(store, "SELECT observedLabel FROM game_provider_target"))
    }

    @Test fun anUnavailableReadChangesNothing() = withStore { store ->
        val before = meta(store); val state = everything(store)
        assertEquals(NativeGameSyncResult.Unavailable, NativeGameSync.forTesting(store).sync(AndroidGameInventory.Unavailable))
        assertEquals(before, meta(store)); assertEquals(state, everything(store))
    }

    @Test fun aPartialReadImportsWhatItReadAndRemovesNothing() = withStore { store ->
        val sync = NativeGameSync.forTesting(store)
        sync.sync(complete(PUZZLE to "Puzzle Quest", RACER to "Road Racer"))
        val state = everything(store)
        val partial = AndroidGameInventory.Partial(AndroidGameCatalog.collect(listOf(candidate(PUZZLE, "Puzzle Quest"))),
            unreadProfiles = 1, unreadActivities = 0)
        assertEquals(NativeGameSyncResult.Done(imported = 0, unchanged = 1, refused = 0, partial = true), sync.sync(partial))
        assertEquals("both games and their targets remain", state, everything(store))
    }

    @Test fun twoAndroidSourcesAreNeverGuessedBetween() = withStore { store ->
        configure(store, UUID.randomUUID()); configure(store, UUID.randomUUID())
        val before = meta(store); val state = everything(store)
        assertEquals(NativeGameSyncResult.SourceAmbiguous,
            NativeGameSync.forTesting(store).sync(complete(PUZZLE to "Puzzle Quest")))
        assertEquals(before, meta(store)); assertEquals(state, everything(store))
    }

    private fun withStore(test: suspend (DurableStore) -> Unit) = runBlocking { withLibraryScanFixture { test(it.store) } }

    private fun candidate(locator: AndroidGameLocator, title: String) = AndroidGameCandidate(locator, title)
    private fun complete(vararg apps: Pair<AndroidGameLocator, String>) =
        AndroidGameInventory.Complete(AndroidGameCatalog.collect(apps.map { (locator, title) -> candidate(locator, title) }))

    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }
    private suspend fun configure(store: DurableStore, source: UUID) {
        val meta = meta(store)
        val write = GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation),
            meta.epoch, UUID.randomUUID(), 1000,
            ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID, "Android"), 0)))
        assertEquals(ProviderWrite.Durable::class, write::class)
    }

    private suspend fun rows(store: DurableStore, sql: String): List<List<String?>> = store.assetTransaction {
        usePrepared(sql) { s ->
            buildList {
                while (s.step()) add((0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) })
            }
        }
    }

    /** Every owner a sync may touch; compared whole so a stray write cannot hide. */
    private suspend fun everything(store: DurableStore): List<List<List<String?>>> = listOf(
        rows(store, "SELECT gameId,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity ORDER BY gameId"),
        rows(store, "SELECT gameId,firstSeenMillis,birthRevision FROM game_library_birth ORDER BY gameId"),
        rows(store, "SELECT instanceId,gameItemId,gameId,bindingRevision FROM game_provider_library_binding " +
            "ORDER BY instanceId,gameItemId"),
        rows(store, "SELECT targetId,gameId,instanceId,itemId,observedLabel,hex(locator),locatorDigest," +
            "configurationRevision,observationRevision FROM game_provider_target ORDER BY targetId"),
        rows(store, "SELECT instanceId,kind,label,configurationRevision FROM game_provider_instance ORDER BY instanceId"),
        rows(store, "SELECT operationId,digest,epoch,revision,encodedBytes FROM operation_receipt ORDER BY operationId"),
    )

    private companion object {
        val PUZZLE = AndroidGameLocator("games.puzzle", "games.puzzle.Main", 0)
        val RACER = AndroidGameLocator("games.racer", "games.racer.Main", 0)
    }
}
