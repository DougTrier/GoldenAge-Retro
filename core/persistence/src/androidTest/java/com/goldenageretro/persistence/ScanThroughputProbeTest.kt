/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Profiling probe (IMP-06.09): a 1,000-cartridge library in 10 folders, scanned, then rescanned after adding one file. */
@RunWith(AndroidJUnit4::class)
class ScanThroughputProbeTest {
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

    @Test fun probe() = runBlocking {
        // A timing probe: the runner's game-by-game cross-check would double the published reads it measures.
        val checking = LibraryProjectionSelections.crossCheck
        LibraryProjectionSelections.crossCheck = false
        try { measure() } finally { LibraryProjectionSelections.crossCheck = checking }
    }

    private suspend fun measure() {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.treeFiles = mapOf("root-0" to (0 until 10).flatMap { folder -> (0 until 100).map { "System $folder/Game $it.gbc" to bytes } }.toMap())
            f.roots(1)
            var start = System.nanoTime()
            val first = scan(f)
            Log.i("GoldenageScan", "probe first ${(System.nanoTime() - start) / 1_000_000} ms $first")
            assertTrue("$first", first is LibraryScanStatus.Published)
            f.treeFiles = mapOf("root-0" to f.treeFiles.getValue("root-0") + ("System 10/New.gbc" to bytes))
            start = System.nanoTime()
            val second = scan(f)
            Log.i("GoldenageScan", "probe added-one ${(System.nanoTime() - start) / 1_000_000} ms $second")
            assertTrue("$second", second is LibraryScanStatus.Published)
        }
    }
}
