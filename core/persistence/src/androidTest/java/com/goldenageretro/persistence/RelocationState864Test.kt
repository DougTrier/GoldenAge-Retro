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
import android.os.Build
import androidx.room.PooledConnection
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Missing INV-370 attached-state scope; actual existing scanner/writers over its unique disposable store. */
@RunWith(AndroidJUnit4::class)
class RelocationState864Test {
    private val single = RootScopeProofVerifier { _, _ -> error("one owned folder") }
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val route = "owned-864-route"
    private val session = UUID.randomUUID().toString()

    private data class Retained(val rows: List<List<String?>>, val origin: List<Byte>, val arrival: Long,
        val history: PlaySession?, val choice: String?)

    @Test fun movedVisibleReleaseKeepsHistoryRouteAndDurableStateAfterReopen() = runBlocking { moved(false) }
    @Test fun movedHiddenReleaseKeepsHistoryRouteAndItsExplicitHideAfterReopen() = runBlocking { moved(true) }

    @Test fun reboundVisibleRootKeepsHistoryRouteAndIdentityAfterRescanAndReopen() = runBlocking { rebound(false) }
    @Test fun reboundHiddenRootKeepsHistoryRouteAndHideAfterRescanAndReopen() = runBlocking { rebound(true) }

    private suspend fun rebound(hidden: Boolean) = withLibraryScanFixture { f ->
        assertEquals("com.goldenageretro.persistence.test", context.packageName)
        val pair = confirm(f, cartridge())
        attach(f, pair, hidden)
        val kept = pair.kept.gameId
        val before = retained(f.store, kept)
        assertNotNull("a real closed session is populated before rebind", before.history)
        assertEquals(route, before.choice)
        val replacement = rebind(f, kept, before)
        publish(f)
        assertRetained(before, retained(f.store, kept))
        assertEquals("source uses the newly admitted URI", replacement,
            (GameLaunches.forTesting(f.store).source(kept.toString()) as LaunchSource.Ready).treeUri)
        assertEquals("root replacement retains explicit visibility", if (hidden) 0L else 1L,
            LibraryShelf(f.store).platforms().first)
        f.store.close()
        val reopened = DurableStore.open(context, f.name)
        try {
            assertRetained(before, retained(reopened, kept))
            assertEquals(replacement,
                (GameLaunches.forTesting(reopened).source(kept.toString()) as LaunchSource.Ready).treeUri)
        } finally { reopened.close() }
    }

    private suspend fun rebind(f: LibraryScanFixture, kept: UUID, before: Retained): String {
        val rootId = f.store.assetTransaction {
            usePrepared("SELECT rootId FROM library_root " +
                "WHERE providerAuthority='fixture' AND treeDocumentId='root-0'") {
                check(it.step()); it.getText(0)
            }
        }
        val database = DatabaseGenerations.room(context, DatabaseGenerations.activeFile(context, f.name))
        try {
            val roots = database.libraryIdentity()
            val bound = requireNotNull(roots.root(rootId))
            val original = requireNotNull(bound.grantUri)
            val replacement = "content://fixture/tree/%72oot-0"
            assertEquals("root-0", DocumentsContract.getTreeDocumentId(Uri.parse(replacement)))
            assertEquals(1, roots.refreshRootAvailability(bound, "permission_lost", bound.availabilityRevision + 1))
            val offline = requireNotNull(roots.root(rootId))
            assertEquals(0, roots.rebindValidatedRootGrant(rootId, original, "content://fixture/tree/other-root",
                offline.availabilityRevision + 1, "personal", "fixture", "other-root"))
            assertEquals("a wrong root cannot retarget any root field", offline, roots.root(rootId))
            assertRetained(before, retained(f.store, kept))
            assertEquals(1, roots.rebindValidatedRootGrant(rootId, original, replacement,
                offline.availabilityRevision + 1, "personal", "fixture", "root-0"))
            val current = requireNotNull(roots.root(rootId))
            assertEquals(bound.rootId, current.rootId)
            assertEquals(replacement, current.grantUri)
            assertEquals("available", current.availability)
            return replacement
        } finally { database.close() }
    }

    private fun cartridge(): ByteArray = ByteArray(32 * 1024).also { bytes ->
        "OWNED864".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
    }

    private suspend fun publish(f: LibraryScanFixture) {
        val status = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
            publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true).scanGames()
        assertTrue("actual owned scanner publishes: $status", status is LibraryScanStatus.Published)
    }

    private suspend fun confirm(f: LibraryScanFixture, bytes: ByteArray): StoredTwicePair {
        f.treeFiles = mapOf("root-0" to mapOf("Left/Twin.gbc" to bytes, "Right/Twin.gbc" to bytes))
        f.roots(1)
        publish(f)
        val hashes = GameContentHashes.forTesting(f.store)
        assertEquals(2, hashes.nominated().size)
        hashes.nominated().forEach { assertTrue(hashes.record(it, digest(bytes))) }
        val aliases = GameAliases.forTesting(f.store)
        val pair = aliases.pairs().single()
        assertEquals(ShelfWrite.Saved, LibraryShelf(f.store).hide(pair.copy, true))
        aliases.record(pair.kept.gameId, pair.copy.gameId)
        return pair
    }

    private suspend fun attach(f: LibraryScanFixture, pair: StoredTwicePair, hidden: Boolean) {
        val shelf = LibraryShelf(f.store)
        assertEquals(ShelfWrite.Saved, shelf.favorite(pair.kept, true))
        GameLaunches.forTesting(f.store).choose(pair.kept.gameId.toString(), route)
        val history = PlayHistory(f.store)
        fun point(elapsed: Long) = PlayPoint(3, elapsed, elapsed, 1_800_000_000_000L + elapsed, "owned864", true)
        assertTrue(history.start(PlayStart(session, pair.kept.gameId.toString(), "gameboy-color",
            "Owned864", "org.example.owned864", point(0))))
        assertTrue(history.end(session, point(600_000)))
        assertEquals(ShelfWrite.Saved, shelf.hide(pair.kept, hidden))
    }

    private suspend fun moved(hidden: Boolean) = withLibraryScanFixture { f ->
        assertEquals("never an owner's application context", "com.goldenageretro.persistence.test", context.packageName)
        val bytes = cartridge()
        val pair = confirm(f, bytes)
        attach(f, pair, hidden)
        val kept = pair.kept.gameId
        val before = retained(f.store, kept)
        assertNotNull("nonempty actual closed history is required", before.history)
        assertEquals(route, before.choice)
        val oldPath = f.store.assetTransaction {
            usePrepared("SELECT sourceDocumentId FROM library_browse_entry e JOIN library_browse_head h " +
                "ON h.browseId=e.browseId WHERE e.gameId=?") {
                it.bindText(1, kept.toString()); check(it.step()); it.getText(0).substringAfter("-file-")
            }
        }
        val movedPath = "Moved864/Kept.gbc"
        val files = f.treeFiles.getValue("root-0").toMutableMap()
        check(files.remove(oldPath) != null)
        files[movedPath] = bytes
        f.treeFiles = mapOf("root-0" to files)
        publish(f)
        val hashes = GameContentHashes.forTesting(f.store)
        val targets = hashes.nominated()
        assertTrue(targets.any { it.documentId == "root-0-file-$movedPath" })
        targets.forEach { assertTrue(hashes.record(it, digest(bytes))) }
        assertEquals("one genuinely new source associated", 1, hashes.reconcileRelocations())
        val movedId = f.store.assetTransaction {
            usePrepared("SELECT e.gameId FROM library_browse_entry e JOIN library_browse_head h " +
                "ON h.browseId=e.browseId WHERE e.sourceDocumentId=?") {
                it.bindText(1, "root-0-file-$movedPath"); check(it.step()); UUID.fromString(it.getText(0))
            }
        }
        assertTrue(movedId in GameAliases.forTesting(f.store).copiesOf(kept))
        resetControl(f.store, kept)
        assertRetained(before, retained(f.store, kept))
        val visible = LibraryShelf(f.store).platforms().first
        assertEquals("explicit hidden choice also governs the new source", if (hidden) 0L else 1L, visible)
        f.store.close()
        val reopened = DurableStore.open(context, f.name)
        try { assertRetained(before, retained(reopened, kept)) } finally { reopened.close() }
    }

    private suspend fun PooledConnection.row(sql: String, game: UUID, columns: Int): List<String?> =
        usePrepared(sql) { statement ->
            statement.bindText(1, game.toString())
            if (!statement.step()) emptyList() else (0 until columns).map {
                if (statement.isNull(it)) null else statement.getText(it)
            }
        }

    private suspend fun retained(store: DurableStore, game: UUID): Retained {
        val data = store.assetTransaction {
            val rows = listOf(
                row("SELECT kind,canonicalGameId,linkRevision,tombstoned FROM game_identity WHERE gameId=?", game, 4),
                row("SELECT favorite,hidden,identityLinkRevision,favoriteRevision,hiddenRevision,stateRevision " +
                    "FROM library_game_state WHERE gameId=?", game, 6),
                row("SELECT routeId,revision,routeFingerprint,askEveryTime FROM game_emulator_choice WHERE gameId=?",
                    game, 4),
                row("SELECT firstSeenMillis,birthRevision FROM game_library_birth WHERE gameId=?", game, 2))
            val origin = usePrepared("SELECT origin FROM local_library_source_identity WHERE gameId=?") {
                it.bindText(1, game.toString()); check(it.step()); it.getBlob(0).toList()
            }
            val arrival = usePrepared("SELECT firstArrivalEpoch FROM game_library_arrival WHERE gameId=?") {
                it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
            }
            Triple(rows, origin, arrival)
        }
        return Retained(data.first, data.second, data.third, PlayHistory(store).session(session),
            GameLaunches.forTesting(store).choice(game.toString()))
    }

    private fun assertRetained(before: Retained, after: Retained) {
        assertEquals("original first-arrival must not reset during source reconciliation",
            before.arrival, after.arrival)
        assertEquals("all populated identity/choice/visibility revisions and optional date stay exact",
            before.rows, after.rows)
        assertEquals("immutable source origin stays exact", before.origin, after.origin)
        assertEquals("real closed history survives without rebinding or loss", before.history, after.history)
        assertEquals("desired emulator route remains attached to the kept identity", before.choice, after.choice)
    }

    /** Emulator-only negative control; exact guard SQL is restored inside the same owned transaction. */
    private suspend fun resetControl(store: DurableStore, game: UUID) {
        if (InstrumentationRegistry.getArguments().getString("relocation864-reset") != "1") return
        assertTrue("negative control is emulator-only", Build.PRODUCT.startsWith("sdk"))
        store.assetTransaction {
            val original = usePrepared("SELECT sql FROM sqlite_master " +
                "WHERE name='game_arrival_guard_game_library_arrival_update'") { check(it.step()); it.getText(0) }
            execSQL("DROP TRIGGER game_arrival_guard_game_library_arrival_update")
            try {
                usePrepared("UPDATE game_library_arrival SET firstArrivalEpoch=firstArrivalEpoch+1 WHERE gameId=?") {
                    it.bindText(1, game.toString()); it.step()
                }
            } finally { execSQL(original) }
        }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
