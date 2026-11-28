/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanAdmissionCheckpointTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() {
        name = "persistence-test-scan-admission-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
    }

    @After fun cleanup() = runBlocking {
        if (::store.isInitialized) store.close()
        if (::name.isInitialized) deleteTestDatabase(context, name)
    }

    @Test fun schemaFourteenUpgradePreservesStagingAndCreatesAnEmptyCheckpoint() = runBlocking {
        val generation = UUID.randomUUID()
        legacy14().use { db ->
            db.execSQL("INSERT INTO library_root VALUES ('root', NULL, 'content://provider/tree/tree', 'available', 1, 'personal', 'provider', 'tree')")
            db.execSQL("INSERT INTO scan_generation VALUES ('$generation', 'root', 1, 'staging', 1, 'content://provider/tree/tree', 'personal', 'provider', 'tree')")
            db.execSQL("INSERT INTO scan_frontier VALUES ('$generation', 'tree', NULL, 0, 'leased', 'lease')")
        }
        val source = context.getDatabasePath(name)
        val fingerprint = DatabaseGenerations.fingerprint(source, 14)
        store.snapshot()
        val active = DatabaseGenerations.activeFile(context, name)
        assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 14))
        BundledSQLiteDriver().open(active.path).use { db ->
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM scan_admission_checkpoint"))
            assertEquals(1L, count(db, "SELECT nextSequence FROM scan_admission_meta WHERE id = 1"))
            assertEquals(1L, count(db, "SELECT COUNT(*) FROM scan_frontier WHERE leaseToken = 'lease'"))
        }
    }

    @Test fun requestChargeRecoveryAndRetryPreserveAttemptsAndMoveOnlyToTail() = runBlocking {
        val first = setupGeneration("first")
        val newer = setupGeneration("newer")
        val admissions = store.scanAdmissions()
        val firstQueued = queued(admissions.request(first))
        val newerQueued = queued(admissions.request(newer))
        assertTrue(firstQueued.sequence < newerQueued.sequence)
        val charged = updated(admissions.charge(first, firstQueued.revision, 1_000))
        assertEquals(1, charged.attemptsStarted)
        val recovered = updated(admissions.recoverCharged(first, charged.revision))
        assertEquals(1, recovered.attemptsStarted)
        assertEquals(1_000L, recovered.retryDelayMillis)
        assertEquals(ScanAdmissionCheckpoints.QUEUED, recovered.phase)
        assertTrue(recovered.sequence > newerQueued.sequence)
        val recharged = updated(admissions.charge(first, recovered.revision, 2_000))
        val retried = updated(admissions.retry(first, recharged.revision, 2_000))
        assertEquals(2, retried.attemptsStarted)
        assertEquals(2_000L, retried.retryDelayMillis)
        assertTrue(retried.sequence > recovered.sequence)
    }

    @Test fun boundedNonterminalSnapshotRetainsDurableFifoAndChargedPhase() = runBlocking {
        val first = setupGeneration("snapshot-first")
        val second = setupGeneration("snapshot-second")
        val admissions = store.scanAdmissions()
        val queuedFirst = queued(admissions.request(first))
        val queuedSecond = queued(admissions.request(second))
        val chargedFirst = updated(admissions.charge(first, queuedFirst.revision, 1_000))
        val snapshot = admissions.nonterminal(2) as ScanAdmissionSnapshotResult.Available
        assertEquals(listOf(first, second), snapshot.checkpoints.map { it.generationId })
        assertEquals(listOf(chargedFirst.revision, queuedSecond.revision), snapshot.checkpoints.map { it.revision })
        assertEquals(listOf(ScanAdmissionCheckpoints.CHARGED, ScanAdmissionCheckpoints.QUEUED), snapshot.checkpoints.map { it.phase })
        assertEquals(1, (admissions.nonterminal(1) as ScanAdmissionSnapshotResult.Available).checkpoints.size)
    }

    @Test fun fifthChargedAttemptTerminatesInsteadOfResettingItsBudget() = runBlocking {
        val generation = setupGeneration("finite")
        val admissions = store.scanAdmissions()
        var checkpoint = queued(admissions.request(generation))
        repeat(4) {
            checkpoint = updated(admissions.charge(generation, checkpoint.revision, 1_000))
            checkpoint = updated(admissions.retry(generation, checkpoint.revision, 1_000))
        }
        checkpoint = updated(admissions.charge(generation, checkpoint.revision, 1_000))
        assertEquals(5, checkpoint.attemptsStarted)
        assertEquals(ScanAdmissionMutationResult.Exhausted, admissions.retry(generation, checkpoint.revision, 1_000))
        val terminal = requireNotNull(admissions.checkpoint(generation))
        assertEquals(ScanAdmissionCheckpoints.TERMINAL, terminal.phase)
        assertEquals(ScanAdmissionCheckpoints.EXHAUSTED, terminal.terminalReason)
        assertEquals(5, terminal.attemptsStarted)
        assertEquals(ScanAdmissionRequestResult.TerminalRetained, admissions.request(generation))
    }

    @Test fun closeReopenTreatsChargedWorkAsAmbiguousAndRetainsItsFullDelay() = runBlocking {
        val generation = setupGeneration("reopen")
        val queued = queued(store.scanAdmissions().request(generation))
        val charged = updated(store.scanAdmissions().charge(generation, queued.revision, 30_000))
        store.close()
        store = DurableStore.open(context, name)
        val recovered = updated(store.scanAdmissions().recoverCharged(generation, charged.revision))
        assertEquals(1, recovered.attemptsStarted)
        assertEquals(30_000L, recovered.retryDelayMillis)
        assertEquals(ScanAdmissionCheckpoints.QUEUED, recovered.phase)
        assertTrue(recovered.sequence > queued.sequence)
    }

    /**
     * INV-561 (baseline 662): a charged attempt left by an ended process whose folder then changed can never resume; it
     * becomes terminal with its staging fenced, so the folder's next scan stages instead of being refused for good.
     * Found October 15, 2026: the nightly's test folder answered NotStarted to every scan after one such attempt.
     */
    @Test fun aChargedAttemptWhoseFolderChangedEndsAndNeverBlocksTheNextScan() = runBlocking {
        val generation = setupGeneration("changed")
        val queued = queued(store.scanAdmissions().request(generation))
        val charged = updated(store.scanAdmissions().charge(generation, queued.revision, 0))
        store.close() // the process that charged it ends
        store = DurableStore.open(context, name)
        store.assetTransaction { // the folder is removed and added back meanwhile
            usePrepared("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'changed'") { it.step() }
        }
        assertEquals(ScanAdmissionMutationResult.RootChanged, store.scanAdmissions().recoverCharged(generation, charged.revision))
        val ended = store.scanAdmissions().checkpoint(generation)
        assertEquals(ScanAdmissionCheckpoints.TERMINAL, ended?.phase)
        assertEquals("root_changed", ended?.terminalReason)
        val next = UUID.randomUUID()
        assertEquals("the folder scans again", ScanStageBeginResult.Staged,
            store.scans().begin(ScanGenerationRequest(next, "changed", 2, "changed", 1)))
    }

    @Test fun staleOrChangedRootCannotChargeAndCancellationCannotRevive() = runBlocking {
        val generation = setupGeneration("stale")
        val admissions = store.scanAdmissions()
        val checkpoint = queued(admissions.request(generation))
        assertEquals(ScanAdmissionMutationResult.Stale, admissions.charge(generation, checkpoint.revision + 1, 0))
        store.assetTransaction {
            usePrepared("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'stale'") { it.step() }
        }
        assertEquals(ScanAdmissionMutationResult.RootChanged, admissions.charge(generation, checkpoint.revision, 0))
        val cancelled = updated(admissions.cancel(generation, checkpoint.revision))
        assertEquals(ScanAdmissionCheckpoints.CANCELLED, cancelled.terminalReason)
        assertEquals(ScanAdmissionMutationResult.InvalidPhase, admissions.recoverCharged(generation, cancelled.revision))
        assertEquals(ScanAdmissionRequestResult.TerminalRetained, admissions.request(generation))
    }

    @Test fun checkpointCapacityAndSequenceOverflowRejectBeforeDurableMutation() = runBlocking {
        val admissions = store.scanAdmissions()
        repeat(ScanAdmissionCheckpoints.MAX_NONTERMINAL.toInt()) { index ->
            val generation = setupGeneration("root-$index")
            assertTrue(admissions.request(generation) is ScanAdmissionRequestResult.Queued)
        }
        assertEquals(ScanAdmissionRequestResult.AtCapacity, admissions.request(setupGeneration("overflow")))
        store.assetTransaction {
            usePrepared("UPDATE scan_admission_checkpoint SET phase = 'terminal', terminalReason = 'cancelled' WHERE rootId = 'root-0'") { it.step() }
            usePrepared("UPDATE scan_admission_meta SET nextSequence = ? WHERE id = 1") {
                it.bindLong(1, Long.MAX_VALUE); it.step()
            }
        }
        val overflow = setupGeneration("sequence-overflow")
        assertEquals(ScanAdmissionRequestResult.AllocationRefused, admissions.request(overflow))
        assertEquals(null, admissions.checkpoint(overflow))
        val retainedSequence = store.assetTransaction { usePrepared("SELECT nextSequence FROM scan_admission_meta WHERE id=1") {
            check(it.step()); it.getLong(0)
        } }
        assertEquals(Long.MAX_VALUE, retainedSequence)
    }

    @Test fun storeReplacementFencesTheOldCheckpointHandle() = runBlocking {
        val generation = setupGeneration("owner")
        val old = store.scanAdmissions()
        store.assetTransaction {
            usePrepared("UPDATE store_meta SET generation = ? WHERE id = 1") {
                it.bindText(1, UUID.randomUUID().toString()); it.step()
            }
        }
        assertEquals(ScanAdmissionRequestResult.StoreChanged, old.request(generation))
        val fresh = store.scanAdmissions()
        assertTrue(fresh !== old)
        assertTrue(fresh.request(generation) is ScanAdmissionRequestResult.Queued)
    }

    private suspend fun setupGeneration(rootId: String): UUID {
        store.assetTransaction {
            usePrepared("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES (?, NULL, ?, 'available', 1, 'personal', 'provider', ?)") {
                it.bindText(1, rootId); it.bindText(2, "content://provider/tree/$rootId"); it.bindText(3, rootId); it.step()
            }
        }
        val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(generation, rootId, 1, rootId, 1)))
        return generation
    }

    private fun queued(result: ScanAdmissionRequestResult): ScanAdmissionCheckpoint =
        (result as? ScanAdmissionRequestResult.Queued)?.checkpoint ?: error("Expected queued, got $result")
    private fun updated(result: ScanAdmissionMutationResult): ScanAdmissionCheckpoint =
        (result as? ScanAdmissionMutationResult.Updated)?.checkpoint ?: error("Expected update, got $result")

    private fun legacy14(): SQLiteConnection {
        val file = context.getDatabasePath(name)
        requireNotNull(file.parentFile).mkdirs()
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/14.json").bufferedReader()
            .use { JSONObject(it.readText()).getJSONObject("database") }
        val db = BundledSQLiteDriver().open(file.path)
        for (index in 0 until schema.getJSONArray("entities").length()) {
            val table = schema.getJSONArray("entities").getJSONObject(index)
            db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
            val indices = table.optJSONArray("indices") ?: org.json.JSONArray()
            for (position in 0 until indices.length()) db.execSQL(indices.getJSONObject(position).getString("createSql")
                .replace("\${TABLE_NAME}", table.getString("tableName")))
        }
        val setup = schema.getJSONArray("setupQueries")
        for (index in 0 until setup.length()) db.execSQL(setup.getString(index))
        db.execSQL("PRAGMA user_version = 14")
        db.execSQL("INSERT INTO store_meta VALUES (1, '${UUID.randomUUID()}', 1, 1, 0, 1, 1)")
        return db
    }

    private fun version(file: java.io.File): Long = BundledSQLiteDriver().open(file.path).use { db ->
        db.prepare("PRAGMA user_version").use { check(it.step()); it.getLong(0) }
    }
    private fun count(db: SQLiteConnection, sql: String): Long = db.prepare(sql).use { check(it.step()); it.getLong(0) }
}
