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
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryProjectionEpochTest {
    // Independent output inventory from the publication contract, not the implementation's table list.
    private val outputs = listOf("library_projection_build", "library_projection_root", "library_projection_input",
        "library_projection_entry", "library_projection_coverage", "library_projection_count", "library_projection_head",
        "library_projection_selection", "library_projection_selected_coverage")

    @Test fun allTwentySevenOutputLanesAdvanceOnlyTheirOwnClockAndRollbackTogether() = fixture { db ->
        var revision = 0L
        assertEquals(revision, LibraryProjectionEpoch.current(db))
        for (table in outputs) for (sql in listOf("INSERT INTO $table VALUES(1,'first')", "UPDATE $table SET value='second' WHERE id=1", "DELETE FROM $table WHERE id=1")) {
            val before = number(db, "SELECT total_changes()")
            db.execSQL(sql); revision++
            assertEquals(sql, revision, LibraryProjectionEpoch.current(db))
            assertEquals(before + 2, number(db, "SELECT total_changes()"))
            assertEquals(73L, number(db, "SELECT revision FROM projection_evidence_epoch"))
        }
        assertEquals(27L, revision)
        db.execSQL("BEGIN IMMEDIATE"); db.execSQL("INSERT INTO library_projection_head VALUES(1,'pending')")
        assertEquals(28L, LibraryProjectionEpoch.current(db)); db.execSQL("ROLLBACK")
        assertEquals(27L, LibraryProjectionEpoch.current(db)); assertEquals(0L, number(db, "SELECT COUNT(*) FROM library_projection_head"))
        db.execSQL("UPDATE library_projection_head SET value='absent' WHERE id=8")
        assertEquals(27L, LibraryProjectionEpoch.current(db))
    }

    @Test fun resetReplacementDeletionInvalidSuccessorsAndOverflowNeverWrap() = fixture { db ->
        for (sql in listOf("DELETE FROM library_projection_epoch", "INSERT OR REPLACE INTO library_projection_epoch VALUES(1,0)",
            "INSERT INTO library_projection_epoch VALUES(2,0)", "UPDATE library_projection_epoch SET revision=0",
            "UPDATE library_projection_epoch SET revision=-1", "UPDATE library_projection_epoch SET revision=1.5",
            "UPDATE library_projection_epoch SET id=2,revision=1")) {
            rejected { db.execSQL(sql) }; assertEquals(0L, LibraryProjectionEpoch.current(db))
        }
        corrupt(db, "UPDATE library_projection_epoch SET revision=9223372036854775806")
        db.execSQL("INSERT INTO library_projection_head VALUES(1,'last')")
        assertNull(LibraryProjectionEpoch.current(db))
        rejected { db.execSQL("INSERT INTO library_projection_head VALUES(2,'cannot wrap')") }
        assertEquals(Long.MAX_VALUE, number(db, "SELECT revision FROM library_projection_epoch"))
        assertEquals(1L, number(db, "SELECT COUNT(*) FROM library_projection_head"))
    }

    @Test fun eachMissingDefinitionAndExtraTemporaryOrChangedTriggerRefusesWithoutRepair() {
        fixture { db ->
            val definitions = definitions(db)
            assertEquals(30, definitions.size)
            for ((name, sql) in definitions) {
                db.execSQL("DROP TRIGGER $name")
                assertNull(name, LibraryProjectionEpoch.current(db)); assertNull(LibraryProjectionEpoch.current(db))
                assertEquals(29, definitions(db).size)
                db.execSQL(sql); assertEquals(0L, LibraryProjectionEpoch.current(db))
            }
        }
        for (change in listOf(
            "CREATE TEMP TRIGGER unexpected BEFORE UPDATE ON library_projection_epoch BEGIN SELECT RAISE(IGNORE); END",
            "CREATE TRIGGER library_projection_clock_extra AFTER INSERT ON library_projection_head BEGIN SELECT 1; END",
            "CREATE TRIGGER library_projection_clock_large AFTER INSERT ON library_projection_head BEGIN SELECT '${"x".repeat(8192)}'; END",
        )) fixture { db ->
            db.execSQL(change); val before = definitions(db)
            assertNull(LibraryProjectionEpoch.current(db)); assertNull(LibraryProjectionEpoch.current(db)); assertEquals(before, definitions(db))
        }
        fixture { db ->
            db.execSQL("DROP TRIGGER library_projection_clock_library_projection_head_insert")
            db.execSQL("CREATE TRIGGER library_projection_clock_library_projection_head_insert AFTER INSERT ON library_projection_head BEGIN SELECT 1; END")
            assertNull(LibraryProjectionEpoch.current(db))
        }
    }

    @Test fun malformedOrMissingOutputClockRejectsOutputWritesWithoutTouchingSource() {
        for (change in listOf("DELETE FROM library_projection_epoch", "UPDATE library_projection_epoch SET revision=1.5",
            "UPDATE library_projection_epoch SET revision=-1", "UPDATE library_projection_epoch SET id=2",
            "INSERT INTO library_projection_epoch VALUES(2,0)", "UPDATE library_projection_epoch SET revision=9223372036854775807")) fixture { db ->
            corrupt(db, change)
            assertNull(LibraryProjectionEpoch.current(db))
            rejected { db.execSQL("INSERT INTO library_projection_head VALUES(1,'unqualified')") }
            assertNull(LibraryProjectionEpoch.current(db)); assertEquals(0L, number(db, "SELECT COUNT(*) FROM library_projection_head"))
            assertEquals(73L, number(db, "SELECT revision FROM projection_evidence_epoch"))
        }
    }

    @Test fun actualStoreClockIsIndependentAndReopenDoesNotRepairMissingOutputState() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-output-clock-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            val initial = store.snapshot()
            assertEquals(0L, store.assetTransaction { LibraryProjectionEpoch.current(this) })
            store.assetTransaction { execSQL("INSERT INTO platform VALUES('clock-test',1)") }
            assertEquals(1L, store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
            assertEquals(0L, store.assetTransaction { LibraryProjectionEpoch.current(this) })
            store.assetTransaction {
                val sql = usePrepared("SELECT sql FROM sqlite_master WHERE name='library_projection_clock_guard_delete'") { check(it.step()); it.getText(0) }
                execSQL("DROP TRIGGER library_projection_clock_guard_delete"); execSQL("DELETE FROM library_projection_epoch"); execSQL(sql)
            }
            val command = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual", listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
            assertTrue(store.edit(command) is EditResult.Durable)
            val saved = store.snapshot(); store.close(); store = DurableStore.open(context, name)
            assertEquals(saved, store.snapshot()); assertNull(store.assetTransaction { LibraryProjectionEpoch.current(this) })
            assertEquals(1L, store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    private fun fixture(test: (SQLiteConnection) -> Unit) {
        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execSQL("CREATE TABLE library_projection_epoch(id INTEGER PRIMARY KEY NOT NULL,revision INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE projection_evidence_epoch(id INTEGER PRIMARY KEY NOT NULL,revision INTEGER NOT NULL)")
            db.execSQL("INSERT INTO projection_evidence_epoch VALUES(1,73)")
            outputs.forEach { db.execSQL("CREATE TABLE $it(id INTEGER PRIMARY KEY,value TEXT)") }
            LibraryProjectionEpoch.install(db); test(db)
        }
    }
    private fun corrupt(db: SQLiteConnection, change: String) {
        val guards = definitions(db).filter { "_guard_" in it.first }
        guards.forEach { db.execSQL("DROP TRIGGER ${it.first}") }; db.execSQL(change); guards.forEach { db.execSQL(it.second) }
    }
    private fun definitions(db: SQLiteConnection) = db.prepare("SELECT name,sql FROM sqlite_master WHERE type='trigger' ORDER BY name").use {
        buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
    }
    private fun number(db: SQLiteConnection, sql: String) = db.prepare(sql).use { check(it.step()); it.getLong(0) }
    private fun rejected(block: () -> Unit) {
        var failed = false
        try { block() } catch (_: android.database.SQLException) { failed = true }
        catch (_: androidx.sqlite.SQLiteException) { failed = true }
        assertTrue("Expected clock/constraint refusal", failed)
    }
}
