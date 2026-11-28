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
import com.goldenageretro.persistence.providers.AppShortcutLocator
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.GameProviderLocator
import com.goldenageretro.persistence.providers.SteamLibraryLocator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Step 5 of docs/plans/UNIFIED-LIBRARY-UI.md (baselines 640-641): kept game shortcuts and owned Steam games reach the
 * provider store through one source each, one game per entry; the same list again writes nothing (INV-504); a new label
 * keeps the game; an entry in another profile is its own game; a source takes only its own locators. Each case uses its own disposable store, read back with independent SQL.
 */
@RunWith(AndroidJUnit4::class)
class ShortcutGameSyncTest {
    @Test fun theFirstSyncConfiguresOneShortcutsSourceAndImportsEachShortcut() = withStore { store ->
        val result = ListedGameSync.forTesting(store, ListedGameSource.SHORTCUTS).sync(listOf(entry(PORTAL, "Portal 2"), entry(HADES, "Hades")))
        assertEquals(ListedGameSyncResult.Done(imported = 2, unchanged = 0, refused = 0), result)
        assertEquals("one Shortcuts source", listOf(listOf(GameProviderKind.APP_SHORTCUT.wire, "Shortcuts")),
            rows(store, "SELECT kind,label FROM game_provider_instance"))
        assertEquals("one game per shortcut", listOf(listOf("2")),
            rows(store, "SELECT COUNT(DISTINCT gameId) FROM game_provider_library_binding"))
        assertEquals(listOf(listOf("Hades"), listOf("Portal 2")),
            rows(store, "SELECT observedLabel FROM game_provider_target ORDER BY observedLabel"))
    }

    /** INV-504: an unchanged list writes no revision, receipt or row. */
    @Test fun theSameShortcutsAgainWriteNothing() = withStore { store ->
        val sync = ListedGameSync.forTesting(store, ListedGameSource.SHORTCUTS)
        val kept = listOf(entry(PORTAL, "Portal 2"), entry(HADES, "Hades"))
        sync.sync(kept)
        val before = meta(store); val state = everything(store)
        assertEquals(ListedGameSyncResult.Done(imported = 0, unchanged = 2, refused = 0), sync.sync(kept))
        assertEquals(before, meta(store))
        assertEquals(state, everything(store))
    }

    @Test fun aNewLabelKeepsTheGameAndItsTarget() = withStore { store ->
        val sync = ListedGameSync.forTesting(store, ListedGameSource.SHORTCUTS)
        sync.sync(listOf(entry(PORTAL, "Portal 2")))
        val ids = rows(store, "SELECT gameId,targetId FROM game_provider_target")
        assertEquals(ListedGameSyncResult.Done(imported = 1, unchanged = 0, refused = 0),
            sync.sync(listOf(entry(PORTAL, "Portal 2 (PC)"))))
        assertEquals("the same game and target", ids, rows(store, "SELECT gameId,targetId FROM game_provider_target"))
        assertEquals(listOf(listOf("Portal 2 (PC)")), rows(store, "SELECT observedLabel FROM game_provider_target"))
    }

    @Test fun anotherProfilesShortcutIsItsOwnGameAndAnEmptyListWritesNothing() = withStore { store ->
        val before = meta(store); val state = everything(store)
        assertEquals(ListedGameSyncResult.Done(0, 0, 0), ListedGameSync.forTesting(store, ListedGameSource.SHORTCUTS).sync(emptyList()))
        assertEquals(before, meta(store)); assertEquals(state, everything(store))
        ListedGameSync.forTesting(store, ListedGameSource.SHORTCUTS).sync(listOf(entry(PORTAL, "Portal 2"), entry(PORTAL.copy(userSerial = 10), "Portal 2")))
        assertEquals("a profile is part of a shortcut's identity, never merged by its label", listOf(listOf("2")),
            rows(store, "SELECT COUNT(DISTINCT gameId) FROM game_provider_library_binding"))
    }

    @Test fun aRemovedShortcutKeepsItsStoredGame() = withStore { store ->
        val sync = ListedGameSync.forTesting(store, ListedGameSource.SHORTCUTS)
        sync.sync(listOf(entry(PORTAL, "Portal 2"), entry(HADES, "Hades")))
        val state = everything(store)
        assertEquals(ListedGameSyncResult.Done(imported = 0, unchanged = 1, refused = 0), sync.sync(listOf(entry(HADES, "Hades"))))
        assertEquals("nothing removed", state, everything(store))
    }

    @Test fun ownedSteamGamesComeInUnderOneSteamSourceAndTheShortcutsStayTheirOwn() = withStore { store ->
        val steam = ListedGameSync.forTesting(store, ListedGameSource.STEAM)
        assertEquals(ListedGameSyncResult.Done(imported = 1, unchanged = 0, refused = 1),
            steam.sync(listOf(entry(SteamLibraryLocator(1145360, 0), "Hades"), entry(PORTAL, "Portal 2"))))
        ListedGameSync.forTesting(store, ListedGameSource.SHORTCUTS).sync(listOf(entry(PORTAL, "Portal 2")))
        assertEquals("one source of each kind", listOf(listOf(GameProviderKind.APP_SHORTCUT.wire, "Shortcuts"),
            listOf(GameProviderKind.STEAM.wire, "Steam")), rows(store, "SELECT kind,label FROM game_provider_instance ORDER BY kind"))
        val before = meta(store)
        assertEquals(ListedGameSyncResult.Done(imported = 0, unchanged = 1, refused = 0),
            steam.sync(listOf(entry(SteamLibraryLocator(1145360, 0), "Hades"))))
        assertEquals("the same owned list writes nothing", before, meta(store))
    }

    private fun entry(locator: GameProviderLocator, label: String) = ListedGameEntry(locator, label)

    private fun withStore(test: suspend (DurableStore) -> Unit) = runBlocking { withLibraryScanFixture { test(it.store) } }

    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }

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
        val PORTAL = AppShortcutLocator("com.limelight", "app-portal-2", 0)
        val HADES = AppShortcutLocator("app.gamenative", "steam-1145360", 0)
    }
}
