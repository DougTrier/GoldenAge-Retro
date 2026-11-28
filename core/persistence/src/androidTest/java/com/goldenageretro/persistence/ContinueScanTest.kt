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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Stop keeps progress (IMPLEMENTATION-BASELINE-35). Doug: "so lets say I press the stop button during a scan, does it
 * disreguard what it found". Continue reuses what a stopped scan finished; Start fresh re-checks everything.
 */
@RunWith(AndroidJUnit4::class)
class ContinueScanTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }
    private val carried = AtomicInteger()

    private fun cartridge(size: Int = 32 * 1024): ByteArray {
        val bytes = ByteArray(size)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }
    private val bytes = cartridge()
    /** Three system folders, then twelve files: preparation handles the folders first (document order). */
    private fun tree() = (0 until 12).associate { "System ${it % 3}/Game $it.gbc" to bytes }

    /** A scan whose preparation stops, as Stop does, before committing item [stopAt] (1-based), or never. */
    private suspend fun scan(f: LibraryScanFixture, stopAt: Int = Int.MAX_VALUE, fresh: Boolean = false): LibraryScanStatus {
        val store = f.store
        val items = AtomicInteger()
        carried.set(0)
        return f.controller(preparation = {
            LibraryPreparationCoordinator.forTesting(LibraryPreparationProgress.forTesting(store, checkpoint = { _, label ->
                if (label == "carried") carried.incrementAndGet()
                if (label == "item" && items.incrementAndGet() >= stopAt) throw CancellationException("Stop")
            }), { SourceObservationDiscovery.forStore(store) }, single)
        }, publication = { LibraryPublicationCoordinator.forStore(store) }, formatEvidence = true, fastPath = true).scanGames(fresh)
    }

    private suspend fun stopped(f: LibraryScanFixture): LibraryScanStatus {
        f.treeFiles = mapOf("root-0" to tree())
        f.roots(1)
        // Three folders and five files commit; the sixth file is where Stop lands.
        val result = scan(f, stopAt = 9)
        assertEquals(LibraryScanStatus.Stopped, result)
        assertEquals(0L, f.count("library_projection_head"))
        return result
    }

    @Test fun continueCarriesEveryFilePreparedBeforeStopAndPublishesTheWholeLibrary() = runBlocking {
        withLibraryScanFixture { f ->
            stopped(f)
            val continued = scan(f)
            assertEquals("the five files prepared before Stop are reused", 5, carried.get())
            assertEquals(12L, (continued as LibraryScanStatus.Published).gameCount)
            assertTrue("and the result is final", scan(f) is LibraryScanStatus.UpToDate)
        }
    }

    /**
     * INV-176: the stopped state may promise Continue exactly while the most recent scan is a stop whose prepared files the
     * next scan carries; a stop before any file, and any scan that finishes afterwards, promise nothing.
     */
    @Test fun stoppedWorkIsReportedOnlyWhileTheNextScanWouldCarryIt() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to tree())
            f.roots(1)
            assertEquals("stopped before the first item", LibraryScanStatus.Stopped, scan(f, stopAt = 1))
            assertEquals("nothing prepared, nothing promised", false, f.controller().stoppedWorkKept())
            stopped(f)
            assertEquals("prepared files are kept", true, f.controller().stoppedWorkKept())
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("a finished scan supersedes the stop", false, f.controller().stoppedWorkKept())
            assertTrue(scan(f) is LibraryScanStatus.UpToDate)
            assertEquals("an up-to-date scan does not bring the stop back", false, f.controller().stoppedWorkKept())
        }
    }

    @Test fun aFileChangedWhilePausedIsPreparedInFull() = runBlocking {
        withLibraryScanFixture { f ->
            stopped(f)
            // "Game 0.gbc" sorts first among the files, so it was prepared before Stop.
            f.treeFiles = mapOf("root-0" to tree() + ("System 0/Game 0.gbc" to cartridge(64 * 1024)))
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals(4, carried.get())
        }
    }

    @Test fun aFolderAddedWhilePausedCarriesNothing() = runBlocking {
        withLibraryScanFixture { f ->
            stopped(f)
            f.treeFiles = mapOf("root-0" to tree(), "root-1" to mapOf("Other/Extra.gbc" to bytes))
            check(StoreLibraryFolderRoots(f.store).register(LibraryFolderCandidate("content://fixture/tree/root-1", "personal", "fixture", "root-1")) != null)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals(0, carried.get())
        }
    }

    @Test fun startFreshCarriesNothingIsNeverUpToDateAndReadsEveryHeaderAgain() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to tree())
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            val opens = f.flatOpens.get()
            val fresh = scan(f, fresh = true)
            assertTrue("a fresh scan rebuilds: $fresh", fresh is LibraryScanStatus.Published)
            assertEquals("nothing carried", 0, carried.get())
            assertEquals("every header read again", 12, f.flatOpens.get() - opens)
            assertEquals("the choice is kept with its action", 1L, f.count("scan_action_fresh"))
            assertTrue("an ordinary rescan afterwards is up to date again", scan(f) is LibraryScanStatus.UpToDate)
        }
    }
}
