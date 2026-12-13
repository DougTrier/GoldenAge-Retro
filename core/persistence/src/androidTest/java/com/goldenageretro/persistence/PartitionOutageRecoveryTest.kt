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
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A root can be unavailable even when the unavailable game count is zero. */
@RunWith(AndroidJUnit4::class)
class PartitionOutageRecoveryTest {
    @Test fun aRetainedUnresolvedFileStillContributesToTheReviewCount() = runBlocking {
        withOwnedFolderScanFixture { f ->
            f.registerEmptyRoot("first", "nes")
            val affected = f.registerEmptyRoot("second", "gba")
            f.file("second/gba/note.unknown").writeText("Needs a decision.")
            val controller = f.controller(ConcurrentHashMap.newKeySet<String>())
            val complete = LibraryScanStatus.Published(true, 1L, 0L, 1L)
            assertEquals(complete, controller.scanGames())
            f.beforeQuery = { id, _ -> if (id == "$affected/gba") throw IOException("Cannot read folder") }
            val partial = controller.scanGames()
            val page = LibraryPublishedReader.forStore(f.store).begin() as LibraryPublishedResult.Page
            assertEquals("note.unknown", page.cards.single().sourceDisplayName)
            val review = NeedsReviewService.forStore(f.store).load() as NeedsReviewService.Load.Ready
            assertEquals(1, review.snapshot.unresolved.single().files.size)
            assertEquals(LibraryScanStatus.Published(false, 1L, 1L, 1L), partial)
            assertEquals(1L, page.snapshot.needsReview)
            assertEquals(LibraryScanStatus.UpToDate(1L, 1L, 1L), controller.scanPlatform("nes"))
            f.beforeQuery = { _, _ -> }
            assertEquals(complete, controller.scanGames())
        }
    }

    @Test fun retainedNotesStayIgnoredWhenAnotherPlatformChanges() = runBlocking {
        withOwnedFolderScanFixture { f ->
            f.registerEmptyRoot("first", "nes")
            val affected = f.registerEmptyRoot("second", "gba")
            f.file("second/gba/README.txt").writeText("Keep this folder note.")
            val controller = f.controller(ConcurrentHashMap.newKeySet<String>())
            val complete = LibraryScanStatus.Published(true, 0L, 0L, 0L)
            val partial = complete.copy(completeScope = false)

            suspend fun checkNote(unavailable: Long) {
                val page = LibraryPublishedReader.forStore(f.store).begin()
                assertTrue("Expected a readable library, got $page", page is LibraryPublishedResult.Page)
                page as LibraryPublishedResult.Page
                assertEquals(1, page.scannedEntries)
                assertTrue(page.cards.isEmpty())
                assertEquals(0L, page.snapshot.needsReview)
                val note = page.ignoredCards.single()
                assertEquals("README.txt", note.sourceDisplayName)
                assertEquals(unavailable, note.entry.unavailable)
                assertEquals(if (unavailable == 1L) "retained" else "current", note.entry.selection?.mode)
            }

            assertEquals(complete, controller.scanGames())
            checkNote(0L)
            f.beforeQuery = { id, _ -> if (id == "$affected/gba") throw IOException("Cannot read folder") }
            assertEquals(partial, controller.scanGames())
            checkNote(1L)
            check(f.file("first/nes/added").mkdir())
            assertEquals(partial, controller.scanPlatform("nes"))
            checkNote(1L)
            f.beforeQuery = { _, _ -> }
            assertEquals(complete, controller.scanGames())
            checkNote(0L)
        }
    }

    @Test fun anUnvisitedRootDoesNotTurnAFailedPlatformWalkIntoSuccess() = runBlocking {
        withOwnedFolderScanFixture { f ->
            val healthy = f.registerEmptyRoot("first", "nes")
            val affected = f.registerEmptyRoot("second", "gba")
            val reads = ConcurrentHashMap.newKeySet<String>()
            val controller = f.controller(reads)
            assertEquals(LibraryScanStatus.Published(true, 0L, 0L, 0L), controller.scanGames())
            val original = f.headRevision()
            reads.clear()
            f.accessHeld = false
            assertEquals(LibraryScanStatus.AccessUnavailable, controller.scanPlatform("gameboy-advance"))
            assertEquals(setOf(affected), reads)
            assertEquals(original, f.headRevision())
            f.accessHeld = true
            reads.clear()
            f.beforeQuery = { id, _ ->
                reads.add(id)
                if (id == "$affected/gba") throw IOException("Temporary listing failure")
            }
            assertEquals(LibraryScanStatus.WaitingForProvider, controller.scanPlatform("gameboy-advance"))
            assertTrue("$affected/gba" in reads)
            assertTrue("Unexpected read outside the target: $reads", reads.none { it.startsWith(healthy) })
            assertEquals(original, f.headRevision())
            assertEquals(mapOf(healthy to "available", affected to "available"), f.publishedRoots())
            f.beforeQuery = { _, _ -> }
            assertEquals(LibraryScanStatus.UpToDate(0L, 0L, 0L), controller.scanPlatform("gameboy-advance"))
        }
    }

    private fun OwnedFolderScanFixture.controller(reads: MutableSet<String>): LibraryScanController {
        val grants = object : PersistedSafGrants {
            override fun hasPersistedRead(uri: Uri): Boolean {
                reads.add(DocumentsContract.getTreeDocumentId(uri))
                return calls.hasPersistedRead(uri)
            }
            override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean = error("No picker")
        }
        return LibraryScanController.forWarpTesting(store, grants, reader(), bytesReader = null)
    }

    private suspend fun OwnedFolderScanFixture.headRevision(): Long = store.assetTransaction {
        usePrepared("SELECT revision FROM library_projection_head WHERE sourceKind='local_library'") {
            check(it.step())
            it.getLong(0)
        }
    }

    @Test fun onlyAFullWalkRestoresAnUnchangedRootAfterItsChildListingFailed() = runBlocking {
        withOwnedFolderScanFixture { f ->
            val healthy = f.registerEmptyRoot("first", "nes")
            val affected = f.registerEmptyRoot("second", "gba")
            val reads = ConcurrentHashMap.newKeySet<String>()
            val controller = f.controller(reads)
            val complete = LibraryScanStatus.Published(true, 0L, 0L, 0L)
            val partial = complete.copy(completeScope = false)
            val available = mapOf(healthy to "available", affected to "available")
            val retained = available + (affected to "unavailable")
            assertEquals(complete, controller.scanGames())
            assertEquals(available, f.publishedRoots())

            // Keep the grant and root reachable. Only the nested directory fails, after the root was listed.
            f.beforeQuery = { id, _ -> if (id == "$affected/gba") throw IOException("Temporary listing failure") }
            assertEquals(partial, controller.scanGames())
            assertEquals(retained, f.publishedRoots())
            f.beforeQuery = { id, _ -> reads.add(id) }

            // Adding an empty subdirectory forces a real commit on just the healthy partition.
            check(f.file("first/nes/added").mkdir())
            reads.clear()
            assertEquals(partial, controller.scanPlatform("nes"))
            assertTrue("$healthy/nes/added" in reads)
            assertTrue("Unexpected read outside the target: $reads",
                reads.all { it == healthy || it.startsWith("$healthy/") })
            assertEquals(retained, f.publishedRoots())

            reads.clear()
            assertEquals(LibraryScanStatus.FolderScopeChanged, controller.scanPlatform("gameboy-advance"))
            // An unknown target normally falls back to discovery. Do not silently expand a recovery request.
            assertEquals(LibraryScanStatus.FolderScopeChanged, controller.scanPlatform("snes"))
            assertTrue("A refused target must not read folders: $reads", reads.isEmpty())
            assertEquals(retained, f.publishedRoots())

            // The files and directory fingerprints are unchanged. The first retry must still repair the head.
            assertEquals(complete, controller.scanGames())
            assertTrue("$affected/gba" in reads)
            assertEquals(available, f.publishedRoots())
            assertEquals(LibraryScanStatus.UpToDate(0L, 0L, 0L), controller.scanGames())
        }
    }

    private suspend fun OwnedFolderScanFixture.registerEmptyRoot(name: String, platform: String): String {
        check(file("$name/$platform").mkdirs())
        val id = "$treeDocumentId/$name"
        val uri = DocumentsContract.buildTreeDocumentUri(authority, id)
        val candidate = LibraryFolderCandidate(uri.toString(), "personal", authority, id)
        checkNotNull(StoreLibraryFolderRoots(store).register(candidate))
        return id
    }

    private suspend fun OwnedFolderScanFixture.publishedRoots(): Map<String, String> = store.assetTransaction {
        usePrepared(
            "SELECT r.treeDocumentId, p.availability FROM library_projection_head h " +
                "JOIN library_projection_root p ON p.buildId=h.buildId " +
                "JOIN library_root r ON r.rootId=p.rootId WHERE h.sourceKind='local_library'"
        ) { row ->
            buildMap { while (row.step()) put(row.getText(0), row.getText(1)) }
        }
    }
}
