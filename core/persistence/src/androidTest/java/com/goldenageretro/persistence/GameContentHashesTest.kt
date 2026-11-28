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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-541, slice 1 (baseline 620): only shown single-file games that share platform, size and name with another are
 * nominated for hashing; a hash is recorded only while the scan still sees that file unchanged, and a changed file is
 * nominated again. Real scans through the scan fixture; the expected names come from the fixture's own files.
 */
@RunWith(AndroidJUnit4::class)
class GameContentHashesTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }
    private val hash = "a".repeat(64)

    private fun cartridge(size: Int = 32 * 1024): ByteArray {
        val bytes = ByteArray(size)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        // The header's ROM size: 32 KiB shifted by this code, so a larger cartridge is still a valid one.
        bytes[0x148] = Integer.numberOfTrailingZeros(size / (32 * 1024)).toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private suspend fun scan(f: LibraryScanFixture): LibraryScanStatus = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true).scanGames()

    private suspend fun library(f: LibraryScanFixture) {
        f.flatFiles = mapOf("Twin.gbc" to cartridge(), "twin.gbc" to cartridge(), "Other.gbc" to cartridge(),
            "Larger.gbc" to cartridge(64 * 1024))
        f.roots(1)
        val first = scan(f)
        assertTrue("the library publishes: $first", first is LibraryScanStatus.Published)
        val shown = f.store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM library_browse_entry e JOIN library_browse_head h ON h.browseId=e.browseId " +
                "WHERE e.platformId IS NOT NULL") { it.step(); it.getLong(0) }
        }
        assertEquals("precondition: all four games are shown with a system", 4L, shown)
    }

    @Test fun onlyGamesSharingPlatformSizeAndNameAreNominated() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val nominated = GameContentHashes.forTesting(f.store).nominated()
            assertEquals(setOf("Twin.gbc", "twin.gbc"), nominated.map { it.displayName }.toSet())
            assertTrue(nominated.all { it.sizeBytes == 32L * 1024 })
        }
    }

    @Test fun aRecordedHashIsCurrentAndTheFileIsNotNominatedAgain() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val hashes = GameContentHashes.forTesting(f.store)
            val target = hashes.nominated().first { it.displayName == "Twin.gbc" }
            assertTrue(hashes.record(target, hash))
            assertEquals(hash, hashes.current(target.rootId, target.documentId))
            assertEquals(listOf("twin.gbc"), hashes.nominated().map { it.displayName })
        }
    }

    @Test fun aHashForWhatTheScanNoLongerSeesIsRefusedAndAChangedFileIsNominatedAgain() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val hashes = GameContentHashes.forTesting(f.store)
            val target = hashes.nominated().first { it.displayName == "Twin.gbc" }
            assertFalse("another size is not the file the scan saw", hashes.record(target.copy(sizeBytes = 1), hash))
            assertTrue(hashes.record(target, hash))
            f.flatModified = 2L
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertNull("the hash no longer counts once the file changed", hashes.current(target.rootId, target.documentId))
            assertTrue(hashes.nominated().any { it.documentId == target.documentId })
        }
    }
}
