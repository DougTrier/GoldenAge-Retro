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
import androidx.room.execSQL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 192 and 192 C1: the out-of-view ids and the shown games are read within a hard limit through the real
 * reader, from one snapshot, complete or refused whole; each id's size is measured before it is read; the session's
 * lifecycle and failures keep their own names. Research: rommapp/romm#3992 (a small request still read the whole
 * library), android/architecture-components-samples#289 (an oversized read failed allocation), SQLite LIMIT semantics
 * (a negative LIMIT is no limit). Every cast follows a named assertion of its type.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBoundedReadTest {
    private class Provider(val folders: List<Pair<String, String>>) : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) =
            parentDocument == childDocument
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = folders
    }

    private class Grants : LibraryFolderGrants {
        val persisted = mutableSetOf<Uri>()
        override fun hasPersistedRead(uri: Uri) = uri in persisted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean { persisted += uri; return true }
        override fun releasePersistedRead(uri: Uri) { persisted -= uri }
    }

    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    /** Nine games, three in each of three system folders, scanned and published. */
    private suspend fun library(f: LibraryScanFixture): LibraryFolderSelection {
        val bytes = cartridge()
        f.treeFiles = mapOf("root-0" to
            (0..2).flatMap { s -> (0..2).map { "System $s/Game $s-$it.gbc" to bytes } }.toMap())
        f.roots(1)
        val folders = LibraryFolderSelection.forTesting(Grants(), StoreLibraryFolderRoots(f.store),
            LibraryFolderScopes(f.store, Provider((0..2).map { "root-0-dir-System $it" to "System $it" }))) {
            "personal"
        }
        publish(f)
        return folders
    }

    private suspend fun publish(f: LibraryScanFixture) {
        val scanned = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
            publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true,
            fastPath = true).scanGames()
        assertTrue("prerequisite: scanned ($scanned)", scanned is LibraryScanStatus.Published)
        val browse = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("prerequisite: browse published ($browse)", browse is LibraryBrowseResult.Published)
    }

    private suspend fun rootId(f: LibraryScanFixture) = f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId='root-0'") { check(it.step()); it.getText(0) }
    }

    /**
     * Damages exactly one row of [f]'s own uniquely named disposable store through a separate raw connection whose
     * foreign keys are off for that connection only (193 C1, F5); the store's own connections and writer policy are
     * never reconfigured. A refused damage is a prerequisite red, never a named one.
     */
    private fun damageOwned(f: LibraryScanFixture, sql: String, row: Long) {
        val file = DatabaseGenerations.activeFile(InstrumentationRegistry.getInstrumentation().targetContext, f.name)
        BundledSQLiteDriver().open(file.path).use { db ->
            db.execSQL("PRAGMA busy_timeout=5000")
            db.execSQL("PRAGMA foreign_keys=OFF")
            assertEquals("prerequisite: foreign keys are off on this raw connection only", 0L,
                db.prepare("PRAGMA foreign_keys").use { check(it.step()); it.getLong(0) })
            db.prepare(sql).use { it.bindLong(1, row); it.step() }
            assertEquals("prerequisite: exactly one owned row is damaged", 1L,
                db.prepare("SELECT changes()").use { check(it.step()); it.getLong(0) })
        }
    }

    /**
     * The one browse entry of [f]'s current shown head holding [game] (195): an older build may hold the same game, so
     * the row is identified by its rowid, after proving it is the head's only such entry and exactly the one row the
     * executed bounded REMOVED statement returns for it.
     */
    private fun headRow(f: LibraryScanFixture, game: String): Long {
        val file = DatabaseGenerations.activeFile(InstrumentationRegistry.getInstrumentation().targetContext, f.name)
        return BundledSQLiteDriver().open(file.path).use { db ->
            val rows = db.prepare("SELECT e.rowid FROM library_browse_head h JOIN library_browse_entry e " +
                "ON e.browseId=h.browseId WHERE h.scopeKind='local_library' AND e.gameId=?").use {
                it.bindText(1, game)
                buildList { while (it.step()) add(it.getLong(0)) }
            }
            assertEquals("prerequisite: the target is exactly one entry of the shown head", 1, rows.size)
            val seen = db.prepare("SELECT COUNT(*) FROM (${LibraryBrowseReader.BOUNDED_REMOVED_GAMES}) WHERE gameId=?")
                .use { it.bindText(1, game); check(it.step()); it.getLong(0) }
            assertEquals("prerequisite: the executed bounded read sees exactly this one row", 1L, seen)
            rows.single()
        }
    }

    private suspend fun catalog(f: LibraryScanFixture) = LibraryBrowseCatalog.forTesting(f.store, "en-US")

    private suspend fun excluded(f: LibraryScanFixture, limit: Int) = catalog(f).excludedGames(limit)

    /** [read] as a [T] after a named assertion of its type (192 C1): a wrong outcome is that red, never a cast. */
    private inline fun <reified T : LibraryBoundedRead> expect(what: String, read: LibraryBoundedRead): T {
        assertTrue("$what ($read)", read is T)
        return read as T
    }

    private suspend fun searchIds(f: LibraryScanFixture): Set<UUID> {
        val read = SearchLibrary.read(catalog(f))
        assertTrue("prerequisite: the search list is read ($read)", read is SearchLibraryRead.Ready)
        return (read as SearchLibraryRead.Ready).games.map { UUID.fromString(it.gameId) }.toSet()
    }

    /** A reader of [f]'s store whose read is held, after its claim, in the existing beforeRead seam until [gate]. */
    private suspend fun held(f: LibraryScanFixture, entered: CompletableDeferred<Unit>,
        gate: CompletableDeferred<Unit>) =
        LibraryBrowseReader.forTesting(f.store, "en-US") { entered.complete(Unit); gate.await() }

    /** Whether one EXPLAIN QUERY PLAN line reads [table], in either SQLite form: `TABLE x AS a` or the alias alone. */
    private fun uses(line: String, table: String, alias: String) =
        table in line || Regex("^(SCAN|SEARCH) $alias( |$)").containsMatchIn(line)

    @Test fun b01UntickedMembershipIsCompleteAndMatchesTheWholeReadAndTheShownList() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            assertTrue(folders.setTicked(rootId(f), "root-0-dir-System 1", false))
            val whole = catalog(f).outOfViewGames().map(UUID::fromString).toSet()
            val bounded = expect<LibraryBoundedRead.Excluded>("the out-of-view games are read complete", excluded(f, 3))
            assertEquals("exactly System 1's three games", 3, bounded.ids.size)
            assertEquals("the bounded read is the whole read's membership", whole, bounded.ids)
            val shown = expect<LibraryBoundedRead.Shown>(
                "the six shown games are read complete, the three out of view left out", catalog(f).shownGames(6, 3))
            assertEquals("the shown games are the search list's, read independently", searchIds(f),
                shown.games.map { it.gameId }.toSet())
            assertEquals(6L, LibraryShelf.forTesting(f.store).platforms().first)
            assertTrue("no shown game is out of view", shown.games.none { it.gameId in bounded.ids })
            assertEquals(bounded.ids, shown.excluded)
        }
    }

    @Test fun b02OneOverTheLimitIsRefusedWholeNeverTruncated() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            assertTrue(folders.setTicked(rootId(f), "root-0-dir-System 1", false))
            val over = expect<LibraryBoundedRead.TooMany>("limit 2 is TooMany", excluded(f, 2))
            assertEquals(LibraryBoundedSet.EXCLUDED, over.set)
            assertEquals(2, over.limit)
            assertTrue("limit 3 is complete", excluded(f, 3) is LibraryBoundedRead.Excluded)
            val shownOver = expect<LibraryBoundedRead.TooMany>("five shown is TooMany", catalog(f).shownGames(5, 3))
            assertEquals(LibraryBoundedSet.SHOWN, shownOver.set)
            val excludedOver = expect<LibraryBoundedRead.TooMany>("two out of view is TooMany in a shown read",
                catalog(f).shownGames(6, 2))
            assertEquals(LibraryBoundedSet.EXCLUDED, excludedOver.set)
            assertEquals(0, expect<LibraryBoundedRead.TooMany>("limit 0 is TooMany", excluded(f, 0)).limit)
        }
    }

    @Test fun b03RemovedFolderMembershipIsDistinctAndCapped() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            val id = rootId(f)
            assertTrue(folders.setTicked(id, "root-0-dir-System 1", false))
            assertTrue(folders.remove(id))
            val whole = catalog(f).outOfViewGames().map(UUID::fromString).toSet()
            val all = expect<LibraryBoundedRead.Excluded>("the removed folder's games are read complete",
                excluded(f, 9))
            assertEquals("every removed game, each once though System 1 is also unticked", 9, all.ids.size)
            assertEquals(whole, all.ids)
            assertTrue("eight is TooMany", excluded(f, 8) is LibraryBoundedRead.TooMany)
            val shown = expect<LibraryBoundedRead.Shown>("nothing shown is read complete", catalog(f).shownGames(0, 9))
            assertTrue("nothing is shown from a removed folder", shown.games.isEmpty())
        }
    }

    @Test fun b04InvalidLimitsAreRefusedBeforeTheSessionIsUsedAndASessionIsSingleUse() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val session = catalog(f)
            for (limit in listOf(-1, LibraryBoundedRead.MAX_IDS + 1, Int.MAX_VALUE, Int.MIN_VALUE)) {
                assertEquals("$limit is InvalidArgument", LibraryBoundedRead.InvalidArgument,
                    session.excludedGames(limit))
                assertEquals("$limit shown is InvalidArgument", LibraryBoundedRead.InvalidArgument,
                    session.shownGames(limit, 0))
                assertEquals("$limit excluded is InvalidArgument", LibraryBoundedRead.InvalidArgument,
                    session.shownGames(0, limit))
            }
            assertTrue("the session is still unused", session.excludedGames(0) is LibraryBoundedRead.Excluded)
            assertEquals("a bounded read is single-use", LibraryBoundedRead.Closed, session.excludedGames(0))
            assertEquals(LibraryBrowseView.Closed, session.firstPage())
            val page = catalog(f)
            assertTrue(page.firstPage() is LibraryBrowseView.Page)
            assertEquals("a paged session cannot also read bounded", LibraryBoundedRead.Closed, page.excludedGames(0))
        }
    }

    @Test fun b05TheStampBindsHeadAndChoicesButNotTicksAndAChangedGenerationIsRefused() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            val first = expect<LibraryBoundedRead.Shown>("prerequisite: the nine games are read",
                catalog(f).shownGames(9, 0))
            val game = first.games.first()
            val snapshot = f.store.snapshot()
            val write = f.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
                game.gameId, GameStateField.Hidden, game.identityLinkRevision, 0, true))
            assertTrue("prerequisite: $write", write is GameStateWrite.Durable)
            val chosen = expect<LibraryBoundedRead.Shown>("prerequisite: the eight games are read",
                catalog(f).shownGames(9, 0))
            assertNotEquals("a choice write changes the stamp", first.stamp, chosen.stamp)
            assertTrue(chosen.games.none { it.gameId == game.gameId })
            assertTrue(folders.setTicked(rootId(f), "root-0-dir-System 1", false))
            val unticked = expect<LibraryBoundedRead.Excluded>("prerequisite: the unticked games are read",
                excluded(f, 9))
            assertEquals("D-192-1: ticks carry no revision, so the stamp alone is unchanged", chosen.stamp,
                unticked.stamp)
            assertNotEquals("so membership is compared as ids", chosen.excluded, unticked.ids)
            publish(f)
            val republished = expect<LibraryBoundedRead.Excluded>("prerequisite: the new head is read", excluded(f, 9))
            assertNotEquals("a new browse head changes the stamp", unticked.stamp, republished.stamp)
            val other = UUID.randomUUID()
            f.store.assetTransaction { execSQL("UPDATE library_browse_build SET ownerGeneration='$other'") }
            assertEquals("a changed store generation is refused as StoreChanged", LibraryBoundedRead.StoreChanged,
                excluded(f, 9))
        }
    }

    @Test fun b06DamagedOversizedAndMalformedIdsAreInvalidNeverEmptyOrTruncated() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            val first = expect<LibraryBoundedRead.Shown>("prerequisite: the nine games are read",
                catalog(f).shownGames(9, 0))
            val snapshot = f.store.snapshot()
            val game = first.games.first()
            val write = f.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
                game.gameId, GameStateField.Hidden, game.identityLinkRevision, 0, true))
            assertTrue("prerequisite: $write", write is GameStateWrite.Durable)
            f.store.assetTransaction { execSQL("UPDATE library_game_state SET hidden=7") }
            assertEquals("a damaged choice is invalid, never an empty list", LibraryBoundedRead.InvalidView,
                catalog(f).shownGames(9, 0))
            assertTrue(folders.remove(rootId(f)))
            val removed = expect<LibraryBoundedRead.Excluded>("prerequisite: the removed games are read",
                excluded(f, 9))
            val target = removed.ids.first().toString()
            // 193 C1 (F5): the entry's (originBuildId, gameId) foreign key refuses this damage on the store's own
            // connections, so it is prepared on a separate raw connection to this fixture's own file only.
            // 195 (root's 193 native: 2 rows matched): the head's own entry, by rowid, proved to be the one row the
            // executed bounded read returns; every damage then changes exactly that row.
            val row = headRow(f, target)
            fun damage(sql: String) = damageOwned(f, sql, row)
            // A valid id followed by 100,000 more characters: only a byte-length check refuses it.
            damage("UPDATE library_browse_entry SET gameId=gameId||hex(zeroblob(50000)) WHERE rowid=?")
            assertEquals("an oversized id is invalid, never truncated or skipped", LibraryBoundedRead.InvalidView,
                excluded(f, 9))
            damage("UPDATE library_browse_entry SET gameId=CAST(substr(gameId,1,36) AS BLOB) WHERE rowid=?")
            assertEquals("a BLOB id is invalid, never skipped", LibraryBoundedRead.InvalidView, excluded(f, 9))
            damage("UPDATE library_browse_entry SET gameId=upper(CAST(gameId AS TEXT)) WHERE rowid=?")
            assertEquals("a non-canonical id is invalid, never skipped", LibraryBoundedRead.InvalidView, excluded(f, 9))
        }
    }

    @Test fun b06bTheExecutedReadsStartFromTheShownListsHeadAndSearchItsEntriesByIndex() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            // 193 C1 (F4): a second publication leaves non-head entries where retention keeps them; the executed
            // bounded pair is explained, the old whole-read text is not what the bounded read runs.
            // 195 (root's 193 native: the unchanged tree scanned UpToDate): a genuine tenth cartridge is added, so the
            // second scan really publishes, and retained non-head entries are proved before any plan is read.
            val tree = f.treeFiles.getValue("root-0")
            f.treeFiles = mapOf("root-0" to tree + ("System 0/Game 0-9.gbc" to cartridge()))
            publish(f)
            val retained = f.store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM library_browse_entry WHERE browseId<>" +
                    "(SELECT browseId FROM library_browse_head WHERE scopeKind='local_library')") {
                    check(it.step()); it.getLong(0)
                }
            }
            assertTrue("prerequisite: a second build left non-head entries ($retained)", retained > 0)
            val cte = Regex("^(SCAN|SEARCH) (ids|up|u)( |$)")
            for (predicate in listOf(LibraryBrowseReader.BOUNDED_REMOVED_GAMES,
                LibraryFolderScopeQueries.UNTICKED_GAMES)) {
                val plan = f.store.assetTransaction {
                    usePrepared("EXPLAIN QUERY PLAN ${LibraryBrowseReader.boundedIdsSql(predicate)}") {
                        it.bindLong(1, PLANNED_CAP)
                        buildList { while (it.step()) add(it.getText(3)) }
                    }
                }
                val tables = plan.filter { it.startsWith("SCAN") || it.startsWith("SEARCH") }
                    .filterNot(cte::containsMatchIn)
                assertTrue("the read starts from the shown list's head: $plan",
                    tables.firstOrNull()?.let { uses(it, "library_browse_head", "h") } == true)
                assertTrue("its entries are searched by browse id through an index: $plan", tables.any {
                    it.startsWith("SEARCH") && uses(it, "library_browse_entry", "e") && "browseId=" in it &&
                        ("INDEX" in it || "PRIMARY KEY" in it)
                })
                assertTrue("never a scan of every build's entries: $plan",
                    tables.none { it.startsWith("SCAN") && uses(it, "library_browse_entry", "e") })
            }
        }
    }

    /**
     * INV-608 (October 25, 2026): the executed out-of-view reads, wrapped in the selected-copy check, found each
     * excluded game's entry by its (browse id, game id) key; in 1.33.0.0 that check adds nothing (baseline 622 off).
     * Unpinned,
     * the planner scanned every build's entries once per excluded game; on the Odin's library (1,000 excluded,
     * 118,905 entries) the read held the writer for minutes and
     * the Library stayed on "Loading your library…". The whole REMOVED read keeps its one outer scan (193).
     */
    @Test fun b13ExecutedOutOfViewReadsFindEachExcludedEntryByItsKey() = runBlocking {
        withLibraryScanFixture { f ->
            suspend fun plan(sql: String, cap: Long?) = f.store.assetTransaction {
                usePrepared("EXPLAIN QUERY PLAN $sql") { statement ->
                    if (cap != null) statement.bindLong(1, cap)
                    buildList { while (statement.step()) add(statement.getText(3)) }
                }
            }
            val cte = Regex("^(SCAN|SEARCH) (ids|up|u|excluded)( |$)")
            // In 1.33.0.0 no copy shown once stands in for an excluded game (baseline 622 off, 2026-11-25): the
            // selected-copy check adds no per-game lookup at all, so there is nothing left to scan once per game.
            for (predicate in listOf(LibraryBrowseReader.BOUNDED_REMOVED_GAMES, LibraryBrowseReader.REMOVED_GAMES,
                LibraryFolderScopeQueries.UNTICKED_GAMES)) {
                assertEquals("no copy lookup is added", predicate, LibraryBrowseReader.withoutAvailableCopy(predicate))
            }
            val bounded = listOf(LibraryBrowseReader.BOUNDED_REMOVED_GAMES, LibraryFolderScopeQueries.UNTICKED_GAMES)
                .map { LibraryBrowseReader.boundedIdsSql(LibraryBrowseReader.withoutAvailableCopy(it)) to PLANNED_CAP }
            for ((sql, cap) in bounded) {
                val tables = plan(sql, cap).filter { it.startsWith("SCAN") || it.startsWith("SEARCH") }
                    .filterNot(cte::containsMatchIn)
                assertTrue("the bounded executed read never scans every build's entries: $tables",
                    tables.none { it.startsWith("SCAN") && uses(it, "library_browse_entry", "e") })
            }
        }
    }

    @Test fun b07ASecondReadWhileOneIsHeldIsBusyAndTheHeldReadStillCompletes() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val reader = held(f, entered, gate)
            val first = async { reader.excluded(0) }
            entered.await()
            assertEquals("a second read while one is held is Busy", LibraryBoundedRead.Busy, reader.excluded(0))
            gate.complete(Unit)
            expect<LibraryBoundedRead.Excluded>("the held read then completes", first.await())
            assertEquals("and the session is then Closed", LibraryBoundedRead.Closed, reader.excluded(0))
        }
    }

    @Test fun b08AReadClosedWhileHeldIsCancelledNeverComplete() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val reader = held(f, entered, gate)
            val first = async { reader.excluded(0) }
            entered.await()
            reader.close()
            gate.complete(Unit)
            assertEquals("a read closed while held is Cancelled, never complete", LibraryBoundedRead.Cancelled,
                first.await())
            assertEquals("and the session is Closed", LibraryBoundedRead.Closed, reader.excluded(0))
        }
    }

    @Test fun b09AReadWhoseCallerIsCancelledWhileHeldIsCancelled() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val entered = CompletableDeferred<Unit>()
            val reader = held(f, entered, CompletableDeferred())
            var result: LibraryBoundedRead? = null
            val caller = launch { result = reader.excluded(0) }
            entered.await()
            caller.cancel()
            caller.join()
            assertEquals("a read whose caller is cancelled while held is Cancelled", LibraryBoundedRead.Cancelled,
                result)
            assertEquals("and the session is Closed", LibraryBoundedRead.Closed, reader.excluded(0))
        }
    }

    @Test fun b10NoViewAndAnotherLocaleAreNamedNeverEmpty() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            assertEquals("an unpublished store is NoView, never empty", LibraryBoundedRead.NoView,
                LibraryBrowseReader.forStore(f.store, "en-US").excluded(0))
        }
        withLibraryScanFixture { f ->
            library(f)
            assertEquals("another locale's reader is LocaleChanged", LibraryBoundedRead.LocaleChanged,
                LibraryBrowseReader.forStore(f.store, "fr-FR").excluded(0))
        }
    }

    @Test fun b11AStatementTheStoreCannotPrepareIsUnavailableNeverEmpty() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            // 193: dropping the table would also drop its membership-clock triggers and refuse the read earlier, by
            // its own name; a renamed column keeps the clock trusted and only the statement unpreparable.
            f.store.assetTransaction {
                execSQL("ALTER TABLE library_root_include RENAME COLUMN documentId TO folderId")
            }
            assertEquals("a statement the store cannot prepare is Unavailable, never empty",
                LibraryBoundedRead.Unavailable, excluded(f, 9))
        }
    }

    @Test fun b12AnUntickAdvancesTheDistinctScopeAuthorityWhileTheStampStaysItsOwn() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            val first = expect<LibraryBoundedRead.Shown>("prerequisite: the nine games are read",
                catalog(f).shownGames(9, 0))
            assertTrue(folders.setTicked(rootId(f), "root-0-dir-System 1", false))
            val unticked = expect<LibraryBoundedRead.Excluded>("prerequisite: the unticked games are read",
                excluded(f, 9))
            assertEquals("the read stamp keeps its own meaning", first.stamp, unticked.stamp)
            assertTrue("an untick advances the scope authority (${first.authority} then ${unticked.authority})",
                unticked.authority.membershipRevision > first.authority.membershipRevision)
        }
    }

    private companion object {
        /** An independently chosen positive cap for the plans: the largest the reader binds. */
        const val PLANNED_CAP = 10_001L
    }
}
