/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-06.06 T03 exactly as required (baseline 513): a parent folder and its child folder, both chosen and both walked,
 * scanned completely twice (the second a Start fresh), then rescanned; the game ID list (duplicates kept, never a set)
 * and the published count are identical every time and equal what the parent alone publishes for the same files.
 */
@RunWith(AndroidJUnit4::class)
class OverlappingRootRescanTest {
    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private fun candidate(id: String) = LibraryFolderCandidate("content://fixture/tree/$id", "personal", "fixture", id)

    /** The provider's answer: root-0 contains root-1; nothing else contains anything. */
    private suspend fun verifier(f: LibraryScanFixture) =
        RootScopeAndroidAuthority(RootScopeAndroidSnapshots(f.store, f.store.snapshot().generation), object : RootScopeAndroidCalls {
            override fun hasPersistedRead(treeUri: Uri) = true
            override fun isChild(parent: Uri, child: Uri) =
                DocumentsContract.getDocumentId(parent) == "root-0" && DocumentsContract.getDocumentId(child) == "root-1"
        }, { "personal" }, { ForegroundProviderLifetime() })

    private suspend fun scan(f: LibraryScanFixture, fresh: Boolean = false) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier(f)) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames(fresh)

    private suspend fun gameIds(f: LibraryScanFixture): List<String> = f.store.assetTransaction {
        usePrepared("SELECT e.gameId FROM library_projection_head h JOIN library_projection_entry e ON e.buildId=h.buildId " +
            "WHERE h.sourceKind='local_library' AND e.disposition IN ('visible','review') ORDER BY e.gameId") {
            buildList { while (it.step()) add(it.getText(0)) }
        }
    }

    /** Seventy readable cartridges (two evidence pages) plus a playlist and its track, inside the child folder. */
    private fun library(f: LibraryScanFixture) {
        f.entryDisplayName = "game.rom"; f.overlap = true
        f.rootNames = mapOf("root-0" to "Roms", "root-1" to "Nintendo Game Cube")
        val bytes = cartridge()
        f.flatFiles = (1..70).associate { "Game ${it.toString().padStart(2, '0')}.gbc" to bytes }
    }

    private fun published(status: LibraryScanStatus): Long {
        assertTrue("expected a published library: $status", status is LibraryScanStatus.Published)
        return (status as LibraryScanStatus.Published).gameCount
    }

    /** INV-03, INV-128 (T03, T128): parent plus child scanned twice: the same IDs and count, equal to the parent alone. */
    @Test fun aParentAndItsChildScannedTwicePublishTheSameGamesOnce() = runBlocking {
        var parentOnly = -1L
        withLibraryScanFixture { f ->
            library(f)
            check(StoreLibraryFolderRoots(f.store).register(candidate("root-0")) != null)
            parentOnly = published(scan(f))
        }
        withLibraryScanFixture { f ->
            library(f); f.roots(2)
            val first = published(scan(f))
            val ids = gameIds(f)
            val identities = f.count("game_identity")
            assertEquals("the child adds no game the parent does not already hold", parentOnly, first)
            assertEquals("the published count is the entries", first, ids.size.toLong())
            assertEquals("each game once", ids.size, ids.distinct().size)

            val second = published(scan(f, fresh = true))
            assertEquals("a second complete scan publishes the same count", first, second)
            assertEquals("and the same game IDs, duplicates kept", ids, gameIds(f))
            assertEquals("and mints no identity", identities, f.count("game_identity"))

            val third = scan(f)
            assertTrue("an ordinary rescan: $third", third is LibraryScanStatus.Published || third is LibraryScanStatus.UpToDate)
            assertEquals(ids, gameIds(f))
            assertEquals(identities, f.count("game_identity"))
        }
    }
}
