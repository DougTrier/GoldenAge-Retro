/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.net.Uri
import androidx.room.execSQL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 193: the Library's shown-list membership has a durable guarded clock, and a checked hide is admitted only
 * while its selection's scope authority holds, checked inside the same write transaction as the hide. Research:
 * MITRE CWE-367 (separate check and use can be interleaved; CVE-2015-1743 example), SQLite forum 843e9b7f8f8f3398
 * (stale reads around a failed read-to-write upgrade need fresh authority). Every cast follows a named assertion.
 */
@RunWith(AndroidJUnit4::class)
class LibraryMembershipAuthorityTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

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
        val scanned = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
            publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true,
            fastPath = true).scanGames()
        assertTrue("prerequisite: scanned ($scanned)", scanned is LibraryScanStatus.Published)
        val browse = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("prerequisite: browse published ($browse)", browse is LibraryBrowseResult.Published)
        return folders
    }

    private suspend fun rootId(f: LibraryScanFixture) = f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId='root-0'") { check(it.step()); it.getText(0) }
    }

    /** The bounded shown selection now, after a named assertion that it was read complete. */
    private suspend fun selection(f: LibraryScanFixture, what: String): LibraryBoundedRead.Shown {
        val read = LibraryBrowseCatalog.forTesting(f.store, "en-US").shownGames(9, 9)
        assertTrue("$what ($read)", read is LibraryBoundedRead.Shown)
        return read as LibraryBoundedRead.Shown
    }

    private suspend fun clock(store: DurableStore) = store.assetTransaction { LibraryMembershipEpoch.current(this) }

    /** A checked hide of [game] under [authority], as the store's own command, with its own [operationId]. */
    private suspend fun checked(f: LibraryScanFixture, game: LibraryGamePreview, authority: LibraryScopeAuthority,
        operationId: UUID = UUID.randomUUID()): CheckedGameStateSet {
        val snapshot = f.store.snapshot()
        return CheckedGameStateSet(GameStateSet(snapshot.generation, snapshot.epoch, operationId, game.gameId,
            GameStateField.Hidden, game.identityLinkRevision, game.hiddenRevision, true), authority)
    }

    /** Every durable trace a choice write leaves: meta, receipts, inverses, choices and choice counts. */
    private suspend fun ledger(store: DurableStore): List<String> = store.assetTransaction {
        listOf("SELECT revision,receiptCount,receiptBytes FROM store_meta", "SELECT COUNT(*) FROM operation_receipt",
            "SELECT COUNT(*) FROM library_game_state_receipt", "SELECT COUNT(*) FROM undo_operation",
            "SELECT COUNT(*) FROM library_game_state_undo",
            "SELECT group_concat(gameId||':'||IFNULL(hidden,'-')) FROM library_game_state",
            "SELECT group_concat(hiddenCount) FROM library_browse_choice_count").map { query ->
            usePrepared(query) { s ->
                check(s.step())
                (0 until s.getColumnCount()).joinToString("|") { if (s.isNull(it)) "∅" else s.getText(it) }
            }
        }
    }

    private suspend fun triggers(store: DurableStore): List<String> = store.assetTransaction {
        usePrepared("SELECT sql FROM ${LibraryMembershipEpoch.TRIGGER_TABLE} ORDER BY name") {
            buildList { while (it.step()) add(it.getText(0)) }
        }
    }

    @Test fun m01AFreshStoreStartsTheClockAtZeroWithItsExactTriggersAndReopeningRepairsNothing() {
        val name = "persistence-test-membership-${UUID.randomUUID()}.db"
        try {
            runBlocking {
                var store = DurableStore.open(context, name)
                try {
                    store.snapshot()
                    assertEquals("a fresh clock is installed at 0", MembershipClock.Valid(0), clock(store))
                    assertEquals("with exactly its definitions", LibraryMembershipEpoch.definitions.sorted(),
                        triggers(store).sorted())
                    store.assetTransaction {
                        execSQL("DROP TRIGGER library_membership_clock_library_root_include_delete")
                    }
                } finally { store.close() }
                store = DurableStore.open(context, name)
                try {
                    store.snapshot()
                    assertEquals("a reopened store repairs nothing: the damaged clock stays unavailable",
                        MembershipClock.Unavailable, clock(store))
                } finally { store.close() }
            }
        } finally { runBlocking { deleteTestDatabase(context, name) } }
    }

    @Test fun m02AStagedMigrationKeepsTheSourceAndEveryRowAndInstallsTheClockAtZero() {
        val name = "migration-test-membership-${UUID.randomUUID()}.db"
        try {
            val game = UUID.randomUUID()
            val source = legacy55(context, name, UUID.randomUUID(), game)
            val bytes = source.readBytes()
            val fingerprint = DatabaseGenerations.fingerprint(source, 55)
            val before = existingRows(source)
            val active = runBlocking {
                val store = DurableStore.open(context, name)
                try {
                    store.snapshot()
                    assertEquals("the migrated clock is installed at 0", MembershipClock.Valid(0), clock(store))
                    assertEquals("with exactly its definitions", LibraryMembershipEpoch.definitions.sorted(),
                        triggers(store).sorted())
                } finally { store.close() }
                DatabaseGenerations.activeFile(context, name)
            }
            assertEquals(55L, version(source))
            assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
            assertArrayEquals("the source is kept unchanged", bytes, source.readBytes())
            assertEquals("every schema-55 value is kept", fingerprint, DatabaseGenerations.fingerprint(active, 55))
            assertEquals(before, existingRows(active))
            assertEquals("193 C1: the active file fingerprints at the current version, clock included", 64,
                DatabaseGenerations.fingerprint(active, DatabaseGenerations.VERSION).length)
        } finally { runBlocking { deleteTestDatabase(context, name) } }
    }

    @Test fun m03AMissingOrAlteredTriggerIsUnavailableAndAHideUnderItWritesNothing() = runBlocking {
        for (damage in listOf("DROP TRIGGER library_membership_clock_scan_observation_delete",
            "DROP TRIGGER library_membership_clock_guard_delete")) {
            withLibraryScanFixture { f ->
                library(f)
                val plan = selection(f, "prerequisite: the nine games are read")
                val before = ledger(f.store)
                f.store.assetTransaction { execSQL(damage) }
                assertEquals("a damaged clock refuses the selection by name ($damage)",
                    LibraryBoundedRead.ScopeAuthorityUnavailable,
                    LibraryBrowseCatalog.forTesting(f.store, "en-US").shownGames(9, 9))
                assertEquals("a hide under a damaged clock is refused by name ($damage)",
                    GameStateWrite.ScopeUnavailable,
                    f.store.setGameStateChecked(checked(f, plan.games.first(), plan.authority)))
                assertEquals("and writes nothing ($damage)", before, ledger(f.store))
            }
        }
        withLibraryScanFixture { f ->
            library(f)
            val altered = LibraryMembershipEpoch.definitions.single {
                it.startsWith("CREATE TRIGGER library_membership_clock_library_root_include_insert ")
            }
            f.store.assetTransaction {
                execSQL("DROP TRIGGER library_membership_clock_library_root_include_insert")
                execSQL(altered.replace("revision=revision+1", "revision=revision"))
            }
            assertEquals("an altered trigger is unavailable", MembershipClock.Unavailable, clock(f.store))
        }
    }

    @Test fun m04TheClockNeverReachesAnUnreadableValueAndExhaustionIsNamed() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            val guard = LibraryMembershipEpoch.definitions.single {
                it.startsWith("CREATE TRIGGER library_membership_clock_guard_update ")
            }
            f.store.assetTransaction {
                execSQL("DROP TRIGGER library_membership_clock_guard_update")
                execSQL("UPDATE library_membership_epoch SET revision=${LibraryMembershipEpoch.LAST - 1}")
                execSQL(guard)
            }
            assertEquals("prerequisite: one step before the last value",
                MembershipClock.Valid(LibraryMembershipEpoch.LAST - 1), clock(f.store))
            val id = rootId(f)
            val touch = "UPDATE library_root SET availability=availability WHERE rootId='$id'"
            f.store.assetTransaction { execSQL(touch) }
            assertEquals("the clock stops at its last readable value", MembershipClock.Exhausted, clock(f.store))
            assertEquals("an exhausted clock issues no authority", LibraryBoundedRead.ScopeAuthorityExhausted,
                LibraryBrowseCatalog.forTesting(f.store, "en-US").shownGames(9, 9))
            val further = runCatching { f.store.assetTransaction { execSQL(touch) } }.exceptionOrNull()
            assertTrue("a further membership change is refused by name ($further)",
                further?.message.orEmpty().contains("membership clock"))
            assertFalse("and a folder change through the app is refused", folders.setTicked(id, "root-0-dir-System 2",
                false))
            val forced = runCatching {
                f.store.assetTransaction { execSQL("UPDATE library_membership_epoch SET revision=revision+1") }
            }
            assertTrue("the guard refuses passing the last value (${forced.exceptionOrNull()})", forced.isFailure)
            assertEquals("the clock never reaches an unreadable value", MembershipClock.Exhausted, clock(f.store))
        }
    }

    @Test fun m05AnUntickAndRetickAdvanceTheAuthorityAndAStalePlanIsRefused() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            val plan = selection(f, "prerequisite: the nine games are read")
            val id = rootId(f)
            assertTrue(folders.setTicked(id, "root-0-dir-System 1", false))
            assertTrue(folders.selectAll(id))
            val again = selection(f, "prerequisite: the nine games are read again")
            assertEquals("the same games are out of view again", plan.excluded, again.excluded)
            assertEquals("and shown", plan.games.map { it.gameId }, again.games.map { it.gameId })
            assertNotEquals("ABA advances the membership authority", plan.authority, again.authority)
            val before = ledger(f.store)
            assertEquals("the stale plan's hide is refused", GameStateWrite.ScopeChanged,
                f.store.setGameStateChecked(checked(f, plan.games.first(), plan.authority)))
            assertEquals("and writes nothing", before, ledger(f.store))
        }
    }

    @Test fun m06AnUnchangedAuthorityAdmitsTheCheckedHide() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val plan = selection(f, "prerequisite: the nine games are read")
            val game = plan.games.first()
            assertEquals("an unchanged authority admits the hide", CheckedShelfWrite.Saved,
                LibraryShelf.forTesting(f.store).hideChecked(game, plan.authority))
            val after = selection(f, "prerequisite: the eight games are read")
            assertTrue("the game is hidden", after.games.none { it.gameId == game.gameId })
            assertEquals("a plan's own hide keeps its membership authority",
                plan.authority.membershipRevision, after.authority.membershipRevision)
        }
    }

    @Test fun m07AChangeAfterTheReadIsRefusedBeforeAnyReceiptInverseOrChoice() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            val plan = selection(f, "prerequisite: the nine games are read")
            assertTrue(folders.setTicked(rootId(f), "root-0-dir-System 1", false))
            val before = ledger(f.store)
            val command = checked(f, plan.games.first(), plan.authority)
            assertEquals("a hide after a change is ScopeChanged", GameStateWrite.ScopeChanged,
                f.store.setGameStateChecked(command))
            assertEquals("no receipt, inverse, choice or count was written", before, ledger(f.store))
            assertEquals("no receipt", null,
                f.store.assetTransaction { OperationReceipts.find(this, command.set.operationId) })
        }
    }

    @Test fun m08AChangeBetweenAPlansHidesRefusesTheLaterHideAndKeepsTheEarlier() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            val plan = selection(f, "prerequisite: the nine games are read")
            val (first, second) = plan.games.take(2)
            val shelf = LibraryShelf.forTesting(f.store)
            assertEquals("prerequisite: the first hide is kept", CheckedShelfWrite.Saved,
                shelf.hideChecked(first, plan.authority))
            assertTrue(folders.remove(rootId(f)))
            val before = ledger(f.store)
            assertEquals("the second hide after a removal is refused", CheckedShelfWrite.ScopeChanged,
                shelf.hideChecked(second, plan.authority))
            assertEquals("and writes nothing", before, ledger(f.store))
            assertTrue("the first stays hidden", ledger(f.store)[5].contains("${first.gameId}:1"))
        }
    }

    @Test fun m09AReplayKeepsItsOutcomeAndAnotherAuthorityCannotReuseTheOperation() = runBlocking {
        withLibraryScanFixture { f ->
            val folders = library(f)
            val plan = selection(f, "prerequisite: the nine games are read")
            val command = checked(f, plan.games.first(), plan.authority)
            val written = f.store.setGameStateChecked(command)
            assertTrue("prerequisite: the hide is durable ($written)", written is GameStateWrite.Durable)
            assertTrue(folders.setTicked(rootId(f), "root-0-dir-System 1", false))
            assertEquals("a replay after a scope change keeps its committed outcome", written,
                f.store.setGameStateChecked(command))
            val other = command.copy(authority = command.authority.copy(membershipRevision =
                command.authority.membershipRevision + 1))
            assertEquals("another authority reuses the operation id", GameStateWrite.OperationIdReused,
                f.store.setGameStateChecked(other))
            assertEquals("an unchecked command with the same id reuses it", GameStateWrite.OperationIdReused,
                f.store.setGameState(command.set))
        }
    }

    @Test fun m10AnUndoOfACheckedHideRestoresThePriorChoice() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val plan = selection(f, "prerequisite: the nine games are read")
            val game = plan.games.first()
            val command = checked(f, game, plan.authority)
            val written = f.store.setGameStateChecked(command)
            assertTrue("prerequisite: the hide is durable ($written)", written is GameStateWrite.Durable)
            val snapshot = f.store.snapshot()
            val undone = f.store.undoGameState(GameStateUndo(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
                command.set.operationId, (written as GameStateWrite.Durable).revision, game.gameId,
                GameStateField.Hidden, game.identityLinkRevision))
            assertTrue("the undo is durable ($undone)", undone is GameStateWrite.Durable)
            val after = selection(f, "prerequisite: the nine games are read again")
            assertTrue("the game is shown again", after.games.any { it.gameId == game.gameId })
        }
    }

    @Test fun m11DirectSqlOnFoldersTicksAndGenerationsAdvancesTheClock() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val id = rootId(f)
            for (sql in listOf("UPDATE library_root SET availability=availability WHERE rootId='$id'",
                "INSERT INTO library_root_include(rootId,documentId,displayName) VALUES ('$id','root-0-dir-X','X')",
                "UPDATE scan_generation SET rootId=rootId WHERE rowid=(SELECT min(rowid) FROM scan_generation)")) {
                val before = clock(f.store)
                assertTrue("prerequisite: a valid clock ($before)", before is MembershipClock.Valid)
                f.store.assetTransaction { execSQL(sql) }
                assertEquals("direct SQL advances the clock: $sql",
                    MembershipClock.Valid((before as MembershipClock.Valid).revision + 1), clock(f.store))
            }
        }
    }
}

/**
 * Counter trust (baseline 193 C1): each damage is made by dropping only the guard that blocks it, applying it, and
 * restoring that exact guard, so the trigger definitions are trusted and the counter itself is what refuses.
 */
@RunWith(AndroidJUnit4::class)
class LibraryMembershipCounterTrustTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }

    private suspend fun clock(store: DurableStore) = store.assetTransaction { LibraryMembershipEpoch.current(this) }

    private suspend fun triggers(store: DurableStore): List<String> = store.assetTransaction {
        usePrepared("SELECT sql FROM ${LibraryMembershipEpoch.TRIGGER_TABLE} ORDER BY name") {
            buildList { while (it.step()) add(it.getText(0)) }
        }
    }

    /** Every durable trace a choice write leaves: meta, receipts, inverses, choices and choice counts. */
    private suspend fun ledger(store: DurableStore): List<String> = store.assetTransaction {
        listOf("SELECT revision,receiptCount,receiptBytes FROM store_meta", "SELECT COUNT(*) FROM operation_receipt",
            "SELECT COUNT(*) FROM library_game_state_receipt", "SELECT COUNT(*) FROM undo_operation",
            "SELECT COUNT(*) FROM library_game_state_undo",
            "SELECT group_concat(gameId||':'||IFNULL(hidden,'-')) FROM library_game_state",
            "SELECT group_concat(hiddenCount) FROM library_browse_choice_count").map { query ->
            usePrepared(query) { s ->
                check(s.step())
                (0 until s.getColumnCount()).joinToString("|") { if (s.isNull(it)) "∅" else s.getText(it) }
            }
        }
    }

    /** Three published games of [f]'s own library, scanned from one folder of real cartridge headers. */
    private suspend fun published(f: LibraryScanFixture): LibraryBoundedRead.Shown {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        f.treeFiles = mapOf("root-0" to (0..2).associate { "System 0/Game $it.gbc" to bytes })
        f.roots(1)
        val scanned = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
            publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true,
            fastPath = true).scanGames()
        assertTrue("prerequisite: scanned ($scanned)", scanned is LibraryScanStatus.Published)
        val browse = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("prerequisite: browse published ($browse)", browse is LibraryBrowseResult.Published)
        val read = LibraryBrowseCatalog.forTesting(f.store, "en-US").shownGames(LibraryBoundedRead.MAX_IDS, 0)
        assertTrue("prerequisite: the shown games are read ($read)", read is LibraryBoundedRead.Shown &&
            read.games.isNotEmpty())
        return read as LibraryBoundedRead.Shown
    }

    /** Drops only the [guard] trigger, applies [damage], then restores that guard's exact definition. */
    private suspend fun damage(f: LibraryScanFixture, guard: String, damage: String) {
        val name = "library_membership_clock_guard_$guard"
        val exact = LibraryMembershipEpoch.definitions.single { it.startsWith("CREATE TRIGGER $name ") }
        f.store.assetTransaction {
            execSQL("DROP TRIGGER $name")
            execSQL(damage)
            execSQL(exact)
        }
    }

    /** With trusted definitions, the damaged counter refuses the selection and the checked hide, writing nothing. */
    private suspend fun refusedByTheCounter(f: LibraryScanFixture, plan: LibraryBoundedRead.Shown, what: String) {
        assertEquals("prerequisite: the restored definitions are exact ($what)",
            LibraryMembershipEpoch.definitions.sorted(), triggers(f.store).sorted())
        val before = ledger(f.store)
        assertEquals("a damaged counter is unavailable ($what)", MembershipClock.Unavailable, clock(f.store))
        assertEquals("the selection is refused by name ($what)", LibraryBoundedRead.ScopeAuthorityUnavailable,
            LibraryBrowseCatalog.forTesting(f.store, "en-US").shownGames(LibraryBoundedRead.MAX_IDS, 0))
        val game = plan.games.first()
        val snapshot = f.store.snapshot()
        val command = CheckedGameStateSet(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
            game.gameId, GameStateField.Hidden, game.identityLinkRevision, game.hiddenRevision, true), plan.authority)
        assertEquals("the checked hide is refused by name ($what)", GameStateWrite.ScopeUnavailable,
            f.store.setGameStateChecked(command))
        assertEquals("and nothing is written ($what)", before, ledger(f.store))
    }

    private fun cases(guard: String, vararg damages: String) = runBlocking {
        for (sql in damages) withLibraryScanFixture { f ->
            val plan = published(f)
            damage(f, guard, sql)
            refusedByTheCounter(f, plan, sql)
        }
    }

    @Test fun m12ANonIntegerRevisionIsUnavailable() = cases("update",
        "UPDATE library_membership_epoch SET revision='seven'", "UPDATE library_membership_epoch SET revision=7.5")

    @Test fun m13ANegativeOrOutOfRangeRevisionIsUnavailable() = cases("update",
        "UPDATE library_membership_epoch SET revision=-1",
        "UPDATE library_membership_epoch SET revision=9223372036854775807")

    @Test fun m14ASecondRowIsUnavailable() = cases("insert", "INSERT INTO library_membership_epoch VALUES (2,0)")

    @Test fun m15AMissingRowIsUnavailable() = cases("delete", "DELETE FROM library_membership_epoch")

    /**
     * Connection-scoped (G-temp): a TEMP trigger exists only on the connection that made it. This proves the
     * production clock and check refuse it on that same held connection, and trust it again once it is dropped there;
     * it does not claim any other pooled connection or public consumer sees it.
     */
    @Test fun m16ATempTriggerOnTheHeldConnectionMakesThatConnectionsClockUntrusted() = runBlocking {
        withLibraryScanFixture { f ->
            val plan = published(f)
            val generation = f.store.snapshot().generation
            val seen = f.store.assetTransaction {
                execSQL("CREATE TEMP TRIGGER library_membership_clock_temp AFTER INSERT ON library_root " +
                    "BEGIN SELECT 1; END")
                val damaged = LibraryMembershipEpoch.current(this) to
                    LibraryScopeAuthorities.check(this, generation, plan.authority)
                execSQL("DROP TRIGGER temp.library_membership_clock_temp")
                damaged to (LibraryMembershipEpoch.current(this) to
                    LibraryScopeAuthorities.check(this, generation, plan.authority))
            }
            assertEquals("a temp trigger on the held connection makes its clock unavailable",
                MembershipClock.Unavailable, seen.first.first)
            assertEquals("and that connection's check refuses", GameStateWrite.ScopeUnavailable, seen.first.second)
            assertTrue("after its removal the same connection trusts the clock again (${seen.second.first})",
                seen.second.first is MembershipClock.Valid)
            assertEquals("and admits the unchanged authority", null, seen.second.second)
        }
    }
}

/** A schema-55 store built from the exported schema, with existing user content in it. */
private fun legacy55(context: Context, name: String, generation: UUID, game: UUID): File {
    val file = context.getDatabasePath(name)
    requireNotNull(file.parentFile).mkdirs()
    val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/55.json")
        .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
    BundledSQLiteDriver().open(file.path).use { db ->
        db.execSQL("PRAGMA journal_mode = WAL")
        db.execSQL("PRAGMA synchronous = FULL")
        val tables = schema.getJSONArray("entities")
        for (index in 0 until tables.length()) {
            val table = tables.getJSONObject(index)
            val tableName = table.getString("tableName")
            db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", tableName))
            val indices = table.optJSONArray("indices") ?: org.json.JSONArray()
            for (position in 0 until indices.length()) {
                db.execSQL(indices.getJSONObject(position).getString("createSql").replace("\${TABLE_NAME}", tableName))
            }
        }
        val queries = schema.getJSONArray("setupQueries")
        for (index in 0 until queries.length()) db.execSQL(queries.getString(index))
        db.execSQL("PRAGMA user_version = 55")
        db.prepare("INSERT INTO store_meta VALUES (1, ?, 2, 1, 0, 1, 124)").use {
            it.bindText(1, generation.toString()); it.step()
        }
        db.prepare("INSERT INTO operation_receipt VALUES (?, ?, 1, 1, 124)").use {
            it.bindText(1, UUID.randomUUID().toString()); it.bindText(2, "a".repeat(64)); it.step()
        }
        RootRegistryEpoch.install(db)
        ProjectionEvidenceEpoch.install(db, 44)
        LocalLibraryBindingGuards.install(db)
        LibraryProjectionEpoch.install(db, 39)
        LibraryBrowseEpoch.install(db)
        LibraryGameStateEpoch.install(db)
        existing(db, game)
    }
    return file
}

/** Existing user content the migration must keep: an identity and its game state. */
private fun existing(db: SQLiteConnection, game: UUID) {
    db.prepare("INSERT INTO game_identity VALUES (?,'local_library',NULL,3,0)").use {
        it.bindText(1, "$game"); it.step()
    }
    db.prepare("INSERT INTO library_game_state VALUES (?,1,0,3,7,8,8)").use { it.bindText(1, "$game"); it.step() }
}

private fun version(file: File): Long = BundledSQLiteDriver().open(file.path).use { db ->
    db.prepare("PRAGMA user_version").use { check(it.step()); it.getLong(0) }
}

/** Every row of the existing user tables the migration must keep, as text. */
private fun existingRows(file: File): List<String> = BundledSQLiteDriver().open(file.path).use { db ->
    listOf("SELECT * FROM game_identity ORDER BY gameId", "SELECT * FROM library_game_state ORDER BY gameId",
        "SELECT * FROM store_meta", "SELECT * FROM operation_receipt ORDER BY operationId").flatMap { query ->
        db.prepare(query).use { s ->
            buildList {
                while (s.step()) add((0 until s.getColumnCount()).joinToString("|") {
                    if (s.isNull(it)) "∅" else s.getText(it)
                })
            }
        }
    }
}
