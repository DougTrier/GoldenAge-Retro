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
import com.goldenageretro.persistence.providers.AndroidGameGroup
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-06.06 T07 in the required order (baseline 513): an Android app game is imported first, then ROM folder scans run
 * (a complete one, one that fails part-way, and a completed one that finds the folder empty). None of them may remove
 * or alter the app game's identity, birth, binding or targets, and the combined library keeps listing it.
 */
@RunWith(AndroidJUnit4::class)
class RomScanKeepsAppGamesTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private suspend fun scan(f: LibraryScanFixture) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames()

    private suspend fun rows(store: DurableStore, sql: String): List<List<String?>> = store.assetTransaction {
        usePrepared(sql) { statement ->
            buildList { while (statement.step()) add((0 until statement.getColumnCount()).map { if (statement.isNull(it)) null else statement.getText(it) }) }
        }
    }

    /** Every row the app game owns, compared whole so a removal, tombstone or rewrite shows. */
    private suspend fun appRows(store: DurableStore, game: UUID): List<List<List<String?>>> = listOf(
        rows(store, "SELECT gameId,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity WHERE gameId='$game'"),
        rows(store, "SELECT gameId,firstSeenMillis,birthRevision FROM game_library_birth WHERE gameId='$game'"),
        rows(store, "SELECT instanceId,gameItemId,gameId,bindingRevision FROM game_provider_library_binding WHERE gameId='$game' ORDER BY gameItemId"),
        rows(store, "SELECT targetId,gameId,instanceId,itemId,observedLabel,configurationRevision,observationRevision " +
            "FROM game_provider_target WHERE gameId='$game' ORDER BY targetId"),
        rows(store, "SELECT instanceId,kind,label,configurationRevision FROM game_provider_instance ORDER BY instanceId"),
    )

    /** Every game ID the combined (unified) library lists for all sources, page by page. */
    private suspend fun unifiedGames(store: DurableStore): List<String> {
        val reader = UnifiedLibraryBrowseReader.forStore(store, Locale.getDefault().toLanguageTag())
        val first = reader.begin(UnifiedLibraryChoiceScope.SOURCE_ALL)
        var page = first as? UnifiedLibraryBrowseRead.Page ?: error("no combined library page: $first")
        val games = ArrayList<String>()
        while (true) {
            games += page.cards.map { it.entry.gameId }
            val token = page.nextToken ?: break
            val next = reader.next(token)
            page = next as? UnifiedLibraryBrowseRead.Page ?: error("a later combined page did not read: $next")
        }
        return games
    }

    private suspend fun importAppGame(store: DurableStore): UUID {
        val meta = store.assetTransaction { it }
        val source = UUID.randomUUID()
        val configured = GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), 1000, ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID, "Android profile"), 0)))
        assertTrue("$configured", configured is ProviderWrite.Durable)
        val main = AndroidGameLocator("games.sample", "games.sample.Main", 0)
        val request = NativeGameImportRequest(source, AndroidGameGroup("games.sample", 0, "Puzzle Quest", listOf(main)), UUID.randomUUID(),
            1_700_000_000_000, UUID.randomUUID(), mapOf(main to UUID.randomUUID()))
        val imports = NativeGameImports.forTesting(store)
        val ready = imports.prepare(request)
        assertTrue("$ready", ready is NativeGameImportPreparation.Ready)
        assertTrue(imports.execute(ready as NativeGameImportPreparation.Ready) is ProviderWrite.Durable)
        return request.proposedGameId
    }

    /** INV-07, INV-02, INV-128 (T07): complete, failed and empty ROM scans never remove or rewrite an app game. */
    @Test fun romScansOfEveryOutcomeKeepAnImportedAppGame() = runBlocking {
        withLibraryScanFixture { f ->
            val app = importAppGame(f.store)
            val owned = appRows(f.store, app)
            assertTrue("the app game is stored", owned.take(4).all { it.isNotEmpty() })

            val bytes = cartridge()
            f.treeFiles = mapOf("root-0" to (0 until 4).associate { "Game Boy/Game $it.gbc" to bytes })
            f.roots(1)
            val complete = scan(f)
            assertTrue("$complete", OwnedFolderScanFixture.claimsComplete(complete))
            assertEquals("a complete ROM scan leaves the app game alone", owned, appRows(f.store, app))
            assertTrue("the combined library lists the app game", app.toString() in unifiedGames(f.store))
            assertEquals("and lists it once", 1, unifiedGames(f.store).count { it == app.toString() })

            f.treeFiles = mapOf("root-0" to f.treeFiles.getValue("root-0") + ("Game Boy/New.gbc" to bytes))
            f.beforeQuery = { _, directory, _ -> if (directory != "root-0") throw IllegalStateException("fixture: storage removed") }
            val failed = scan(f)
            assertFalse("$failed", OwnedFolderScanFixture.claimsComplete(failed))
            assertEquals("a failed ROM scan leaves the app game alone", owned, appRows(f.store, app))
            assertTrue(app.toString() in unifiedGames(f.store))

            f.beforeQuery = { _, _, _ -> }
            f.treeFiles = mapOf("root-0" to emptyMap())
            Thread.sleep(RETRY_WAIT)
            val empty = scan(f)
            assertTrue("a completed empty folder publishes: $empty", empty is LibraryScanStatus.Published)
            assertEquals("a ROM scan that found nothing leaves the app game alone", owned, appRows(f.store, app))
            assertEquals("the combined library still lists it once", 1, unifiedGames(f.store).count { it == app.toString() })
        }
    }

    private companion object {
        /** The scan's provider retry backoff starts at 1 s and doubles (MidScanFailureTest waits the same). */
        const val RETRY_WAIT = 2_500L
    }
}
