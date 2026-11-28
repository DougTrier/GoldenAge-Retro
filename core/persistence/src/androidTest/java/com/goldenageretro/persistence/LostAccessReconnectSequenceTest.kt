/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-06.06 T06 as one sequence (baseline 513): a folder's grant is revoked and marked lost, the store is closed and
 * opened again (the durable half of a reboot; the device reboot itself is Root's procedure), a different folder chosen
 * is added as itself and never takes over the lost one, a scan keeps the lost folder's games listed as unavailable,
 * and choosing the right folder again reconnects it in place with the same games, each once.
 */
@RunWith(AndroidJUnit4::class)
class LostAccessReconnectSequenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val single = RootScopeProofVerifier { _, _ -> error("unrelated folders need no proof") }

    private class Provider : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) = parentDocument == childDocument
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = emptyList<Pair<String, String>>()
    }

    private class Grants : LibraryFolderGrants {
        val persisted = mutableSetOf<Uri>()
        override fun hasPersistedRead(uri: Uri) = uri in persisted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean { persisted += uri; return true }
        override fun releasePersistedRead(uri: Uri) { persisted -= uri }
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

    /**
     * The published library's games: the head build's selections, which carry a lost folder's games forward from the
     * build they were found in (root, 2026-10-10: its own entries table holds only freshly read games, so a retained
     * game was missing from the first version of this read).
     */
    private suspend fun gameIds(f: LibraryScanFixture): List<String> = f.store.assetTransaction {
        usePrepared("SELECT s.gameId FROM library_projection_head h JOIN library_projection_selection s ON s.buildId=h.buildId " +
            "WHERE h.sourceKind='local_library' ORDER BY s.gameId") { buildList { while (it.step()) add(it.getText(0)) } }
    }

    private suspend fun root(f: LibraryScanFixture, tree: String): Pair<String, String> = f.store.assetTransaction {
        usePrepared("SELECT rootId, availability FROM library_root WHERE treeDocumentId=?") {
            it.bindText(1, tree); check(it.step()); it.getText(0) to it.getText(1)
        }
    }

    private fun pick(tree: Uri) = Intent().setData(tree)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)

    /** INV-06, INV-02, INV-03, INV-420 (T06, T02, T03): revoke, restart, wrong folder refused, right folder reconnected. */
    @Test fun aRevokedFolderSurvivesARestartIsNeverTakenOverAndReconnectsInPlace() = runBlocking {
        val name = "persistence-test-imp0606-reconnect-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            val bytes = cartridge()
            val tree = mapOf("root-0" to (0 until 5).associate { "Game Boy/Game $it.gbc" to bytes })
            var f = LibraryScanFixture(store, name).also { it.treeFiles = tree }
            f.roots(1)
            assertTrue(OwnedFolderScanFixture.claimsComplete(scan(f)))
            val ids = gameIds(f)
            val (rootId, _) = root(f, "root-0")

            // The grant is gone; the coverage refresh a scan runs first marks the folder lost.
            assertEquals(1, LibraryFolderScopes(f.store, Provider()) { false }.markLostAccess())
            assertEquals(LibraryFolderScopes.PERMISSION_LOST, root(f, "root-0").second)

            // Restart: the store is closed and opened again.
            store.close()
            store = DurableStore.open(context, name)
            f = LibraryScanFixture(store, name).also { it.treeFiles = tree }
            assertEquals("the lost state survives the restart", rootId to LibraryFolderScopes.PERMISSION_LOST, root(f, "root-0"))
            assertEquals("the lost folder's games are kept", ids, gameIds(f))

            // A different folder chosen is added as itself; it never takes over the lost folder.
            val grants = Grants()
            val scopes = LibraryFolderScopes(f.store, Provider()) { it in grants.persisted }
            val folders = LibraryFolderSelection.forTesting(grants, StoreLibraryFolderRoots(f.store), scopes) { "personal" }
            val wrong = DocumentsContract.buildTreeDocumentUri("fixture", "root-9")
            assertEquals(LibraryFolderSelectionResult.Ready(reconnected = false), folders.accept(pick(wrong)))
            assertEquals("the lost folder is not rebound to another folder", rootId to LibraryFolderScopes.PERMISSION_LOST, root(f, "root-0"))

            // A scan while it is lost keeps its games, listed unavailable, never emptied.
            f.treeFiles = tree + ("root-9" to emptyMap())
            val partial = scan(f)
            assertTrue("$partial", partial is LibraryScanStatus.Published)
            assertEquals("none of the lost folder's games is dropped", 5L, (partial as LibraryScanStatus.Published).gameCount)
            assertEquals("they are listed as unavailable", 5L, partial.unavailableCount)
            assertEquals(ids, gameIds(f))

            // The right folder chosen again reconnects in place.
            val right = DocumentsContract.buildTreeDocumentUri("fixture", "root-0")
            assertEquals(LibraryFolderSelectionResult.Ready(reconnected = true), folders.accept(pick(right)))
            assertEquals("reconnected in place", rootId to LibraryFolderScopes.AVAILABLE, root(f, "root-0"))
            assertEquals("still two folders, never a duplicate", 2L, f.count("library_root"))
            val back = scan(f)
            assertTrue("the reconnected folder scans complete: $back", OwnedFolderScanFixture.claimsComplete(back))
            assertEquals("the same games, each once", ids, gameIds(f))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }
}
