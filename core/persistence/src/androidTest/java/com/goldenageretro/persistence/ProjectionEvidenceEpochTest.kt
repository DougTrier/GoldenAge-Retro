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
class ProjectionEvidenceEpochTest {
    // Independent inventory of the reviewed read/completeness dependencies; not taken from the implementation.
    private val sources = ("platform library_root library_root_registry game_identity local_library_identity content_set content_member content_track " +
        "scan_generation scan_frontier scan_observation scan_descriptor_observation scan_descriptor_observation_state scan_admission_meta " +
        "scan_admission_checkpoint scan_publication_receipt scan_action scan_action_root descriptor_batch_root descriptor_batch_item " +
        "root_scope_relation root_reconciliation_provenance descriptor_reconciliation_provenance reconciliation_outcome reconciliation_observed_scope " +
        "reconciliation_observed_root reconciliation_observed_descriptor reconciliation_observed_proof manual_mapping manual_mapping_revision " +
        "classification_proposal classification_proposal_candidate classification_conflict classification_conflict_candidate local_library_source_identity library_preparation library_preparation_item library_preparation_proof library_preparation_proof_claim source_format_evidence").split(' ')

    @Test fun allDependencyMutationLanesAdvanceTheClock() = fixture { db ->
        // Schema44 added source_format_evidence (docs/critical/PLATFORM-EVIDENCE.md Part B).
        assertEquals(40,sources.size)
        var revision=0L; assertEquals(revision,ProjectionEvidenceEpoch.current(db))
        for (table in sources) {
            for (sql in listOf("INSERT INTO $table VALUES (1,'first')","UPDATE $table SET value='second' WHERE id=1","DELETE FROM $table WHERE id=1")) {
                db.execSQL(sql); revision++
                assertEquals(sql,revision,ProjectionEvidenceEpoch.current(db))
            }
        }
        assertEquals(120L,revision)
    }

    @Test fun rollbackAndFailedOrEmptyMutationCannotAdvanceCommittedClock() = fixture { db ->
        db.execSQL("BEGIN IMMEDIATE"); db.execSQL("INSERT INTO platform VALUES (1,'first')")
        assertEquals(1L,ProjectionEvidenceEpoch.current(db)); db.execSQL("ROLLBACK")
        assertEquals(0L,ProjectionEvidenceEpoch.current(db))
        db.execSQL("INSERT INTO platform VALUES (1,'first')")
        rejected { db.execSQL("INSERT INTO platform VALUES (1,'duplicate')") }
        db.execSQL("UPDATE platform SET value='empty' WHERE id=999")
        assertEquals(1L,ProjectionEvidenceEpoch.current(db))
    }

    @Test fun counterCannotBeResetDeletedReplacedOrWrapped() = fixture { db ->
        for (sql in listOf("DELETE FROM projection_evidence_epoch", "UPDATE projection_evidence_epoch SET revision=0",
            "UPDATE projection_evidence_epoch SET revision=-1", "UPDATE projection_evidence_epoch SET revision=1.5",
            "UPDATE projection_evidence_epoch SET id=2,revision=1", "INSERT OR REPLACE INTO projection_evidence_epoch VALUES (1,0)",
            "INSERT INTO projection_evidence_epoch VALUES (2,0)")) {
            rejected { db.execSQL(sql) }; assertEquals(0L,ProjectionEvidenceEpoch.current(db))
        }
    }

    @Test fun missingChangedExtraAndTemporaryTriggerDefinitionsRefuseWithoutRepair() {
        val mutations=listOf(
            "DROP TRIGGER projection_evidence_platform_insert",
            "CREATE TRIGGER projection_evidence_unexpected AFTER INSERT ON platform BEGIN SELECT 1; END",
            "CREATE TEMP TRIGGER unexpected_clock BEFORE UPDATE ON projection_evidence_epoch BEGIN SELECT RAISE(IGNORE); END",
            "CREATE TRIGGER projection_evidence_huge AFTER INSERT ON platform BEGIN SELECT '${"x".repeat(8192)}'; END",
        )
        for (sql in mutations) fixture { db ->
            db.execSQL(sql); val before=definitions(db)
            assertNull(ProjectionEvidenceEpoch.current(db)); assertNull(ProjectionEvidenceEpoch.current(db))
            assertEquals(before,definitions(db))
        }
        fixture { db ->
            db.execSQL("DROP TRIGGER projection_evidence_platform_insert")
            db.execSQL("CREATE TRIGGER projection_evidence_platform_insert AFTER INSERT ON platform BEGIN SELECT 1; END")
            assertNull(ProjectionEvidenceEpoch.current(db))
        }
    }

    @Test fun malformedMissingOrExhaustedStateDoesNotRepairItselfOrBlockSourceWrites() {
        for (mutation in listOf("DELETE FROM projection_evidence_epoch", "UPDATE projection_evidence_epoch SET revision=1.5",
            "UPDATE projection_evidence_epoch SET revision=-1", "UPDATE projection_evidence_epoch SET id=2",
            "INSERT INTO projection_evidence_epoch VALUES (2,0)", "UPDATE projection_evidence_epoch SET revision=9223372036854775807")) fixture { db ->
            corrupt(db,mutation); val before=counterRows(db)
            assertNull(ProjectionEvidenceEpoch.current(db))
            db.execSQL("INSERT INTO platform VALUES (1,'still allowed')")
            assertNull(ProjectionEvidenceEpoch.current(db)); assertEquals(before,counterRows(db))
        }
    }

    @Test fun lastSuccessorFencesAtMaximumAndNeverWraps() = fixture { db ->
        corrupt(db,"UPDATE projection_evidence_epoch SET revision=9223372036854775806")
        assertEquals(Long.MAX_VALUE-1,ProjectionEvidenceEpoch.current(db))
        db.execSQL("INSERT INTO platform VALUES (1,'last')")
        assertNull(ProjectionEvidenceEpoch.current(db)); val maximum=counterRows(db)
        db.execSQL("INSERT INTO platform VALUES (2,'source may proceed')")
        assertEquals(maximum,counterRows(db)); assertNull(ProjectionEvidenceEpoch.current(db))
    }

    @Test fun realStoreReopenAndOrdinarySettingsDoNotDependOnAnAvailableProjectionClock() = runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="persistence-test-projection-clock-${UUID.randomUUID()}.db"
        var store=DurableStore.open(context,name)
        try {
            val initial=store.snapshot()
            assertEquals(0L,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
            val command=EditCommand(initial.generation,initial.epoch,UUID.randomUUID(),"manual",listOf(FieldEdit(SettingKey.ManualFollow,0,false)))
            assertTrue(store.edit(command) is EditResult.Durable)
            assertEquals(0L,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
            store.assetTransaction { execSQL("INSERT INTO platform VALUES ('clock-test',1)") }
            assertEquals(1L,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
            val saved=store.snapshot(); store.close(); store=DurableStore.open(context,name)
            assertEquals(saved,store.snapshot()); assertEquals(1L,store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
            store.assetTransaction {
                val guard=usePrepared("SELECT sql FROM sqlite_master WHERE name='projection_evidence_guard_delete'") { check(it.step()); it.getText(0) }
                execSQL("DROP TRIGGER projection_evidence_guard_delete"); execSQL("DELETE FROM projection_evidence_epoch"); execSQL(guard)
            }
            assertNull(store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
            assertTrue(store.edit(command.copy(operationId=UUID.randomUUID(),changes=listOf(FieldEdit(SettingKey.ManualFollow,1,true)))) is EditResult.Durable)
            val corrected=store.snapshot(); store.close(); store=DurableStore.open(context,name)
            assertEquals(corrected,store.snapshot()); assertNull(store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        } finally { store.close(); deleteTestDatabase(context,name) }
    }

    private fun fixture(test: (SQLiteConnection) -> Unit) {
        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execSQL("CREATE TABLE projection_evidence_epoch(id INTEGER PRIMARY KEY NOT NULL,revision INTEGER NOT NULL)")
            sources.forEach { db.execSQL("CREATE TABLE $it(id INTEGER PRIMARY KEY,value TEXT)") }
            ProjectionEvidenceEpoch.install(db); test(db)
        }
    }
    private fun corrupt(db: SQLiteConnection, sql: String) {
        val guards=db.prepare("SELECT name,sql FROM sqlite_master WHERE name GLOB 'projection_evidence_guard_*'").use {
            buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
        }
        guards.forEach { db.execSQL("DROP TRIGGER ${it.first}") }; db.execSQL(sql); guards.forEach { db.execSQL(it.second) }
    }
    private fun definitions(db: SQLiteConnection) = db.prepare("SELECT name,sql FROM sqlite_master WHERE type='trigger' ORDER BY name").use {
        buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
    }
    private fun counterRows(db: SQLiteConnection) = db.prepare("SELECT id,revision,typeof(revision) FROM projection_evidence_epoch ORDER BY id").use {
        buildList { while (it.step()) add(listOf(it.getText(0),it.getText(1),it.getText(2))) }
    }
    private fun rejected(test: () -> Unit) {
        var rejected=false
        try { test() } catch (_: android.database.SQLException) { rejected=true }
        catch (_: androidx.sqlite.SQLiteException) { rejected=true }
        assertTrue("Expected guard/constraint refusal",rejected)
    }
}
