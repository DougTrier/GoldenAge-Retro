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

/**
 * A game the Library last found incomplete is never handed to an emulator (IMPLEMENTATION-BASELINE-516, INV-429), on a
 * real scanned and published library: the fixture's `game.m3u` names a disc, and a rescan that no longer finds that disc
 * marks the game unavailable while its playlist file is still there.
 */
@RunWith(AndroidJUnit4::class)
class GameLaunchesIncompleteTest {
    /**
     * INV-429, INV-418: a playlist game whose disc is gone reads as Incomplete, never Ready, though the playlist file the
     * launcher would check is still there (found 2026-10-10 by baseline 511's worker reading `source()`).
     */
    @Test fun aGameWhoseDiscIsGoneIsIncompleteNeverReady() = runBlocking {
        withBulkLibrary(1) { library ->
            val launches = GameLaunches.forTesting(library.store)
            val playlist = library.games().single { it.title == "game.m3u" }
            assertTrue("prerequisite: complete, it is ready", launches.source(playlist.gameId.toString()) is LaunchSource.Ready)
            library.f.omittedDocumentIds = setOf("root-0-bin")
            rescanPublishedLibrary(library.f)
            val after = library.games().single { it.gameId == playlist.gameId }
            assertTrue("prerequisite: the Library marks it incomplete", after.unavailable)
            assertEquals(LaunchSource.Incomplete, launches.source(playlist.gameId.toString()))
        }
    }

    /** INV-429: the same rescan leaves a game with all its files ready. */
    @Test fun aGameWithAllItsFilesIsStillReady() = runBlocking {
        withBulkLibrary(1) { library ->
            val launches = GameLaunches.forTesting(library.store)
            library.f.omittedDocumentIds = setOf("root-0-bin")
            rescanPublishedLibrary(library.f)
            val single = library.games().single { it.title == "extra-0.rom" }
            assertTrue("a complete game is never refused", launches.source(single.gameId.toString()) is LaunchSource.Ready)
        }
    }

    @Test fun boundedSourcesKeepIndividualResultsAndRereadChangedSources() = runBlocking {
        withBulkLibrary(1) { library ->
            val launches = GameLaunches.forTesting(library.store)
            val games = library.games()
            val playlist = games.single { it.title == "game.m3u" }.gameId
            val cartridge = games.single { it.title == "extra-0.rom" }.gameId
            val missing = UUID.randomUUID()
            val ids = listOf(playlist, missing, cartridge)

            val initial = launches.sources(ids)
            assertEquals(ids, initial.keys.toList())
            assertEquals(ids.associateWith { launches.source(it.toString()) }, initial)
            assertTrue(initial[playlist] is LaunchSource.Ready)
            assertEquals(LaunchSource.NotInLibrary, initial[missing])
            val savedCartridge = initial.getValue(cartridge) as LaunchSource.Ready

            library.f.omittedDocumentIds = setOf("root-0-bin")
            rescanPublishedLibrary(library.f)
            val withMissingDisc = launches.sources(ids)
            assertEquals(
                mapOf(playlist to LaunchSource.Incomplete, missing to LaunchSource.NotInLibrary, cartridge to savedCartridge),
                withMissingDisc,
            )
            assertEquals(ids.associateWith { launches.source(it.toString()) }, withMissingDisc)

            val replacedGrant = "content://example/tree/replacement"
            library.store.assetTransaction {
                usePrepared("UPDATE library_root SET grantUri=? WHERE grantUri=?") {
                    it.bindText(1, replacedGrant); it.bindText(2, savedCartridge.treeUri); it.step()
                }
            }
            val changed = launches.sources(ids)
            assertEquals(savedCartridge.copy(treeUri = replacedGrant), changed[cartridge])
            assertEquals(ids.associateWith { launches.source(it.toString()) }, changed)

            library.store.assetTransaction {
                usePrepared("UPDATE library_root SET availability='revoked',grantUri=NULL WHERE grantUri=?") {
                    it.bindText(1, replacedGrant); it.step()
                }
            }
            val revoked = launches.sources(ids)
            assertEquals(
                mapOf(playlist to LaunchSource.FolderUnavailable, missing to LaunchSource.NotInLibrary,
                    cartridge to LaunchSource.FolderUnavailable),
                revoked,
            )
            assertEquals(ids.associateWith { launches.source(it.toString()) }, revoked)
        }
    }
}
