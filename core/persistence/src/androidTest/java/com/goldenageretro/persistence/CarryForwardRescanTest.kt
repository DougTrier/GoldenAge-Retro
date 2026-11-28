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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Carry-forward rescans (IMPLEMENTATION-BASELINE-33). On Doug's Odin one added cartridge made a rescan redo all 5,000
 * files. An unchanged file reuses its published result; anything its result could depend on forces the full path.
 */
@RunWith(AndroidJUnit4::class)
class CarryForwardRescanTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }
    private val carried = AtomicInteger()

    private fun cartridge(size: Int = 32 * 1024): ByteArray {
        val bytes = ByteArray(size)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private suspend fun scan(f: LibraryScanFixture, fastPath: Boolean = true): LibraryScanStatus {
        val store = f.store
        val preparation: suspend () -> LibraryPreparationWork = {
            LibraryPreparationCoordinator.forTesting(LibraryPreparationProgress.forTesting(store, checkpoint = { _, label ->
                if (label == "carried") carried.incrementAndGet()
            }), { SourceObservationDiscovery.forStore(store) }, single)
        }
        carried.set(0)
        return f.controller(preparation = preparation, publication = { LibraryPublicationCoordinator.forStore(store) },
            formatEvidence = true, fastPath = fastPath).scanGames()
    }

    private val bytes = cartridge()
    private fun tree(games: Int) = (0 until games).associate { "System ${it % 3}/Game $it.gbc" to bytes }

    private suspend fun library(f: LibraryScanFixture, games: Int = 12, fastPath: Boolean = true): LibraryScanStatus.Published {
        f.treeFiles = mapOf("root-0" to tree(games))
        f.roots(1)
        val first = scan(f, fastPath)
        assertTrue("first scan publishes: $first", first is LibraryScanStatus.Published)
        assertEquals("a first scan has nothing to carry", 0, carried.get())
        return first as LibraryScanStatus.Published
    }

    /** Published entries without build-specific columns, so two builds of the same library compare equal. */
    private suspend fun entries(f: LibraryScanFixture): List<String> = f.store.assetTransaction {
        usePrepared("SELECT e.gameId,e.documentId,e.disposition,e.classification,e.platformId FROM library_projection_head h " +
            "JOIN library_projection_entry e ON e.buildId=h.buildId WHERE h.sourceKind='local_library' ORDER BY e.gameId") {
            buildList { while (it.step()) add((0..4).joinToString("|") { index -> if (it.isNull(index)) "-" else it.getText(index) }) }
        }
    }

    @Test fun anAddedFileCarriesEveryUnchangedFileAndPublishesTheSameLibraryAsAFullScan() = runBlocking {
        var carriedLibrary = emptyList<String>()
        withLibraryScanFixture { f ->
            library(f)
            f.treeFiles = mapOf("root-0" to tree(12) + ("System 9/New.gbc" to bytes))
            val result = scan(f)
            assertTrue("$result", result is LibraryScanStatus.Published)
            assertEquals("the 12 unchanged files are carried", 12, carried.get())
            assertEquals(13L, (result as LibraryScanStatus.Published).gameCount)
            carriedLibrary = entries(f).map { it.substringAfter('|') }
        }
        // The same library prepared in full (no recorded basis, so nothing can be carried) publishes identically.
        withLibraryScanFixture { f ->
            library(f, fastPath = false)
            f.treeFiles = mapOf("root-0" to tree(12) + ("System 9/New.gbc" to bytes))
            assertTrue(scan(f, fastPath = false) is LibraryScanStatus.Published)
            assertEquals("carry never fires without a basis", 0, carried.get())
            assertEquals("carried and full preparation publish the same entries", entries(f).map { it.substringAfter('|') }.sorted(),
                carriedLibrary.sorted())
        }
    }

    @Test fun aResizedFileIsPreparedInFull() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            f.treeFiles = mapOf("root-0" to tree(12) + ("System 0/Game 0.gbc" to cartridge(64 * 1024)))
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("only the 11 untouched files are carried", 11, carried.get())
        }
    }

    @Test fun aChangedFolderSettingCarriesNothing() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            f.treeFiles = mapOf("root-0" to tree(12) + ("System 9/New.gbc" to bytes))
            f.store.assetTransaction { execSQL("UPDATE library_root SET desiredPlatformId='gameboy'") }
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("a changed user decision prepares every file in full", 0, carried.get())
        }
    }

    @Test fun anAddedFolderCarriesNothing() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            f.treeFiles = mapOf("root-0" to tree(12), "root-1" to mapOf("Other/Extra.gbc" to bytes))
            check(StoreLibraryFolderRoots(f.store).register(LibraryFolderCandidate("content://fixture/tree/root-1", "personal", "fixture", "root-1")) != null)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("a different folder set prepares every file in full", 0, carried.get())
        }
    }

    @Test fun filesSeenInTwoFoldersAreNeverCarried() = runBlocking {
        withLibraryScanFixture { f ->
            // An outer folder that contains the other selected folder (Doug's overlapping subfolder): every file is seen twice.
            val nested = RootScopeProofVerifier { first, second ->
                when (first.treeDocumentId to second.treeDocumentId) {
                    "root-0" to "root-1" -> RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
                    "root-1" to "root-0" -> RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
                    else -> error("Unexpected proof")
                }
            }
            val store = f.store
            suspend fun nestedScan(): LibraryScanStatus {
                carried.set(0)
                return f.controller(preparation = {
                    LibraryPreparationCoordinator.forTesting(LibraryPreparationProgress.forTesting(store, checkpoint = { _, label ->
                        if (label == "carried") carried.incrementAndGet()
                    }), { SourceObservationDiscovery.forStore(store) }, nested)
                }, publication = { LibraryPublicationCoordinator.forStore(store) }, fastPath = true).scanGames()
            }
            f.overlap = true
            f.extraOrdinaryDocuments = 4
            f.roots(2)
            assertTrue(nestedScan() is LibraryScanStatus.Published)
            f.extraOrdinaryDocuments = 5
            assertTrue(nestedScan() is LibraryScanStatus.Published)
            assertEquals("a file two folders see needs the cross-folder decision every time", 0, carried.get())
        }
    }

    @Test fun aLargeLibraryPublishesAcrossManyBatchedPages() = runBlocking {
        withLibraryScanFixture { f ->
            // More games than two publication pages, so every paged stage crosses a page boundary.
            val first = library(f, games = LibraryProjectionStages.PAGE * 2 + 7)
            assertEquals(LibraryProjectionStages.PAGE * 2L + 7, first.gameCount)
            f.treeFiles = mapOf("root-0" to tree(LibraryProjectionStages.PAGE * 2 + 7) + ("System 9/New.gbc" to bytes))
            val again = scan(f)
            assertEquals(LibraryProjectionStages.PAGE * 2L + 8, (again as LibraryScanStatus.Published).gameCount)
            assertEquals(LibraryProjectionStages.PAGE * 2 + 7, carried.get())
            assertTrue("then unchanged", scan(f) is LibraryScanStatus.UpToDate)
        }
    }
}
