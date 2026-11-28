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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Attack cases (IMPLEMENTATION-BASELINE-43; ATTACK-VECTOR-TESTS.md AV-05, AV-06): a second scan fails part-way through,
 * after its first page of work: a folder's grant revoked, the provider failing as a removed SD card does, a folder
 * added or removed while the scan runs. Nothing already published is lost, nothing unknown is reported as scanned, and
 * a running scan keeps the folder set it froze when it began.
 */
@RunWith(AndroidJUnit4::class)
class MidScanFailureTest {
    private class Provider : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) = parentDocument == childDocument
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = emptyList<Pair<String, String>>()
    }

    private class Grants : LibraryFolderGrants {
        override fun hasPersistedRead(uri: Uri) = true
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int) = true
        override fun releasePersistedRead(uri: Uri) = Unit
    }

    private val single = RootScopeProofVerifier { _, _ -> error("unrelated folders need no proof") }

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    /** Two unrelated folders, each 4 systems of 40 games: several queries each, so a failure lands mid-walk. */
    private fun twoFolders(f: LibraryScanFixture) {
        val bytes = cartridge()
        f.separateAuthorities = true
        f.treeFiles = (0..1).associate { root -> "root-$root" to (0 until 4).flatMap { s -> (0 until 40).map { "System $s/Game $root-$s-$it.gbc" to bytes } }.toMap() }
    }
    private val perFolder = 160L

    private suspend fun scan(f: LibraryScanFixture) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames()

    private suspend fun gameIds(f: LibraryScanFixture): Set<String> = f.store.assetTransaction {
        usePrepared("SELECT e.gameId FROM library_projection_head h JOIN library_projection_entry e ON e.buildId=h.buildId " +
            "WHERE h.sourceKind='local_library'") { buildSet { while (it.step()) add(it.getText(0)) } }
    }

    private fun candidate(id: String) = LibraryFolderCandidate("content://fixture-${id.removePrefix("root-")}/tree/$id", "personal",
        "fixture-${id.removePrefix("root-")}", id)

    private suspend fun rootId(f: LibraryScanFixture, tree: String) = f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, tree); check(it.step()); it.getText(0) }
    }

    private suspend fun availability(f: LibraryScanFixture): String = f.store.assetTransaction {
        usePrepared("SELECT treeDocumentId, availability FROM library_root ORDER BY treeDocumentId") {
            buildList { while (it.step()) add(it.getText(0) + "=" + it.getText(1)) }.joinToString()
        }
    }

    /** True when the status claims the whole library was scanned and published. */
    private fun claimsComplete(status: LibraryScanStatus) = status is LibraryScanStatus.Published && status.completeScope &&
        status.unavailableCount == 0L

    private suspend fun publishBoth(f: LibraryScanFixture): Set<String> {
        twoFolders(f); f.roots(2)
        val first = scan(f)
        assertTrue("both folders publish first: $first", claimsComplete(first))
        assertEquals(2 * perFolder, (first as LibraryScanStatus.Published).gameCount)
        return gameIds(f)
    }

    @Test fun aGrantRevokedMidScanNeverReportsThatFolderAsScannedAndLosesNothing() = runBlocking {
        withLibraryScanFixture { f ->
            val before = publishBoth(f)
            // A new file makes the second scan real work; then the second folder's grant goes away part-way through.
            f.treeFiles = f.treeFiles + ("root-1" to f.treeFiles.getValue("root-1") + ("System 0/New.gbc" to cartridge()))
            var intoSecond = 0
            f.beforeQuery = { root, _, _ ->
                if (root == "root-1" && ++intoSecond >= 3) {
                    f.deniedRoots = setOf("root-1")
                    throw SecurityException("fixture: grant revoked")
                }
            }
            val second = scan(f)
            assertFalse("a revoked folder is never reported as scanned: $second", claimsComplete(second))
            assertTrue("every game already published is still there", gameIds(f).containsAll(before))
        }
    }

    @Test fun aProviderFailingMidWalkLikeARemovedCardLosesNothingAndIsNotReportedAsScanned() = runBlocking {
        withLibraryScanFixture { f ->
            val before = publishBoth(f)
            f.treeFiles = f.treeFiles + ("root-1" to f.treeFiles.getValue("root-1") + ("System 0/New.gbc" to cartridge()))
            var failing = false
            f.beforeQuery = { root, directory, _ ->
                if (root == "root-1" && directory != root) failing = true
                if (failing && root == "root-1") throw IllegalStateException("fixture: storage removed")
            }
            val second = scan(f)
            assertEquals("a failed walk waits for the storage, truthfully", LibraryScanStatus.WaitingForProvider, second)
            assertTrue("every game already published is still there", gameIds(f).containsAll(before))
            // The card comes back. Retries follow the provider backoff (1 s, doubling): once it has passed, a scan
            // recovers everything, with the new file.
            f.beforeQuery = { _, _, _ -> }
            Thread.sleep(2_500)
            val third = scan(f)
            assertTrue("after the card returns: $third (second was $second; roots ${availability(f)}; recover ${f.controller().recover()})", claimsComplete(third))
            assertEquals(2 * perFolder + 1, (third as LibraryScanStatus.Published).gameCount)
        }
    }

    @Test fun aFolderAddedWhileAScanRunsWaitsForTheNextScan() = runBlocking {
        withLibraryScanFixture { f ->
            twoFolders(f)
            val roots = StoreLibraryFolderRoots(f.store)
            check(roots.register(candidate("root-0")) != null)
            var added = false
            f.beforeQuery = { root, directory, _ ->
                if (!added && root == "root-0" && directory != root) {
                    added = true
                    runBlocking { check(roots.register(candidate("root-1")) != null) }
                }
            }
            // A registration changes the folder set the running scan froze: it applies nothing and says so
            // ("Saved scan state changed. No scan result was applied."); nothing half-applied is published.
            val running = scan(f)
            assertEquals("the running scan applies nothing and says so", LibraryScanStatus.StoreChanged, running)
            assertTrue("nothing was published from it", gameIds(f).isEmpty())
            f.beforeQuery = { _, _, _ -> }
            val next = scan(f)
            assertTrue("the next scan: $next", claimsComplete(next))
            assertEquals("the next scan includes the added folder", 2 * perFolder, (next as LibraryScanStatus.Published).gameCount)
        }
    }

    /** Control for the mid-scan case: the same removal made while nothing runs. */
    @Test fun aFolderRemovedBetweenScansIsLeftOutByTheNextScan() = runBlocking {
        withLibraryScanFixture { f ->
            publishBoth(f)
            val folders = LibraryFolderSelection.forTesting(Grants(), StoreLibraryFolderRoots(f.store), LibraryFolderScopes(f.store, Provider())) { "personal" }
            assertTrue(folders.remove(rootId(f, "root-1")))
            // Remove deletes nothing: the folder's games stay listed as unavailable until a scan finds them again.
            val next = scan(f)
            assertTrue("the next scan: $next", next is LibraryScanStatus.Published)
            assertEquals("the removed folder's games are listed as unavailable", perFolder, (next as LibraryScanStatus.Published).unavailableCount)
            assertEquals("and none is lost", 2 * perFolder, next.gameCount)
        }
    }

    @Test fun aFolderRemovedWhileAScanRunsIsLeftOutByTheNextScan() = runBlocking {
        withLibraryScanFixture { f ->
            publishBoth(f)
            val folders = LibraryFolderSelection.forTesting(Grants(), StoreLibraryFolderRoots(f.store), LibraryFolderScopes(f.store, Provider())) { "personal" }
            val second = rootId(f, "root-1")
            f.treeFiles = f.treeFiles + ("root-0" to f.treeFiles.getValue("root-0") + ("System 0/New.gbc" to cartridge()))
            var removed = false
            f.beforeQuery = { root, directory, _ ->
                if (!removed && root == "root-0" && directory != root) {
                    removed = true
                    runBlocking { check(folders.remove(second)) }
                }
            }
            val running = scan(f)
            assertEquals("the running scan applies nothing and says so", LibraryScanStatus.StoreChanged, running)
            assertTrue("the published library is untouched", gameIds(f).size.toLong() == 2 * perFolder)
            f.beforeQuery = { _, _, _ -> }
            val next = scan(f)
            assertTrue("the next scan: $next", next is LibraryScanStatus.Published)
            assertEquals("the removed folder's games are listed as unavailable", perFolder, (next as LibraryScanStatus.Published).unavailableCount)
            assertEquals("the other folder's new game is found", 2 * perFolder + 1, next.gameCount)
        }
    }
}
