/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.storage.StorageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-06.06 T10, the store's half (baseline 513): the durable database lives in the app's private internal storage and
 * on no external or removable volume, and with every game folder's storage gone the last published library still
 * reads, page by page, with its counts and the store's settings snapshot unchanged. Booting with the card absent and
 * opening Settings and Help are Root's device procedure, not this class.
 */
@RunWith(AndroidJUnit4::class)
class InternalStoreAvailabilityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val single = RootScopeProofVerifier { _, _ -> error("unrelated folders need no proof") }

    /** INV-10 (T10): every file the store opens or migrates from is internal, private and on no shared volume. */
    @Test fun theDatabaseLivesInPrivateInternalStorageOnNoExternalVolume() = runBlocking {
        val name = "persistence-test-imp0606-internal-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            // The store prepares its database, and writes the generations manifest, on its first transaction (root,
            // 2026-10-10: read before one, the manifest did not exist yet).
            store.assetTransaction { metadata -> metadata.generation }
            val internal = context.dataDir.canonicalPath + File.separator
            val generations = DatabaseGenerations.directory(context, name).canonicalFile
            val active = DatabaseGenerations.activeFile(context, name).canonicalFile
            val legacy = context.getDatabasePath(name).canonicalFile
            assertTrue("the active generation exists", active.isFile)
            assertTrue("generations sit in no-backup storage: $generations",
                generations.path.startsWith(context.noBackupFilesDir.canonicalPath + File.separator))
            assertTrue("the active file is one of them: $active", active.path.startsWith(generations.path + File.separator))
            val volumes = context.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull { it.directory?.canonicalPath }
            val appExternal = (context.getExternalFilesDirs(null).toList() + context.externalCacheDirs + context.obbDirs)
                .filterNotNull().map { it.canonicalPath }
            for (file in listOf(generations, active, legacy)) {
                assertTrue("$file is inside the app's private data", file.path.startsWith(internal))
                for (outside in volumes + appExternal) {
                    assertFalse("$file must not live on $outside", file.path == outside || file.path.startsWith(outside + File.separator))
                }
            }
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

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

    private suspend fun shown(f: LibraryScanFixture): List<String> {
        val reader = LibraryBrowseReader.forStore(f.store, "en-US")
        try {
            val first = reader.begin()
            var page = first as? LibraryBrowseRead.Page ?: error("the library does not read: $first")
            val declared = page.snapshot.visibleCount
            val games = ArrayList<String>()
            while (true) {
                games += page.cards.map { it.gameId.toString() }
                val token = page.nextToken ?: break
                val next = reader.next(token)
                page = next as? LibraryBrowseRead.Page ?: error("a later page does not read: $next")
            }
            assertEquals("the pages hold what the library declares", declared, games.size.toLong())
            return games.sorted()
        } finally { reader.close() }
    }

    /** INV-10, INV-02 (T10, T02): every folder's storage gone; the last library reads whole and settings stay. */
    @Test fun theLastPublishedLibraryReadsWholeWhenEveryFoldersStorageIsGone() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.separateAuthorities = true
            f.treeFiles = (0..1).associate { root -> "root-$root" to (0 until 5).associate { "Games/Game $root-$it.gbc" to bytes } }
            f.roots(2)
            assertTrue(OwnedFolderScanFixture.claimsComplete(scan(f)))
            val games = shown(f)
            assertEquals(10, games.size)
            val settings = f.store.snapshot()

            f.beforeQuery = { _, _, _ -> throw IllegalStateException("fixture: storage removed") }
            val status = scan(f)
            assertFalse("nothing is reported scanned: $status", OwnedFolderScanFixture.claimsComplete(status))
            assertEquals("the last published library reads whole", games, shown(f))
            assertEquals("its counts agree with its rows", true, f.store.assetTransaction {
                val head = requireNotNull(LibraryBrowseQueries.head(this)).browseId
                LibraryBrowseScope.entries.all { scope ->
                    LibraryBrowseFilteredCounts.exact(this, head, null, scope) == LibraryBrowseFilteredCounts.read(this, head, null, scope)
                }
            })
            assertEquals("the store's settings snapshot is unchanged", settings, f.store.snapshot())
            assertEquals("both folders are still listed", 2L, f.count("library_root"))
        }
    }
}
