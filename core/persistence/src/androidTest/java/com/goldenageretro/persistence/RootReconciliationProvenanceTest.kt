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
class RootReconciliationProvenanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000019")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)

    @Before fun setup() = runBlocking {
        name = "persistence-test-reconciliation-provenance-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name)
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('root', NULL, 'content://fixture/tree/root', 'available', 1, 'personal', 'fixture', 'root')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
            execSQL("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason) VALUES ('root','$generation',1,1,1,0,'terminal','completed_frontier')")
        }
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun ignoredProvenanceInsertCannotReportARecordedValue() = runBlocking {
        store.assetTransaction { execSQL("CREATE TRIGGER ignore_provenance BEFORE INSERT ON root_reconciliation_provenance BEGIN SELECT RAISE(IGNORE); END") }
        val result = store.reconciliationProvenance().record(receipt, "plan-a", null)
        assertEquals(RootReconciliationProvenanceResult.ConstraintRefused, result)
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM root_reconciliation_provenance") { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun abortAndIgnoreCannotAcknowledgeMissingOrUnchangedProvenance() = runBlocking {
        for (scoped in listOf(false, true)) for (existing in listOf(false, true)) for (fault in listOf("IGNORE", "ABORT,'fixture'")) {
            resetProvenance()
            val prior = if (existing) (write(scoped, "plan-a", null) as RootReconciliationProvenanceResult.Recorded).value else null
            val table = table(scoped); val operation = if (existing) "UPDATE" else "INSERT"
            store.assetTransaction { execSQL("CREATE TRIGGER reject_provenance BEFORE $operation ON $table BEGIN SELECT RAISE($fault); END") }
            assertEquals("$table/$operation/$fault", RootReconciliationProvenanceResult.ConstraintRefused, write(scoped, "plan-b", prior?.provenanceRevision))
            assertEquals(prior, current(scoped))
            store.assetTransaction { execSQL("DROP TRIGGER reject_provenance") }
            val saved = write(scoped, "plan-b", prior?.provenanceRevision)
            assertEquals(saved, write(scoped, "plan-b", null))
        }
    }

    @Test fun alteredOrDeletedProvenanceWritesRollBackToTheExactPriorRow() = runBlocking {
        for (scoped in listOf(false, true)) for (existing in listOf(false, true)) for (deleting in listOf(false, true)) {
            resetProvenance()
            val prior = if (existing) (write(scoped, "plan-a", null) as RootReconciliationProvenanceResult.Recorded).value else null
            val table = table(scoped); val operation = if (existing) "UPDATE" else "INSERT"
            val mutation = if (deleting) "DELETE FROM $table" else "UPDATE $table SET planDigest='altered'"
            store.assetTransaction { execSQL("CREATE TRIGGER alter_provenance AFTER $operation ON $table BEGIN $mutation; END") }
            assertEquals(RootReconciliationProvenanceResult.ConstraintRefused, write(scoped, "plan-b", prior?.provenanceRevision))
            assertEquals(prior, current(scoped))
            store.assetTransaction { execSQL("DROP TRIGGER alter_provenance") }
        }
    }

    @Test fun exhaustedRevisionAllowsExactRetryButNeverWrapsAChangedWrite() = runBlocking {
        for (scoped in listOf(false, true)) {
            resetProvenance()
            write(scoped, "plan-a", null)
            store.assetTransaction { execSQL("UPDATE ${table(scoped)} SET provenanceRevision=${Long.MAX_VALUE}") }
            val exact = current(scoped)
            assertEquals(RootReconciliationProvenanceResult.Recorded(checkNotNull(exact)), write(scoped, "plan-a", null))
            assertEquals(RootReconciliationProvenanceResult.Ineligible, write(scoped, "plan-b", Long.MAX_VALUE))
            assertEquals(exact, current(scoped))
            store.assetTransaction { execSQL("UPDATE ${table(scoped)} SET provenanceRevision=0") }
            assertEquals(RootReconciliationProvenanceResult.Ineligible, write(scoped, "plan-a", 0))
        }
        assertEquals(RootReconciliationProvenanceResult.Ineligible, store.reconciliationProvenance().record(receipt, " ", null))
    }

    @Test fun nonIntegerProvenanceCannotBeAcknowledgedOrSilentlyRepaired() = runBlocking {
        for (scoped in listOf(false, true)) for (column in listOf("rootAvailabilityRevision", "receiptRevision", "provenanceRevision")) {
            for (value in listOf("1.5", "'1suffix'")) {
                resetProvenance()
                val table = table(scoped)
                store.assetTransaction { execSQL("CREATE TRIGGER malformed_provenance AFTER INSERT ON $table BEGIN UPDATE $table SET $column=$value; END") }
                assertEquals(RootReconciliationProvenanceResult.ConstraintRefused, write(scoped, "plan-a", null))
                assertEquals(null, current(scoped))
                store.assetTransaction { execSQL("DROP TRIGGER malformed_provenance") }
                write(scoped, "plan-a", null)
                store.assetTransaction { execSQL("UPDATE $table SET $column=$value") }
                val malformed = current(scoped)
                assertEquals(0L, malformed!!.provenanceRevision)
                assertEquals(RootReconciliationProvenanceResult.Ineligible, write(scoped, "plan-a", 1))
                assertEquals(malformed, current(scoped))
            }
        }
    }

    private fun table(scoped: Boolean) = if (scoped) "descriptor_reconciliation_provenance" else "root_reconciliation_provenance"
    private suspend fun resetProvenance() = store.assetTransaction {
        execSQL("DELETE FROM descriptor_reconciliation_provenance"); execSQL("DELETE FROM root_reconciliation_provenance")
    }
    private suspend fun current(scoped: Boolean) = store.assetTransaction {
        ReconciliationProvenanceQueries.current(this, receipt.rootId, if (scoped) "cue" else null)
    }
    private suspend fun write(scoped: Boolean, digest: String, revision: Long?): RootReconciliationProvenanceResult {
        val writer = store.reconciliationProvenance()
        if (!scoped) return writer.record(receipt, digest, revision)
        val plan = DescriptorRelationshipPlan(receipt, listOf(PlannedDescriptorRelationship("cue", digest, "track",
            listOf(PlannedDescriptorMember(0, "track", "track.bin", "track-hash")))))
        return writer.recordDescriptor(plan, revision)
    }

    @Test fun exactReceiptRecordsProvenanceWithCasAndNoContentMutation() = runBlocking {
        val provenance = store.reconciliationProvenance()
        val expected = RootReconciliationProvenance("root", generation, 1, 1, "plan-a", 1)
        assertEquals(RootReconciliationProvenanceResult.Recorded(expected), provenance.record(receipt, "plan-a", null))
        assertEquals(RootReconciliationProvenanceResult.Changed(expected), provenance.record(receipt, "plan-b", null))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM content_set") { check(it.step()); assertEquals(0L, it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM content_member") { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }
}
