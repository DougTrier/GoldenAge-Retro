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
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Attack fixtures (IMPLEMENTATION-BASELINE-42; ATTACK-VECTOR-TESTS.md AV-04): a library with more than one page of
 * every kind of file, duplicate names, a deep tree and hostile names, and the nested-folder matrix in every order with
 * a page-crossing inner folder. Every file is accounted for (INV-155) and every game appears once (INV-03).
 */
@RunWith(AndroidJUnit4::class)
class PageCrossingMatrixTest {
    private class Provider(var answer: (String, String) -> Boolean? = { _, _ -> false }) : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) =
            if (parentDocument == childDocument) true else answer(parentDocument, childDocument)
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = emptyList<Pair<String, String>>()
    }

    private class Grants : LibraryFolderGrants {
        override fun hasPersistedRead(uri: Uri) = true
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int) = true
        override fun releasePersistedRead(uri: Uri) = Unit
    }

    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }
    private val nested = RootScopeProofVerifier { first, second ->
        when (first.treeDocumentId to second.treeDocumentId) {
            "root-0" to "root-1" -> RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            "root-1" to "root-0" -> RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
            else -> error("Unexpected proof")
        }
    }

    /** A valid Game Boy (0x00) or Game Boy Color (0xC0) header, so format evidence really reads it. */
    private fun cartridge(color: Boolean): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = if (color) 0xC0.toByte() else 0x00
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    /** 130 of each kind: more than the 64-row pages and the 128-row publication page. */
    private val perKind = 130

    /** The shared page-crossing library: counts of what it holds, by where each file must end up. */
    private class Library(val files: Map<String, ByteArray>, val games: Int, val review: Int, val ignored: Int)

    private fun pageCrossingLibrary(): Library {
        val color = cartridge(color = true); val mono = cartridge(color = false)
        val files = LinkedHashMap<String, ByteArray>()
        repeat(perKind) { files["Game Boy Color/Game $it.gbc"] = color }
        repeat(perKind) { files["Game Boy/Game $it.gb"] = mono }
        repeat(perKind) { files["Misc/Unknown $it.xyz"] = byteArrayOf(1, 2, 3) }
        repeat(perKind) { files["Docs/Notes $it.txt"] = "notes".toByteArray() }
        // Duplicate names: the same file names in a second folder.
        repeat(5) { files["Game Boy Color Copies/Game $it.gbc"] = color }
        files["Deep/a/b/c/d/e/f/g/h/i/j/k/l/Deep.gbc"] = color
        files["Hostile/Ünïcödé Spïel 🎮.gbc"] = color
        files["Hostile/100% #1 (Rev A) [!].gbc"] = color
        files["Hostile/ leading space.gbc"] = color
        files["Hostile/" + "L".repeat(200) + ".gbc"] = color
        val games = perKind * 2 + 5 + 1 + 4
        return Library(files, games = games, review = perKind, ignored = perKind)
    }

    private suspend fun scan(f: LibraryScanFixture, verifier: RootScopeProofVerifier = single) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames()

    private suspend fun gameIds(f: LibraryScanFixture): List<String> = f.store.assetTransaction {
        usePrepared("SELECT e.gameId FROM library_projection_head h JOIN library_projection_entry e ON e.buildId=h.buildId " +
            "WHERE h.sourceKind='local_library'") { buildList { while (it.step()) add(it.getText(0)) } }
    }

    private suspend fun lastActionRoots(f: LibraryScanFixture) = f.store.assetTransaction {
        usePrepared("SELECT count(*) FROM scan_action_root WHERE actionId=(SELECT actionId FROM scan_action ORDER BY rowid DESC LIMIT 1)") {
            check(it.step()); it.getLong(0)
        }
    }

    private suspend fun rootId(f: LibraryScanFixture, tree: String) = f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, tree); check(it.step()); it.getText(0) }
    }

    private fun candidate(id: String) = LibraryFolderCandidate("content://fixture/tree/$id", "personal", "fixture", id)

    private fun selection(f: LibraryScanFixture) = LibraryFolderSelection.forTesting(Grants(), StoreLibraryFolderRoots(f.store),
        LibraryFolderScopes(f.store, Provider(answer = { parent, child -> parent == "root-0" && child == "root-1" }))) { "personal" }

    private fun published(status: LibraryScanStatus): Long {
        assertTrue("expected a published library: $status", status is LibraryScanStatus.Published)
        return (status as LibraryScanStatus.Published).gameCount
    }

    // --- Page-crossing library ----------------------------------------------------------------------------------

    @Test fun everyFileOfAPageCrossingLibraryIsAccountedForOnceAndRescansKeepEveryIdentity() = runBlocking {
        withLibraryScanFixture { f ->
            val library = pageCrossingLibrary()
            f.treeFiles = mapOf("root-0" to library.files)
            f.roots(1)
            val count = published(scan(f))
            // The published count holds the games and the files waiting in Needs review; ignored files are listed apart.
            val review = (NeedsReviewService.forStore(f.store).load() as NeedsReviewService.Load.Ready).snapshot
            assertEquals("games and files to review are published", (library.games + library.review).toLong(), count)
            assertEquals("unknown files wait in Needs review", library.review, review.unresolvedCount)
            assertEquals("non-game files are ignored, never cards", library.ignored, review.ignoredCount)
            assertEquals("every file is in the Library, in Needs review or ignored (INV-155)", library.files.size.toLong(),
                count + review.ignoredCount)
            val ids = gameIds(f)
            assertEquals("one entry per file, no duplicates (INV-03)", ids.size, ids.toSet().size)

            val again = scan(f)
            assertTrue("an unchanged rescan is up to date: $again", again is LibraryScanStatus.UpToDate)
            assertEquals("and keeps every identity", ids.toSet(), gameIds(f).toSet())

            f.treeFiles = mapOf("root-0" to library.files + ("Game Boy Color/Added.gbc" to cartridge(color = true)))
            assertEquals("one file added is one more game", count + 1, published(scan(f)))
            val after = gameIds(f).toSet()
            assertTrue("every earlier identity is kept", after.containsAll(ids))
        }
    }

    // --- Nested-folder matrix, page-crossing inner folder ---------------------------------------------------------

    /** The inner folder's cartridges plus the fixture's own standing entry document beside them. */
    private val inner = perKind + 1L

    private fun innerLibrary(f: LibraryScanFixture) {
        f.overlap = true
        f.rootNames = mapOf("root-0" to "Roms", "root-1" to "Game Boy Color")
        f.flatFiles = (0 until perKind).associate { "Game $it.gbc" to cartridge(color = true) }
    }

    @Test fun childFirstThenParentPublishesEachGameOnceAndKeepsIdentities() = runBlocking {
        withLibraryScanFixture { f ->
            innerLibrary(f)
            val roots = StoreLibraryFolderRoots(f.store)
            check(roots.register(candidate("root-1")) != null)
            assertEquals(inner, published(scan(f)))
            val ids = gameIds(f).toSet()
            check(roots.register(candidate("root-0")) != null)
            assertTrue(selection(f).refresh())
            assertEquals("each game once, never twice", inner, published(scan(f, nested)))
            assertEquals("the covered child is not walked separately", 1L, lastActionRoots(f))
            assertEquals("identities survive adding the parent", ids, gameIds(f).toSet())
        }
    }

    @Test fun parentFirstThenChildPublishesEachGameOnceAndKeepsIdentities() = runBlocking {
        withLibraryScanFixture { f ->
            innerLibrary(f)
            val roots = StoreLibraryFolderRoots(f.store)
            check(roots.register(candidate("root-0")) != null)
            assertEquals(inner, published(scan(f)))
            val ids = gameIds(f).toSet()
            check(roots.register(candidate("root-1")) != null)
            assertTrue(selection(f).refresh())
            assertEquals("each game once, never twice", inner, published(scan(f, nested)))
            assertEquals("the covered child is not walked separately", 1L, lastActionRoots(f))
            assertEquals("identities survive adding the child", ids, gameIds(f).toSet())
        }
    }

    @Test fun bothChosenTogetherPublishEachGameOnce() = runBlocking {
        withLibraryScanFixture { f ->
            innerLibrary(f); f.roots(2)
            assertEquals("each game once, never twice", inner, published(scan(f, nested)))
            val ids = gameIds(f)
            assertEquals("no duplicates (INV-03)", ids.size, ids.toSet().size)
        }
    }

    @Test fun removingTheParentReactivatesTheChildWithTheSameGames() = runBlocking {
        withLibraryScanFixture { f ->
            innerLibrary(f); f.roots(2)
            val folders = selection(f)
            assertTrue(folders.refresh())
            assertEquals(inner, published(scan(f, nested)))
            val ids = gameIds(f).toSet()
            assertTrue(folders.remove(rootId(f, "root-0")))
            assertEquals("the child alone publishes the same games", inner, published(scan(f)))
            assertEquals("with the same identities", ids, gameIds(f).toSet())
            assertEquals("and walks only itself", 1L, lastActionRoots(f))
        }
    }
}
