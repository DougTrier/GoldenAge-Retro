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
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Clear games database (IMPLEMENTATION-BASELINE-37). Doug: "we should have a clear games database with a prompt for
 * confirmation because it is a distructive action"; "Hold to confirm + Undo".
 */
@RunWith(AndroidJUnit4::class)
class LibraryClearTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }
    private val carried = AtomicInteger()

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private suspend fun scan(f: LibraryScanFixture, stopAt: Int = Int.MAX_VALUE): LibraryScanStatus {
        val store = f.store
        val items = AtomicInteger()
        carried.set(0)
        return f.controller(preparation = {
            LibraryPreparationCoordinator.forTesting(LibraryPreparationProgress.forTesting(store, checkpoint = { _, label ->
                if (label == "carried") carried.incrementAndGet()
                if (label == "item" && items.incrementAndGet() >= stopAt) throw CancellationException("Stop")
            }), { SourceObservationDiscovery.forStore(store) }, single)
        }, publication = { LibraryPublicationCoordinator.forStore(store) }, formatEvidence = true, fastPath = true).scanGames()
    }

    private suspend fun library(f: LibraryScanFixture) {
        val bytes = cartridge()
        f.treeFiles = mapOf("root-0" to (0 until 6).associate { "System/Game $it.gbc" to bytes })
        f.roots(1)
        assertTrue(scan(f) is LibraryScanStatus.Published)
    }

    private suspend fun head(f: LibraryScanFixture) = f.store.assetTransaction {
        usePrepared("SELECT buildId FROM library_projection_head WHERE sourceKind='local_library'") { if (it.step()) it.getText(0) else null }
    }

    private suspend fun gameIds(f: LibraryScanFixture) = f.store.assetTransaction {
        // Descriptor-born and file-born identities live in two tables; both count.
        usePrepared("SELECT gameId FROM local_library_identity UNION SELECT gameId FROM local_library_source_identity ORDER BY gameId") {
            buildList { while (it.step()) add(it.getText(0)) }
        }
    }

    @Test fun clearEmptiesTheLibraryKeepsFoldersAndIdentitiesAndTheNextScanIsAFirstScan() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val identities = gameIds(f)
            assertEquals("six games, six identities", 6, identities.size)
            val clear = LibraryClear.forTesting(f.store)
            assertEquals(LibraryClearResult.Cleared, clear.clear(forgetChoices = false))
            assertNull("the published library is gone", head(f))
            assertEquals("folders are kept", 1L, f.count("library_root", "availability='available'"))
            assertEquals("identities are kept", identities, gameIds(f))
            assertTrue(clear.undoAvailable())
            val rescan = scan(f)
            assertTrue("a cleared library is never taken as up to date: $rescan", rescan is LibraryScanStatus.Published)
            assertEquals("a cleared library carries nothing", 0, carried.get())
            assertEquals("the same games come back with the same identities", identities, gameIds(f))
            assertFalse("Undo ends when the next scan starts", clear.undoAvailable())
            assertFalse(clear.undo())
        }
    }

    @Test fun undoPutsBackTheSameLibrary() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val before = head(f)
            val clear = LibraryClear.forTesting(f.store)
            clear.clear(forgetChoices = false)
            assertTrue(clear.undo())
            assertEquals(before, head(f))
            assertFalse("once undone, nothing more to undo", clear.undoAvailable())
            assertTrue("the restored library is up to date again", scan(f) is LibraryScanStatus.UpToDate)
        }
    }

    @Test fun undoEndsWhenAScanStartsEvenIfItIsStopped() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val clear = LibraryClear.forTesting(f.store)
            clear.clear(forgetChoices = false)
            assertEquals(LibraryScanStatus.Stopped, scan(f, stopAt = 2))
            assertNull("the stopped scan published nothing", head(f))
            assertFalse("but Undo would put back a library older than a scan the user started", clear.undoAvailable())
            assertFalse(clear.undo())
        }
    }

    @Test fun aScanStoppedBeforeTheClearIsNeverContinued() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.treeFiles = mapOf("root-0" to (0 until 6).associate { "System/Game $it.gbc" to bytes })
            f.roots(1)
            assertEquals(LibraryScanStatus.Stopped, scan(f, stopAt = 4)) // the folder and two files commit
            assertEquals(LibraryClearResult.Cleared, LibraryClear.forTesting(f.store).clear(forgetChoices = false))
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("scan progress is cleared too", 0, carried.get())
        }
    }

    @Test fun forgettingClearsFlagsAndFixesAndUndoRestoresThem() = runBlocking {
        withLibraryScanFixture { f ->
            // The same library as FastPathRescanTest, whose manual fix path is already proven.
            f.extraOrdinaryDocuments = 70
            f.flatFiles = (1..3).associate { "Game $it.gbc" to cartridge() }
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            val fix = f.mapping(f.currentCandidates().first(), ManualMappingScope.ContentSet, "gameboy")
            val game = gameIds(f).first()
            f.store.assetTransaction {
                execSQL("INSERT INTO library_game_state(gameId,favorite,hidden,identityLinkRevision,favoriteRevision,hiddenRevision,stateRevision) VALUES ('$game',1,NULL,1,1,0,1)")
            }
            val clear = LibraryClear.forTesting(f.store)
            assertEquals(LibraryClearResult.Cleared, clear.clear(forgetChoices = true))
            assertEquals("the Favorite is forgotten", 0L, f.count("library_game_state", "favorite IS NOT NULL"))
            val cleared = (f.store.manualMappings().current(fix.mappingId) as ManualMappingCurrent.Found).value
            assertTrue("the fix is forgotten through its own revision", cleared.selectedPlatformId == null && cleared.revision == fix.revision + 1)
            assertTrue(clear.undo())
            assertEquals("the Favorite is back", 1L, f.count("library_game_state", "favorite=1"))
            assertEquals("the fix is back", "gameboy", (f.store.manualMappings().current(fix.mappingId) as ManualMappingCurrent.Found).value.selectedPlatformId)
        }
    }

    @Test fun clearIsRefusedWhileAScanIsActive() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 3; f.roots(1)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            assertEquals(LibraryClearResult.ScanActive, LibraryClear.forTesting(f.store).clear(forgetChoices = false))
            assertEquals(0L, f.count("library_clear"))
        }
    }
}
