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
import androidx.room.PooledConnection
import androidx.room.execSQL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Committed folder-choice clock (baselines 252/302). The in-memory fixture defines its own small source and staging
 * tables, because the clock's triggers name only the table; the actual store covers the current schema, its writer and
 * its observer. Expected rows and revisions are written here from the contract, never read back from the implementation.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFolderChoiceEpochTest {
    // Independent inventory from the 252 contract: one row-event clock per event on the source, and three clock guards.
    private val expected = mapOf(
        "library_folder_choice_clock_library_root_include_insert" to "library_root_include",
        "library_folder_choice_clock_library_root_include_update" to "library_root_include",
        "library_folder_choice_clock_library_root_include_delete" to "library_root_include",
        "library_folder_choice_clock_guard_insert" to "library_folder_choice_epoch",
        "library_folder_choice_clock_guard_update" to "library_folder_choice_epoch",
        "library_folder_choice_clock_guard_delete" to "library_folder_choice_epoch")
    private val last = 9223372036854775806L
    private val malformed = listOf("DELETE FROM library_folder_choice_epoch",
        "INSERT INTO library_folder_choice_epoch VALUES(2,0)", "UPDATE library_folder_choice_epoch SET id=2",
        "UPDATE library_folder_choice_epoch SET revision=-1", "UPDATE library_folder_choice_epoch SET revision=1.5",
        "UPDATE library_folder_choice_epoch SET revision='one'", "UPDATE library_folder_choice_epoch SET revision=X'01'",
        "UPDATE library_folder_choice_epoch SET revision=9223372036854775807")

    @Test fun everyDirectRowEventAdvancesExactlyOneSuccessorAndNoOpStatementsDoNot() = fixture { db ->
        // The expectations below assume SQLite's default: REPLACE deletions fire no delete trigger.
        assertEquals(0L, number(db, "PRAGMA recursive_triggers"))
        assertEquals(0L, revision(db))
        for ((sql, events) in listOf(
            "INSERT INTO library_root_include VALUES('a','x')" to 1,
            "INSERT INTO library_root_include VALUES('a','y'),('b','x')" to 2,
            "UPDATE library_root_include SET documentId=documentId WHERE rootId='a' AND documentId='x'" to 1,
            "UPDATE library_root_include SET documentId=documentId WHERE rootId='a'" to 2,
            "UPDATE library_root_include SET documentId='z' WHERE rootId='absent'" to 0,
            "INSERT OR IGNORE INTO library_root_include VALUES('a','x')" to 0,
            "INSERT INTO library_root_include VALUES('a','x') ON CONFLICT DO NOTHING" to 0,
            "DELETE FROM library_root_include WHERE rootId='absent'" to 0,
            "DELETE FROM library_root_include WHERE rootId='a'" to 2,
            "DELETE FROM library_root_include" to 1,
        )) {
            val before = revision(db); val changes = number(db, "SELECT total_changes()")
            db.execSQL(sql)
            assertEquals(sql, before + events, revision(db))
            assertEquals("$sql: one source row and one clock row per event", changes + 2L * events, number(db, "SELECT total_changes()"))
        }
        assertEquals(9L, revision(db))
        assertEquals(emptyList<String>(), rows(db))
    }

    @Test fun conflictResolutionCountsOnlyTheRowEventsSqliteActuallyFires() = fixture { db ->
        db.execSQL("INSERT INTO library_root_include VALUES('a','x')")
        // REPLACE removes the conflicting row without a delete trigger while recursive triggers are off: one insert.
        db.execSQL("INSERT OR REPLACE INTO library_root_include VALUES('a','x')")
        assertEquals(2L, revision(db))
        // An upsert that takes its update branch fires the update event, not an insert.
        db.execSQL("INSERT INTO library_root_include VALUES('a','x') ON CONFLICT(rootId,documentId) DO UPDATE SET documentId=excluded.documentId")
        assertEquals(3L, revision(db))
        assertEquals(listOf("a/x"), rows(db))
    }

    @Test fun rolledBackSourceMutationsRollBackTheClockAndAnAbortedStatementLeavesNoPartialRow() = fixture { db ->
        db.execSQL("INSERT INTO library_root_include VALUES('a','x')")
        db.execSQL("BEGIN IMMEDIATE")
        db.execSQL("INSERT INTO library_root_include VALUES('b','x')"); db.execSQL("DELETE FROM library_root_include WHERE rootId='a'")
        assertEquals(3L, revision(db)); db.execSQL("ROLLBACK")
        assertEquals(1L, revision(db)); assertEquals(listOf("a/x"), rows(db))
        db.execSQL("BEGIN IMMEDIATE"); db.execSQL("SAVEPOINT tick")
        db.execSQL("UPDATE library_root_include SET documentId='y'")
        assertEquals(2L, revision(db)); db.execSQL("ROLLBACK TO tick"); db.execSQL("RELEASE tick"); db.execSQL("COMMIT")
        assertEquals(1L, revision(db)); assertEquals(listOf("a/x"), rows(db))
        // The second row conflicts: the statement aborts, taking its first row and that row's clock step with it.
        rejected { db.execSQL("INSERT INTO library_root_include VALUES('c','x'),('a','x')") }
        assertEquals(1L, revision(db)); assertEquals(listOf("a/x"), rows(db))
    }

    @Test fun unrelatedSourceAndScanStagingWritesNeverAdvanceTheFolderClock() = fixture { db ->
        for (sql in listOf("INSERT INTO library_root VALUES('one')", "UPDATE library_root SET rootId='two'",
            "INSERT INTO scan_generation_include VALUES('g','x')", "UPDATE scan_generation_include SET documentId='y'",
            "DELETE FROM scan_generation_include", "DELETE FROM library_root")) {
            db.execSQL(sql); assertEquals(sql, 0L, revision(db))
        }
    }

    @Test fun guardsRefuseResetReplacementDeletionAndEveryInexactSuccessor() = fixture { db ->
        db.execSQL("INSERT INTO library_root_include VALUES('a','x')")
        for (sql in listOf("DELETE FROM library_folder_choice_epoch", "INSERT OR REPLACE INTO library_folder_choice_epoch VALUES(1,0)",
            "INSERT INTO library_folder_choice_epoch VALUES(2,0)", "UPDATE library_folder_choice_epoch SET revision=1",
            "UPDATE library_folder_choice_epoch SET revision=0", "UPDATE library_folder_choice_epoch SET revision=3",
            "UPDATE library_folder_choice_epoch SET revision=-1", "UPDATE library_folder_choice_epoch SET revision=1.5",
            "UPDATE library_folder_choice_epoch SET revision='two'", "UPDATE library_folder_choice_epoch SET id=2,revision=2")) {
            rejected(sql) { db.execSQL(sql) }
            assertEquals(sql, listOf("1|1|integer"), epochRows(db))
        }
        // The guard admits exactly the successor, whoever writes it.
        db.execSQL("UPDATE library_folder_choice_epoch SET revision=revision+1")
        assertEquals(listOf("1|2|integer"), epochRows(db))
    }

    @Test fun missingExtraMalformedNegativeWrongTypeOrExhaustedCountersRefuseEverySourceEvent() {
        for (change in malformed + "UPDATE library_folder_choice_epoch SET revision=$last") fixture { db ->
            db.execSQL("INSERT INTO library_root_include VALUES('a','x')")
            corrupt(db, change); val clock = epochRows(db)
            for (sql in listOf("INSERT INTO library_root_include VALUES('b','x')", "UPDATE library_root_include SET documentId='y'",
                "DELETE FROM library_root_include")) {
                rejected("$change / $sql") { db.execSQL(sql) }
                assertEquals("$change / $sql", listOf("a/x"), rows(db)); assertEquals("$change / $sql", clock, epochRows(db))
            }
        }
    }

    @Test fun theLastSuccessorIsReachableOnceThenEverySourceEventIsRefused() = fixture { db ->
        corrupt(db, "UPDATE library_folder_choice_epoch SET revision=${last - 1}")
        db.execSQL("INSERT INTO library_root_include VALUES('a','x')")
        assertEquals(last, revision(db))
        rejected { db.execSQL("INSERT INTO library_root_include VALUES('b','x')") }
        rejected { db.execSQL("UPDATE library_folder_choice_epoch SET revision=revision+1") }
        assertEquals(listOf("1|$last|integer"), epochRows(db)); assertEquals(listOf("a/x"), rows(db))
    }

    @Test fun aFreshStoreAtSchemaSixtySixStartsWithATrustedClockAndTheExactTriggerInventory() = runBlocking {
        store { s ->
            s.assetTransaction {
                // Baseline434 and the retained66 export define the current schema independently; baseline497 adds 67, 558 adds 68, 620 adds 69.
                assertEquals(DatabaseGenerations.VERSION.toLong(), number("PRAGMA user_version"))
                assertEquals(FolderChoiceClock.Valid(0L), LibraryFolderChoiceEpoch.current(this))
                assertEquals(listOf("1|0|integer"), epochRows())
                assertEquals(expected, usePrepared("SELECT name,tbl_name FROM $PERSISTENT") {
                    buildMap { while (it.step()) put(it.getText(0), it.getText(1)) }
                })
                assertEquals(0L, number("SELECT COUNT(*) FROM $TEMPORARY"))
            }
        }
    }

    @Test fun actualStoreUnrelatedSourceEvidenceAndSettingsWritesLeaveTheFolderClock() = runBlocking {
        store { s ->
            val initial = s.snapshot()
            s.assetTransaction { execSQL("INSERT INTO library_root VALUES ('one',NULL,NULL,'unavailable',1,NULL,NULL,NULL)") }
            s.assetTransaction { execSQL("INSERT INTO platform VALUES('folder-clock-test',1)") }
            val command = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual", listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
            assertTrue(s.edit(command) is EditResult.Durable)
            s.assetTransaction {
                assertEquals("the folder registry write did commit", 1L, RootRegistryEpoch.current(this))
                assertEquals(FolderChoiceClock.Valid(0L), LibraryFolderChoiceEpoch.current(this))
            }
        }
    }

    @Test fun actualTicksAndDirectSourceEventsAdvanceExactSuccessorsWhileRollbackAndScanStagingDoNot() = runBlocking {
        withLibraryScanFixture { f ->
            val id = prepare(f); val folders = selection(f)
            val start = revision(f.store)
            assertTrue(folders.setTicked(id, "root-0-dir-System 1", false))
            val ticked = revision(f.store)
            assertTrue("a committed tick advances the folder clock: $start -> $ticked", ticked > start)
            val count = f.count("library_root_include")
            assertTrue(count > 0)
            f.store.assetTransaction {
                // Genuine rows of the current schema, copied whole: no column is named here.
                val row = number("SELECT min(rowid) FROM library_root_include")
                execSQL("CREATE TEMP TABLE folder_choice_copy AS SELECT * FROM library_root_include WHERE rowid=$row")
                for ((sql, events) in listOf(
                    "DELETE FROM library_root_include WHERE rowid=$row" to 1,
                    "INSERT INTO library_root_include SELECT * FROM folder_choice_copy" to 1,
                    "INSERT OR IGNORE INTO library_root_include SELECT * FROM folder_choice_copy" to 0,
                    "UPDATE library_root_include SET rowid=rowid WHERE rowid=(SELECT max(rowid) FROM library_root_include)" to 1,
                    "UPDATE library_root_include SET rowid=rowid WHERE 0" to 0,
                    "DELETE FROM library_root_include WHERE 0" to 0)) {
                    val before = revision(); execSQL(sql)
                    assertEquals(sql, before + events, revision())
                }
                execSQL("DROP TABLE folder_choice_copy")
            }
            assertEquals(ticked + 3, revision(f.store)); assertEquals(count, f.count("library_root_include"))
            try {
                f.store.assetTransaction {
                    execSQL("DELETE FROM library_root_include")
                    assertEquals(ticked + 3 + count, revision()); error("rollback")
                }
            } catch (_: IllegalStateException) { }
            assertEquals("the rolled-back source and its clock steps are both gone", ticked + 3, revision(f.store))
            assertEquals(count, f.count("library_root_include"))
            val membership = membership(f.store)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("scan staging never advances folder choices", ticked + 3, revision(f.store))
            assertTrue("the scan's own staging did commit", membership(f.store) > membership)
            assertEquals(count, f.count("library_root_include"))
        }
    }

    @Test fun actualStoreExhaustionReadsExhaustedAndRefusesEverySourceEventWithoutPartialWrite() = runBlocking {
        withLibraryScanFixture { f ->
            val id = prepare(f); val folders = selection(f)
            assertTrue(folders.setTicked(id, "root-0-dir-System 1", false))
            corrupt(f.store, "UPDATE library_folder_choice_epoch SET revision=${last - 1}")
            assertEquals(FolderChoiceClock.Valid(last - 1), clock(f.store))
            // One below the last may still advance, exactly once.
            f.store.assetTransaction { execSQL("UPDATE library_root_include SET rowid=rowid WHERE rowid=(SELECT min(rowid) FROM library_root_include)") }
            assertEquals(FolderChoiceClock.Exhausted, clock(f.store))
            val rows = f.store.assetTransaction { includeRows() }
            for (attempt in listOf<suspend PooledConnection.() -> Unit>(
                { execSQL("DELETE FROM library_root_include") },
                { execSQL("UPDATE library_root_include SET rowid=rowid") },
                // REPLACE removes the conflicting row and inserts it again: an insert event, refused with its removal.
                { execSQL("CREATE TEMP TABLE folder_choice_copy AS SELECT * FROM library_root_include LIMIT 1")
                    execSQL("INSERT OR REPLACE INTO library_root_include SELECT * FROM folder_choice_copy") })) {
                var refused = false
                try { f.store.assetTransaction { attempt(this) } } catch (_: Exception) { refused = true }
                assertTrue(refused)
                assertEquals(rows, f.store.assetTransaction { includeRows() })
                assertEquals(listOf("1|$last|integer"), f.store.assetTransaction { epochRows() })
            }
            for ((folder, ticked) in listOf("root-0-dir-System 2" to false, "root-0-dir-System 1" to true)) {
                val result = runCatching { folders.setTicked(id, folder, ticked) }.getOrNull()
                assertNotEquals("an exhausted clock never reports a saved tick", true, result)
                assertEquals(rows, f.store.assetTransaction { includeRows() })
            }
            assertEquals(FolderChoiceClock.Exhausted, clock(f.store))
        }
    }

    @Test fun actualStoreRefusesAuthorityForEveryMalformedCounterAndNeverRepairsIt() = runBlocking {
        for (change in malformed) store { s ->
            corrupt(s, change)
            val saved = s.assetTransaction { epochRows() }
            repeat(2) { assertEquals(change, FolderChoiceClock.Unavailable, clock(s)) }
            assertEquals(change, saved, s.assetTransaction { epochRows() })
        }
        store { s ->
            corrupt(s, "UPDATE library_folder_choice_epoch SET revision=$last")
            repeat(2) { assertEquals(FolderChoiceClock.Exhausted, clock(s)) }
        }
    }

    @Test fun everyMissingOrChangedPersistentTriggerRefusesRepeatedlyWithoutRepair() = runBlocking {
        store { s ->
            val saved = s.assetTransaction { triggers() }
            assertEquals(expected.keys, saved.map { it.first }.toSet()); assertEquals(6, saved.size)
            for ((name, sql) in saved) {
                s.assetTransaction { execSQL("DROP TRIGGER $name") }
                repeat(2) { assertEquals(name, FolderChoiceClock.Unavailable, clock(s)) }
                assertEquals(name, saved.filter { it.first != name }, s.assetTransaction { triggers() })
                s.assetTransaction { execSQL(sql) }
                assertEquals(name, FolderChoiceClock.Valid(0L), clock(s))
            }
            for ((name, sql) in saved) {
                val changed = sql.replace("revision+1", "revision+2").replace("RAISE(ABORT", "RAISE(FAIL")
                assertNotEquals(name, sql, changed)
                s.assetTransaction { execSQL("DROP TRIGGER $name"); execSQL(changed) }
                repeat(2) { assertEquals(name, FolderChoiceClock.Unavailable, clock(s)) }
                assertEquals(name, changed, s.assetTransaction { triggers() }.single { it.first == name }.second)
                s.assetTransaction { execSQL("DROP TRIGGER $name"); execSQL(sql) }
                assertEquals(name, FolderChoiceClock.Valid(0L), clock(s))
            }
        }
    }

    @Test fun extraPersistentAndOversizedTriggersRefuseRepeatedlyWithoutRepair() = runBlocking {
        for (extra in listOf(
            "CREATE TRIGGER library_folder_choice_clock_extra AFTER INSERT ON library_root_include BEGIN SELECT 1; END",
            "CREATE TRIGGER unrelated_name BEFORE UPDATE ON library_folder_choice_epoch BEGIN SELECT 1; END",
            "CREATE TRIGGER library_folder_choice_clock_large AFTER DELETE ON library_root_include BEGIN SELECT '${"x".repeat(8192)}'; END",
        )) store { s ->
            s.assetTransaction { execSQL(extra) }
            val before = s.assetTransaction { triggers() }
            assertEquals(extra, 7, before.size)
            repeat(2) { assertEquals(extra, FolderChoiceClock.Unavailable, clock(s)) }
            assertEquals(extra, before, s.assetTransaction { triggers() })
        }
    }

    @Test fun connectionTemporaryTriggersRefuseOnTheirConnectionAndLeaveThePersistentInventory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-folder-clock-temp-${UUID.randomUUID()}.db"
        var s = DurableStore.open(context, name)
        try {
            s.snapshot()
            val persistent = s.assetTransaction { triggers() }
            s.assetTransaction {
                for (temporary in listOf(
                    "CREATE TEMP TRIGGER library_folder_choice_clock_shadow AFTER INSERT ON library_root_include BEGIN SELECT 1; END",
                    "CREATE TEMP TRIGGER unrelated_shadow BEFORE UPDATE ON library_folder_choice_epoch BEGIN SELECT 1; END")) {
                    execSQL(temporary)
                    assertEquals(temporary, 1L, number("SELECT COUNT(*) FROM $TEMPORARY"))
                    repeat(2) { assertEquals(temporary, FolderChoiceClock.Unavailable, LibraryFolderChoiceEpoch.current(this)) }
                    assertEquals(temporary, persistent, triggers())
                    execSQL("DROP TRIGGER temp.${temporary.substringAfter("TEMP TRIGGER ").substringBefore(' ')}")
                    assertEquals(temporary, FolderChoiceClock.Valid(0L), LibraryFolderChoiceEpoch.current(this))
                }
                // Left on this connection only: the reopened store's own connection never had it.
                execSQL("CREATE TEMP TRIGGER library_folder_choice_clock_shadow AFTER INSERT ON library_root_include BEGIN SELECT 1; END")
                assertEquals(FolderChoiceClock.Unavailable, LibraryFolderChoiceEpoch.current(this))
            }
            s.close(); s = DurableStore.open(context, name); s.snapshot()
            s.assetTransaction {
                assertEquals(0L, number("SELECT COUNT(*) FROM $TEMPORARY"))
                assertEquals(persistent, triggers())
                assertEquals(FolderChoiceClock.Valid(0L), LibraryFolderChoiceEpoch.current(this))
            }
        } finally { s.close(); deleteTestDatabase(context, name) }
    }

    @Test fun reopeningWithAMissingTriggerKeepsRefusingAndNeverRecreatesIt() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-folder-clock-reopen-${UUID.randomUUID()}.db"
        var s = DurableStore.open(context, name)
        try {
            s.snapshot()
            val active = DatabaseGenerations.activeFile(context, name)
            s.assetTransaction { execSQL("DROP TRIGGER library_folder_choice_clock_library_root_include_update") }
            // The current open path validates the root registry, not folder choices: the store opens, authority stays refused.
            s.close(); s = DurableStore.open(context, name); s.snapshot()
            repeat(2) { assertEquals(FolderChoiceClock.Unavailable, clock(s)) }
            BundledSQLiteDriver().open(active.path).use { db ->
                assertEquals(0L, number(db, "SELECT COUNT(*) FROM sqlite_master WHERE name='library_folder_choice_clock_library_root_include_update'"))
                assertEquals(5L, number(db, "SELECT COUNT(*) FROM $PERSISTENT"))
            }
        } finally { s.close(); deleteTestDatabase(context, name) }
    }

    @Test fun roomObserverTriggersOnWatchedSourceTablesKeepTheClockTrustedAndATickIsHinted() = runBlocking {
        withLibraryScanFixture { f ->
            val id = prepare(f); val folders = selection(f)
            coroutineScope {
                val hints = Channel<Unit>(Channel.UNLIMITED)
                val watch = launch { f.store.libraryChangeHints().collect { hints.send(Unit) } }
                try {
                    withTimeout(10_000) { hints.receive() }
                    val before = revision(f.store)
                    while (hints.tryReceive().isSuccess) { }
                    assertTrue(folders.setTicked(id, "root-0-dir-System 1", false))
                    withTimeout(10_000) { hints.receive() }
                    assertTrue("a hint is a request; the clock decides", revision(f.store) > before)
                } finally { watch.cancel() }
            }
        }
    }

    // In-memory fixture: the production table and triggers over independently defined source and staging tables.
    private fun fixture(test: (SQLiteConnection) -> Unit) {
        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execSQL(LibraryFolderChoiceEpoch.CREATE)
            db.execSQL("CREATE TABLE library_root_include(rootId TEXT NOT NULL,documentId TEXT NOT NULL,PRIMARY KEY(rootId,documentId))")
            db.execSQL("CREATE TABLE scan_generation_include(generationId TEXT NOT NULL,documentId TEXT NOT NULL)")
            db.execSQL("CREATE TABLE library_root(rootId TEXT PRIMARY KEY NOT NULL)")
            LibraryFolderChoiceEpoch.install(db); test(db)
        }
    }
    /** Corruption fixtures only: the saved guards are dropped, the change made, and the same saved SQL restored. */
    private fun corrupt(db: SQLiteConnection, change: String) {
        val guards = db.prepare("SELECT name,sql FROM sqlite_master WHERE type='trigger' AND name GLOB 'library_folder_choice_clock_guard_*'").use {
            buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
        }
        assertEquals(3, guards.size)
        guards.forEach { db.execSQL("DROP TRIGGER ${it.first}") }; db.execSQL(change); guards.forEach { db.execSQL(it.second) }
    }
    private fun revision(db: SQLiteConnection) = number(db, "SELECT revision FROM library_folder_choice_epoch WHERE id=1")
    private fun rows(db: SQLiteConnection) = db.prepare("SELECT rootId||'/'||documentId FROM library_root_include ORDER BY 1").use {
        buildList { while (it.step()) add(it.getText(0)) }
    }
    private fun epochRows(db: SQLiteConnection) = db.prepare(EPOCH_ROWS).use { buildList { while (it.step()) add(it.getText(0)) } }
    private fun number(db: SQLiteConnection, sql: String) = db.prepare(sql).use { check(it.step()); it.getLong(0) }
    private fun rejected(message: String = "Expected clock refusal", block: () -> Unit) {
        var failed = false
        try { block() } catch (_: android.database.SQLException) { failed = true }
        catch (_: androidx.sqlite.SQLiteException) { failed = true }
        assertTrue(message, failed)
    }

    // Actual store.
    private suspend fun store(test: suspend (DurableStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-folder-clock-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { store.snapshot(); test(store) } finally { store.close(); deleteTestDatabase(context, name) }
    }
    private suspend fun corrupt(store: DurableStore, change: String) = store.assetTransaction {
        val guards = triggers().filter { it.first.startsWith("library_folder_choice_clock_guard_") }
        assertEquals(3, guards.size)
        guards.forEach { execSQL("DROP TRIGGER ${it.first}") }; execSQL(change); guards.forEach { execSQL(it.second) }
    }
    private suspend fun clock(store: DurableStore) = store.assetTransaction { LibraryFolderChoiceEpoch.current(this) }
    private suspend fun revision(store: DurableStore) = store.assetTransaction { revision() }
    private suspend fun PooledConnection.revision(): Long {
        val clock = LibraryFolderChoiceEpoch.current(this)
        assertTrue("$clock", clock is FolderChoiceClock.Valid)
        return (clock as FolderChoiceClock.Valid).revision
    }
    private suspend fun membership(store: DurableStore) = store.assetTransaction {
        val clock = LibraryMembershipEpoch.current(this)
        assertTrue("$clock", clock is MembershipClock.Valid)
        (clock as MembershipClock.Valid).revision
    }
    private suspend fun PooledConnection.number(sql: String) = usePrepared(sql) { check(it.step()); it.getLong(0) }
    private suspend fun PooledConnection.epochRows() = usePrepared(EPOCH_ROWS) { buildList { while (it.step()) add(it.getText(0)) } }
    private suspend fun PooledConnection.triggers() = usePrepared("SELECT name,sql FROM $PERSISTENT ORDER BY name") {
        buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
    }
    /** Every column of every source row, read generically so no current-schema column name is assumed. */
    private suspend fun PooledConnection.includeRows() = usePrepared("SELECT * FROM library_root_include ORDER BY rowid") { row ->
        buildList { while (row.step()) add((0 until row.getColumnCount()).joinToString("|") { if (row.isNull(it)) "NULL" else row.getText(it) }) }
    }

    // Folder ticks through the shipped selection path (as LibraryFolderScopeTest).
    private class Provider : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) = parentDocument == childDocument
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = (0..2).map { "root-0-dir-System $it" to "System $it" }
    }
    private class Grants : LibraryFolderGrants {
        val persisted = mutableSetOf<Uri>()
        override fun hasPersistedRead(uri: Uri) = uri in persisted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean { persisted += uri; return true }
        override fun releasePersistedRead(uri: Uri) { persisted -= uri }
    }
    private fun selection(f: LibraryScanFixture) =
        LibraryFolderSelection.forTesting(Grants(), StoreLibraryFolderRoots(f.store), LibraryFolderScopes(f.store, Provider())) { "personal" }
    private suspend fun prepare(f: LibraryScanFixture): String {
        val bytes = cartridge()
        f.treeFiles = mapOf("root-0" to (0..2).associate { "System $it/Game.gbc" to bytes })
        f.roots(1)
        return f.store.assetTransaction {
            usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId='root-0'") { check(it.step()); it.getText(0) }
        }
    }
    private suspend fun scan(f: LibraryScanFixture) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, RootScopeProofVerifier { _, _ -> error("single folder") }) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames()
    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private companion object {
        const val EPOCH_ROWS = "SELECT id||'|'||quote(revision)||'|'||typeof(revision) FROM library_folder_choice_epoch ORDER BY id"
        const val PERSISTENT = "sqlite_master WHERE type='trigger' AND " +
            "(name GLOB 'library_folder_choice_clock_*' OR tbl_name='library_folder_choice_epoch')"
        const val TEMPORARY = "sqlite_temp_master WHERE type='trigger' AND " +
            "(name GLOB 'library_folder_choice_clock_*' OR tbl_name='library_folder_choice_epoch')"
    }
}
