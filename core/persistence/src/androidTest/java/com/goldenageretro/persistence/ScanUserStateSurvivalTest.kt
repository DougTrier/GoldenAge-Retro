/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-06.06 T02/T04/T119 (baseline 513): the user's own state, not only the game rows, survives a folder that fails
 * part-way through a scan (grant revoked, card removed, provider timing out), and edits or a platform correction made
 * while a scan is pending never move a game's launch target, Favorite, hidden choice or play history.
 */
@RunWith(AndroidJUnit4::class)
class ScanUserStateSurvivalTest {
    private val single = RootScopeProofVerifier { _, _ -> error("unrelated folders need no proof") }
    private val wall = 1_800_000_000_000L

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    /** Two unrelated folders (two volumes), four systems of ten games each, so a failure lands mid-walk. */
    private fun twoFolders(f: LibraryScanFixture) {
        val bytes = cartridge()
        f.separateAuthorities = true
        f.treeFiles = (0..1).associate { root -> "root-$root" to (0 until 4).flatMap { s -> (0 until 10).map { "System $s/Game $root-$s-$it.gbc" to bytes } }.toMap() }
    }

    private suspend fun scan(f: LibraryScanFixture) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames()

    private fun claimsComplete(status: LibraryScanStatus) = OwnedFolderScanFixture.claimsComplete(status)

    private suspend fun gameIds(f: LibraryScanFixture): List<String> = f.store.assetTransaction {
        usePrepared("SELECT e.gameId FROM library_projection_head h JOIN library_projection_entry e ON e.buildId=h.buildId " +
            "WHERE h.sourceKind='local_library' ORDER BY e.gameId") { buildList { while (it.step()) add(it.getText(0)) } }
    }

    private suspend fun gameOf(f: LibraryScanFixture, document: String): UUID = f.store.assetTransaction {
        val head = requireNotNull(LibraryBrowseQueries.head(this)).browseId
        usePrepared("SELECT gameId FROM library_browse_entry WHERE browseId=? AND sourceDocumentId=?") {
            it.bindText(1, head); it.bindText(2, document); check(it.step()) { "no game for $document" }; UUID.fromString(it.getText(0))
        }
    }

    private suspend fun set(f: LibraryScanFixture, game: UUID, field: GameStateField, value: Boolean?) {
        val snapshot = f.store.snapshot()
        val link = f.store.assetTransaction {
            usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") { it.bindText(1, game.toString()); check(it.step()); it.getLong(0) }
        }
        val current = f.store.assetTransaction {
            usePrepared("SELECT favoriteRevision,hiddenRevision FROM library_game_state WHERE gameId=?") {
                it.bindText(1, game.toString()); if (!it.step()) 0L to 0L else it.getLong(0) to it.getLong(1)
            }
        }
        val expected = if (field == GameStateField.Favorite) current.first else current.second
        assertTrue("$field=$value", f.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
            field, link, expected, value)) is GameStateWrite.Durable)
    }

    /** Every stored Favorite/hidden choice with its revisions: compared whole, so a reset or a move shows. */
    private suspend fun states(f: LibraryScanFixture): List<List<String?>> = f.store.assetTransaction {
        usePrepared("SELECT gameId,favorite,hidden,favoriteRevision,hiddenRevision,stateRevision FROM library_game_state ORDER BY gameId") {
            buildList { while (it.step()) add((0 until 6).map { column -> if (it.isNull(column)) null else it.getText(column) }) }
        }
    }

    private suspend fun selected(f: LibraryScanFixture, scope: LibraryBrowseScope): Long = f.store.assetTransaction {
        LibraryBrowseFilteredCounts.read(this, requireNotNull(LibraryBrowseQueries.head(this)).browseId, null, scope).selected
    }

    private fun point(elapsed: Long) = PlayPoint(3, elapsed, elapsed, wall + elapsed, "process-a", true)

    /** One measured ten-minute session for [game]; returns its session ID. */
    private suspend fun played(f: LibraryScanFixture, game: UUID): String {
        val history = PlayHistory(f.store)
        val session = UUID.randomUUID().toString()
        assertTrue(history.start(PlayStart(session, game.toString(), "gameboy-color", "Game", "org.example.emulator", point(0))))
        assertTrue(history.end(session, point(600_000)))
        return session
    }

    private class Kept(val ids: List<String>, val states: List<List<String?>>, val session: PlaySession?, val most: MostPlayed,
        val favorites: Long, val hidden: Long)

    private suspend fun kept(f: LibraryScanFixture, session: String): Kept {
        val history = PlayHistory(f.store)
        return Kept(gameIds(f), states(f), history.session(session), history.mostPlayed(PlayWindow(null, null, null)),
            selected(f, LibraryBrowseScope.LOCAL_FAVORITES), selected(f, LibraryBrowseScope.LOCAL_HIDDEN))
    }

    private suspend fun assertKept(f: LibraryScanFixture, session: String, before: Kept, label: String) {
        val now = kept(f, session)
        assertTrue("[$label] every published game is still there", now.ids.containsAll(before.ids))
        assertEquals("[$label] every Favorite and hidden choice, with its revision", before.states, now.states)
        assertEquals("[$label] the play session", before.session, now.session)
        assertEquals("[$label] Most played", before.most, now.most)
        assertEquals("[$label] the Favorites count", before.favorites, now.favorites)
        assertEquals("[$label] the hidden count", before.hidden, now.hidden)
    }

    /** Publishes both folders, marks a Favorite and a hidden game in the second and plays one; returns the session. */
    private suspend fun userLibrary(f: LibraryScanFixture): String {
        twoFolders(f); f.roots(2)
        assertTrue(claimsComplete(scan(f)))
        val favorite = gameOf(f, "root-1-file-System 0/Game 1-0-0.gbc")
        set(f, favorite, GameStateField.Favorite, true)
        set(f, gameOf(f, "root-1-file-System 1/Game 1-1-0.gbc"), GameStateField.Hidden, true)
        val session = played(f, favorite)
        assertEquals(1L, selected(f, LibraryBrowseScope.LOCAL_FAVORITES))
        return session
    }

    private fun addNewGame(f: LibraryScanFixture) {
        f.treeFiles = f.treeFiles + ("root-1" to f.treeFiles.getValue("root-1") + ("System 0/New.gbc" to cartridge()))
    }

    /** INV-02, INV-89 (T02): a grant revoked mid-scan keeps Favorites, hidden choices and play history, not only rows. */
    @Test fun choicesAndHistorySurviveAFolderRevokedMidScan() = runBlocking {
        withLibraryScanFixture { f ->
            val session = userLibrary(f)
            val before = kept(f, session)
            addNewGame(f)
            var into = 0
            f.beforeQuery = { root, _, _ ->
                if (root == "root-1" && ++into >= 3) { f.deniedRoots = setOf("root-1"); throw SecurityException("fixture: grant revoked") }
            }
            val status = scan(f)
            assertFalse("a revoked folder is never reported scanned: $status", claimsComplete(status))
            assertKept(f, session, before, "revoked")
        }
    }

    /** INV-02, INV-89 (T02): a card removed mid-walk keeps the user's state, and recovery keeps it on the same games. */
    @Test fun choicesAndHistorySurviveACardRemovedMidWalkAndItsRecovery() = runBlocking {
        withLibraryScanFixture { f ->
            val session = userLibrary(f)
            val before = kept(f, session)
            addNewGame(f)
            var failing = false
            f.beforeQuery = { root, directory, _ ->
                if (root == "root-1" && directory != root) failing = true
                if (failing && root == "root-1") throw IllegalStateException("fixture: storage removed")
            }
            assertEquals(LibraryScanStatus.WaitingForProvider, scan(f))
            assertKept(f, session, before, "removed")
            f.beforeQuery = { _, _, _ -> }
            Thread.sleep(RETRY_WAIT)
            val recovered = scan(f)
            assertTrue("after the card returns: $recovered", claimsComplete(recovered))
            assertEquals(before.ids.size + 1, gameIds(f).size)
            assertKept(f, session, before, "recovered")
        }
    }

    /**
     * INV-02 (T02, timed-out roots): a folder whose provider stalls past the 30-second directory deadline is never
     * reported scanned and never emptied; the user's state stays; once the provider answers, the next scan completes.
     */
    @Test fun aFolderTimingOutKeepsTheLibraryAndTheUsersState() = runBlocking {
        withLibraryScanFixture { f ->
            val session = userLibrary(f)
            val before = kept(f, session)
            addNewGame(f)
            var stalled = false
            f.beforeQuery = { root, directory, _ ->
                if (!stalled && root == "root-1" && directory != root) { stalled = true; Thread.sleep(STALL) }
            }
            val status = scan(f)
            assertTrue("the stall really happened", stalled)
            assertFalse("a timed-out folder is never reported scanned: $status", claimsComplete(status))
            assertKept(f, session, before, "timed out")
            Thread.sleep(RETRY_WAIT)
            val recovered = scan(f)
            assertTrue("once the provider answers: $recovered", claimsComplete(recovered))
            assertKept(f, session, before, "answered")
        }
    }

    /**
     * INV-04, INV-119, INV-89 (T04, T119): a hide, a Favorite removal and a platform correction made while a scan is
     * pending never move any game's launch target (folder grant and document), never reset another choice, keep the
     * correction recorded and keep play history; the next scan publishes the same games plus the new one.
     */
    @Test fun editsAndACorrectionDuringAPendingScanKeepEveryLaunchTargetAndChoice() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.treeFiles = mapOf("root-0" to (0 until 6).associate { "Game Boy/Game $it.gbc" to bytes })
            f.roots(1)
            assertTrue(claimsComplete(scan(f)))
            val launches = GameLaunches.forTesting(f.store)
            val games = (0 until 6).map { gameOf(f, "root-0-file-Game Boy/Game $it.gbc") }
            val targets = games.associateWith { launches.source(it.toString()) as LaunchSource.Ready }.mapValues { it.value.treeUri to it.value.documentId }
            set(f, games[0], GameStateField.Favorite, true)
            set(f, games[2], GameStateField.Favorite, true)
            val session = played(f, games[0])
            val history = PlayHistory(f.store).session(session)
            val root = f.store.assetTransaction {
                execSQL("INSERT OR IGNORE INTO platform VALUES ('psx',1)")
                usePrepared("SELECT rootId FROM library_root LIMIT 1") { check(it.step()); UUID.fromString(it.getText(0)) }
            }
            f.treeFiles = mapOf("root-0" to f.treeFiles.getValue("root-0") + ("Game Boy/Game 6.gbc" to bytes))
            var mapping: ManualMappingRecord? = null
            f.beforeQuery = { _, directory, _ ->
                if (mapping == null && directory != "root-0") runBlocking {
                    set(f, games[1], GameStateField.Hidden, true)
                    set(f, games[2], GameStateField.Favorite, null)
                    mapping = (ManualMappings(f.store, f.store.snapshot().generation).record(ManualMappingChange(UUID.randomUUID(),
                        UUID.randomUUID(), root, ManualMappingScope.Root, sha256(root.toString()), null, null, "psx", null))
                        as ManualMappingResult.Recorded).value
                }
            }
            val pending = scan(f)
            f.beforeQuery = { _, _, _ -> }
            val next = scan(f)
            assertTrue("after the edits the library publishes (pending scan: $pending): $next",
                next is LibraryScanStatus.Published || next is LibraryScanStatus.UpToDate)
            val recorded = requireNotNull(mapping) { "the edits ran during the pending scan" }

            for (game in games) {
                val source = launches.source(game.toString())
                assertTrue("$game still launches: $source", source is LaunchSource.Ready)
                val ready = source as LaunchSource.Ready
                assertEquals("$game keeps its exact launch target", targets.getValue(game), ready.treeUri to ready.documentId)
            }
            val ids = gameIds(f)
            assertEquals("the six games and the new one, each once", 7, ids.size)
            assertEquals(7, ids.distinct().size)
            assertTrue(ids.containsAll(games.map { it.toString() }))
            val choices = states(f).associate { it[0] to (it[1] to it[2]) }
            assertEquals("the Favorite made before the scan", "1" to null, choices[games[0].toString()])
            assertEquals("the hide made during the scan", null to "1", choices[games[1].toString()])
            assertEquals("the Favorite removed during the scan stays removed", null to null, choices[games[2].toString()])
            assertEquals("play history is untouched", history, PlayHistory(f.store).session(session))
            val current = f.store.manualMappings().current(recorded.mappingId)
            assertTrue("the correction is still recorded: $current", current is ManualMappingCurrent.Found)
            assertEquals("the correction is kept", "psx", (current as ManualMappingCurrent.Found).value.selectedPlatformId)
        }
    }

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        /** The scan's provider retry backoff starts at 1 s and doubles (MidScanFailureTest waits the same). */
        const val RETRY_WAIT = 2_500L
        /** Past ScanDirectoryAdapter's 30-second attempt deadline. */
        const val STALL = 31_000L
    }
}
