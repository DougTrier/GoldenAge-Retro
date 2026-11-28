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
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanAdmissionSequenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var store: DurableStore
    private lateinit var name: String
    @Before fun setup() { name = "persistence-test-scan-sequence-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun ignoredAllocatorUpdateCannotQueueUnderAnUnchangedSequence() = runBlocking {
        val generation = stage("first")
        store.assetTransaction {
            execSQL("INSERT INTO scan_admission_meta VALUES (1,1)")
            execSQL("CREATE TRIGGER reject_sequence BEFORE UPDATE ON scan_admission_meta BEGIN SELECT RAISE(IGNORE); END")
        }
        assertEquals(ScanAdmissionRequestResult.AllocationRefused, store.scanAdmissions().request(generation))
        assertEquals(0L, number("SELECT COUNT(*) FROM scan_admission_checkpoint"))
        assertEquals(1L, number("SELECT nextSequence FROM scan_admission_meta WHERE id=1"))
    }

    @Test fun ignoredCheckpointInsertCannotReportAQueuedGeneration() = runBlocking {
        val generation = stage("first")
        store.assetTransaction { execSQL("CREATE TRIGGER reject_checkpoint BEFORE INSERT ON scan_admission_checkpoint BEGIN SELECT RAISE(IGNORE); END") }
        assertEquals(ScanAdmissionRequestResult.AllocationRefused, store.scanAdmissions().request(generation))
        assertEquals(0L, number("SELECT COUNT(*) FROM scan_admission_checkpoint"))
        assertEquals(0L, number("SELECT COUNT(*) FROM scan_admission_meta"))
    }

    @Test fun missingAllocatorCannotRestartAtOneWithRetainedCheckpoints() = runBlocking {
        val first = stage("first"); val second = stage("second")
        store.scanAdmissions().request(first)
        store.assetTransaction { execSQL("DELETE FROM scan_admission_meta") }
        assertEquals(ScanAdmissionRequestResult.AllocationRefused, store.scanAdmissions().request(second))
        assertEquals(1L, number("SELECT COUNT(*) FROM scan_admission_checkpoint"))
        assertEquals(0L, number("SELECT COUNT(*) FROM scan_admission_meta"))
    }

    @Test fun freshAllocationExactRetriesAndMaximumSuccessorPreserveMonotonicEvidence() = runBlocking {
        val first = stage("first")
        val admissions = store.scanAdmissions()
        val queued = (admissions.request(first) as ScanAdmissionRequestResult.Queued).checkpoint
        assertEquals(1L, queued.sequence)
        assertEquals(2L, number("SELECT nextSequence FROM scan_admission_meta"))
        val second = stage("second")
        store.assetTransaction { execSQL("UPDATE scan_admission_meta SET nextSequence=${Long.MAX_VALUE - 1}") }
        assertEquals(Long.MAX_VALUE - 1, (admissions.request(second) as ScanAdmissionRequestResult.Queued).checkpoint.sequence)
        assertEquals(Long.MAX_VALUE, number("SELECT nextSequence FROM scan_admission_meta"))
        val third = stage("third")
        val before = state()
        assertEquals(ScanAdmissionRequestResult.AllocationRefused, admissions.request(third))
        assertEquals(before, state())
        assertEquals(ScanAdmissionRequestResult.AlreadyQueued, admissions.request(first))
        val cancelled = admissions.cancel(first, queued.revision) as ScanAdmissionMutationResult.Updated
        assertEquals(ScanAdmissionCheckpoints.TERMINAL, cancelled.checkpoint.phase)
        assertEquals(ScanAdmissionRequestResult.TerminalRetained, admissions.request(first))
        assertEquals(Long.MAX_VALUE, number("SELECT nextSequence FROM scan_admission_meta"))
    }

    @Test fun ignoredOrAbortedInitializationAndCheckpointInsertRollBackBothRows() = runBlocking {
        val generation = stage("first")
        for (table in listOf("scan_admission_meta", "scan_admission_checkpoint")) for (action in listOf("IGNORE", "ABORT,'fixture'")) {
            store.assetTransaction { execSQL("CREATE TRIGGER fail_insert BEFORE INSERT ON $table BEGIN SELECT RAISE($action); END") }
            val before = state()
            assertEquals(ScanAdmissionRequestResult.AllocationRefused, store.scanAdmissions().request(generation))
            assertEquals(before, state())
            store.assetTransaction { execSQL("DROP TRIGGER fail_insert") }
        }
        assertEquals(1L, (store.scanAdmissions().request(generation) as ScanAdmissionRequestResult.Queued).checkpoint.sequence)
    }

    @Test fun corruptMissingSingletonAndNonintegerAllocatorNeverRepairThemselves() = runBlocking {
        val generation = stage("first")
        for (value in listOf("0", "-1", "1.5", "'broken'", Long.MAX_VALUE.toString())) {
            store.assetTransaction { execSQL("INSERT INTO scan_admission_meta VALUES(1,$value)") }
            val before = state()
            assertEquals(ScanAdmissionRequestResult.AllocationRefused, store.scanAdmissions().request(generation))
            assertEquals(before, state())
            store.assetTransaction { execSQL("DELETE FROM scan_admission_meta") }
        }
        for (rows in listOf("(2,1)", "(1,1),(2,1)")) {
            store.assetTransaction { execSQL("INSERT INTO scan_admission_meta VALUES $rows") }
            val before = state()
            assertEquals(ScanAdmissionRequestResult.AllocationRefused, store.scanAdmissions().request(generation))
            assertEquals(before, state())
            store.assetTransaction { execSQL("DELETE FROM scan_admission_meta") }
        }
    }

    @Test fun backwardAllocatorAndInvalidRetainedPhasesOrSequencesRefuseWithoutRenumbering() = runBlocking {
        val first = stage("first"); val second = stage("second")
        store.scanAdmissions().request(first)
        for (sql in listOf("UPDATE scan_admission_meta SET nextSequence=1", "UPDATE scan_admission_checkpoint SET sequence=0",
            "UPDATE scan_admission_checkpoint SET sequence=2", "UPDATE scan_admission_checkpoint SET phase='unknown'")) {
            store.assetTransaction { execSQL(sql) }
            val before = state()
            assertEquals(ScanAdmissionRequestResult.AllocationRefused, store.scanAdmissions().request(second))
            assertEquals(before, state())
            store.assetTransaction { execSQL("UPDATE scan_admission_meta SET nextSequence=2"); execSQL("UPDATE scan_admission_checkpoint SET sequence=1,phase='queued'") }
        }
    }

    @Test fun abortedAndAfterWriteCorruptedAllocatorRefuseEvenWhenChangesSaysOne() = runBlocking {
        val generation = stage("first")
        store.assetTransaction { execSQL("INSERT INTO scan_admission_meta VALUES(1,1)") }
        for (trigger in listOf(
            "BEFORE UPDATE ON scan_admission_meta BEGIN SELECT RAISE(ABORT,'fixture'); END",
            "AFTER UPDATE ON scan_admission_meta BEGIN UPDATE scan_admission_meta SET nextSequence=OLD.nextSequence WHERE id=1; END",
            "AFTER INSERT ON scan_admission_checkpoint BEGIN UPDATE scan_admission_meta SET nextSequence=1 WHERE id=1; END",
            "AFTER INSERT ON scan_admission_checkpoint BEGIN UPDATE scan_admission_checkpoint SET sequence=99; END",
        )) {
            store.assetTransaction { execSQL("CREATE TRIGGER corrupt_write $trigger") }
            val before = state()
            assertEquals(ScanAdmissionRequestResult.AllocationRefused, store.scanAdmissions().request(generation))
            assertEquals(before, state())
            store.assetTransaction { execSQL("DROP TRIGGER corrupt_write") }
        }
    }

    @Test fun retryAndRecoveryCheckpointFailuresRestoreAllocatorChargedStateAndAttempts() = runBlocking {
        val generation = stage("first")
        val admissions = store.scanAdmissions()
        val queued = (admissions.request(generation) as ScanAdmissionRequestResult.Queued).checkpoint
        val charged = (admissions.charge(generation, queued.revision, 1000) as ScanAdmissionMutationResult.Updated).checkpoint
        for (table in listOf("scan_admission_meta", "scan_admission_checkpoint")) for (action in listOf("IGNORE", "ABORT,'fixture'")) {
            store.assetTransaction { execSQL("CREATE TRIGGER fail_update BEFORE UPDATE ON $table BEGIN SELECT RAISE($action); END") }
            val before = state()
            assertEquals(ScanAdmissionMutationResult.AllocationRefused, admissions.retry(generation, charged.revision, 2000))
            assertEquals(before, state())
            assertEquals(ScanAdmissionMutationResult.AllocationRefused, admissions.recoverCharged(generation, charged.revision))
            assertEquals(before, state())
            assertEquals(charged, admissions.checkpoint(generation))
            store.assetTransaction { execSQL("DROP TRIGGER fail_update") }
        }
        val retried = (admissions.retry(generation, charged.revision, 2000) as ScanAdmissionMutationResult.Updated).checkpoint
        assertEquals(2L, retried.sequence)
        assertEquals(1, retried.attemptsStarted)
        assertEquals(2000L, retried.retryDelayMillis)
    }

    @Test fun terminalReuseFailureAndRevisionExhaustionDoNotConsumeASequence() = runBlocking {
        val first = stage("first")
        val admissions = store.scanAdmissions()
        val queued = (admissions.request(first) as ScanAdmissionRequestResult.Queued).checkpoint
        admissions.cancel(first, queued.revision)
        store.scans().fence(first)
        val replacement = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(replacement, "first", 1, "first", 1)))
        for (action in listOf("IGNORE", "ABORT,'fixture'")) {
            store.assetTransaction { execSQL("CREATE TRIGGER fail_reuse BEFORE UPDATE ON scan_admission_checkpoint BEGIN SELECT RAISE($action); END") }
            val before = state()
            assertEquals(ScanAdmissionRequestResult.AllocationRefused, admissions.request(replacement))
            assertEquals(before, state())
            store.assetTransaction { execSQL("DROP TRIGGER fail_reuse") }
        }
        store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET checkpointRevision=${Long.MAX_VALUE}") }
        val before = state()
        assertEquals(ScanAdmissionRequestResult.AllocationRefused, admissions.request(replacement))
        assertEquals(before, state())
        store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET checkpointRevision=2") }
        val next = (admissions.request(replacement) as ScanAdmissionRequestResult.Queued).checkpoint
        assertEquals(2L, next.sequence)
        assertEquals(3L, next.revision)
    }

    @Test fun retryRevisionExhaustionLeavesTheOriginalChargedCheckpointIntact() = runBlocking {
        val generation = stage("first")
        val admissions = store.scanAdmissions()
        val queued = (admissions.request(generation) as ScanAdmissionRequestResult.Queued).checkpoint
        admissions.charge(generation, queued.revision, 1000)
        store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET checkpointRevision=${Long.MAX_VALUE}") }
        val before = state()
        assertEquals(ScanAdmissionMutationResult.AllocationRefused, admissions.retry(generation, Long.MAX_VALUE, 1000))
        assertEquals(ScanAdmissionMutationResult.AllocationRefused, admissions.recoverCharged(generation, Long.MAX_VALUE))
        assertEquals(before, state())
    }

    @Test fun atomicStartRollsBackNewStagingAndNeverLeavesAResidentPermit() = runBlocking {
        val old = stage("first")
        store.scans().fence(old)
        val replacement = UUID.randomUUID()
        store.assetTransaction { execSQL("CREATE TRIGGER fail_start BEFORE INSERT ON scan_admission_checkpoint BEGIN SELECT RAISE(IGNORE); END") }
        val scheduler = store.scanScheduler()
        assertEquals(ScanScheduleStartResult.AdmissionRefused(ScanAdmissionRequestResult.AllocationRefused),
            ScanStartCoordinator.open(store).start(ScanGenerationRequest(replacement, "first", 1, "first", 1)))
        assertEquals(0L, number("SELECT COUNT(*) FROM scan_generation WHERE generationId='$replacement'"))
        assertEquals(0L, number("SELECT COUNT(*) FROM scan_frontier WHERE generationId='$replacement'"))
        assertEquals(0L, number("SELECT COUNT(*) FROM scan_admission_checkpoint"))
        assertEquals(0L, number("SELECT COUNT(*) FROM scan_admission_meta"))
        assertEquals(ScanScheduleAcquireResult.Empty, scheduler.acquire().result)
    }

    @Test fun directSchedulerRequestSurfacesAllocationRefusalWithoutDispatch() = runBlocking {
        val generation = stage("first")
        store.assetTransaction { execSQL("INSERT INTO scan_admission_meta VALUES(1,${Long.MAX_VALUE})") }
        val scheduler = store.scanScheduler()
        assertEquals(ScanScheduleRequestResult.AllocationRefused, scheduler.request(generation))
        assertEquals(ScanScheduleAcquireResult.Empty, scheduler.acquire().result)
    }

    private suspend fun state(): Pair<List<String>, List<String>> = store.assetTransaction {
        fun quoted(index: Int, row: androidx.sqlite.SQLiteStatement): String = if (row.isNull(index)) "NULL" else row.getText(index)
        val meta = usePrepared("SELECT quote(id),quote(nextSequence),typeof(nextSequence) FROM scan_admission_meta ORDER BY id") { row ->
            buildList { while (row.step()) add((0..2).joinToString("|") { quoted(it, row) }) }
        }
        val checkpoints = usePrepared("SELECT rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason FROM scan_admission_checkpoint ORDER BY rootId") { row ->
            buildList { while (row.step()) add((0..7).joinToString("|") { quoted(it, row) }) }
        }
        meta to checkpoints
    }

    private suspend fun stage(root: String): UUID {
        store.assetTransaction { usePrepared("INSERT INTO library_root VALUES (?,NULL,?,'available',1,'personal','provider',?)") {
            it.bindText(1, root); it.bindText(2, "content://provider/tree/$root"); it.bindText(3, root); it.step()
        } }
        val id = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(id, root, 1, root, 1)))
        return id
    }
    private suspend fun number(sql: String): Long = store.assetTransaction { usePrepared(sql) { check(it.step()); it.getLong(0) } }
}
