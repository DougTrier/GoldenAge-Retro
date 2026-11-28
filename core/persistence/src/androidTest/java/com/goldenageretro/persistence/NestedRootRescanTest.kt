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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Doug's Odin stress test, September 25, 2026: a subfolder ("Roms/Nintendo Game Cube") was scanned and published,
 * then its parent ("Roms") was added. Every later scan reported "Saved scan state changed" and nothing was published.
 * In the fixture, root-0 is the parent of root-1 (overlap).
 */
@RunWith(AndroidJUnit4::class)
class NestedRootRescanTest {
    /** A valid Game Boy Color header, so the format-evidence step really reads and records it. */
    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private fun candidate(id: String) = LibraryFolderCandidate("content://fixture/tree/$id", "personal", "fixture", id)

    private suspend fun verifier(f: LibraryScanFixture, calls: AtomicInteger) =
        RootScopeAndroidAuthority(RootScopeAndroidSnapshots(f.store, f.store.snapshot().generation), object : RootScopeAndroidCalls {
            override fun hasPersistedRead(treeUri: Uri) = true
            override fun isChild(parent: Uri, child: Uri): Boolean {
                calls.incrementAndGet()
                return DocumentsContract.getDocumentId(parent) == "root-0" && DocumentsContract.getDocumentId(child) == "root-1"
            }
        }, { "personal" }, { ForegroundProviderLifetime() })

    private suspend fun scan(f: LibraryScanFixture, calls: AtomicInteger) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier(f, calls)) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true).scanGames()

    @Test fun addingTheParentOfAPublishedSubfolderStillPublishes() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName = "game.rom"; f.overlap = true
            // The provider names each picked folder, as the Odin's storage provider does.
            f.rootNames = mapOf("root-0" to "Roms", "root-1" to "Nintendo Game Cube")
            // A readable ROM inside the subfolder: seen once through each selected folder.
            f.flatFiles = mapOf("Alpha.gbc" to cartridge())
            val roots = StoreLibraryFolderRoots(f.store)
            val calls = AtomicInteger()
            check(roots.register(candidate("root-1")) != null)
            val first = scan(f, calls)
            assertTrue("subfolder alone: $first", first is LibraryScanStatus.Published)

            check(roots.register(candidate("root-0")) != null)
            val second = scan(f, calls)
            assertTrue("after adding its parent: $second", second is LibraryScanStatus.Published)
            assertNotEquals("a fresh screen must not be told the store changed",
                LibraryScanStatus.StoreChanged, f.controller().recover())
            val third = scan(f, calls)
            assertTrue("scanning again: $third", third is LibraryScanStatus.Published)
        }
    }

    /**
     * The actual Odin cause (ScanTrace: "evidence-page -> Changed"): recording format evidence advances the projection
     * evidence epoch, which the page reader's fence treated as a foreign change, so any folder with more than one page
     * (64 files) of readable ROMs ended "Saved scan state changed". Seventy cartridges span two pages.
     */
    @Test fun moreThanOnePageOfReadableRomsPublishes() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = (1..70).associate { "Game ${it.toString().padStart(2, '0')}.gbc" to cartridge() }
            f.roots(1)
            val result = f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, RootScopeProofVerifier { _, _ -> error("single folder") }) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true).scanGames()
            assertTrue("seventy readable ROMs: $result (${f.evidenceOutcome})", result is LibraryScanStatus.Published)
            assertEquals(70L, f.count("source_format_evidence"))
        }
    }

    @Test fun bothFoldersChosenTogetherPublish() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName = "game.rom"; f.overlap = true; f.roots(2)
            f.rootNames = mapOf("root-0" to "Roms", "root-1" to "Nintendo Game Cube")
            // A readable ROM inside the subfolder: seen once through each selected folder.
            f.flatFiles = mapOf("Alpha.gbc" to cartridge())
            val calls = AtomicInteger()
            val result = scan(f, calls)
            assertTrue("both together: $result", result is LibraryScanStatus.Published)
            assertEquals(1L, f.count("library_preparation_proof"))
        }
    }
}
