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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanPublicationReceiptsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() { name = "persistence-test-publication-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun completeGenerationReceiptIsIdempotentAndNewerAdmissionUsesExactCas() = runBlocking {
        val old = seed("root", "old")
        val receipts = store.scanPublicationReceipts()
        assertEquals(ScanPublicationAdmissionResult.Admitted(ScanPublicationReceipt("root", old, 1, 1)), receipts.admit(old, null))
        assertEquals(ScanPublicationAdmissionResult.AlreadyAdmitted(ScanPublicationReceipt("root", old, 1, 1)), receipts.admit(old, null))

        val newer = seed("root", "new", checkpoint = false)
        store.assetTransaction {
            execSQL("UPDATE scan_admission_checkpoint SET generationId = '${newer}', sequence = 2, checkpointRevision = 2 WHERE rootId = 'root'")
        }
        assertEquals(ScanPublicationAdmissionResult.ReceiptChanged(ScanPublicationReceipt("root", old, 1, 1)), receipts.admit(newer, null))
        assertEquals(ScanPublicationAdmissionResult.Admitted(ScanPublicationReceipt("root", newer, 1, 2)), receipts.admit(newer, old))
        assertEquals(ScanPublicationReceipt("root", newer, 1, 2), receipts.receipt("root"))
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(old, newer))
        assertEquals(ScanPublicationReceipt("root", newer, 1, 2), receipts.receipt("root"))
    }

    @Test fun incompleteChangedOrNonterminalGenerationNeverCreatesReceipt() = runBlocking {
        val complete = seed("changed", "complete")
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'changed'") }
        val receipts = store.scanPublicationReceipts()
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(complete, null))
        assertEquals(null, receipts.receipt("changed"))

        val incomplete = seed("incomplete", "incomplete", frontierState = "pending")
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(incomplete, null))
        assertEquals(null, receipts.receipt("incomplete"))
    }

    @Test fun exhaustedReceiptRevisionRetriesExactlyButNeverWrapsOrReplacesEvidence() = runBlocking {
        val original = seed("root", "original")
        val receipts = store.scanPublicationReceipts()
        receipts.admit(original, null)
        store.assetTransaction { execSQL("UPDATE scan_publication_receipt SET receiptRevision=${Long.MAX_VALUE}") }
        val exhausted = ScanPublicationReceipt("root", original, 1, Long.MAX_VALUE)
        assertEquals(ScanPublicationAdmissionResult.AlreadyAdmitted(exhausted), receipts.admit(original, null))
        val replacement = seed("root", "replacement", checkpoint = false)
        store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET generationId='$replacement' WHERE rootId='root'") }
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(replacement, original))
        assertEquals(exhausted, receipts.receipt("root"))
    }

    @Test fun malformedCurrentReceiptCannotBeReaffirmedOrResetByAnotherGeneration() = runBlocking {
        val original = seed("root", "original")
        val receipts = store.scanPublicationReceipts()
        receipts.admit(original, null)
        store.assetTransaction { execSQL("UPDATE scan_publication_receipt SET rootAvailabilityRevision=2") }
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(original, null))
        assertEquals(ScanPublicationReceipt("root", original, 2, 1), receipts.receipt("root"))
        store.assetTransaction { execSQL("UPDATE scan_publication_receipt SET rootAvailabilityRevision=1,receiptRevision=0") }
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(original, null))
        val replacement = seed("root", "replacement", checkpoint = false)
        store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET generationId='$replacement' WHERE rootId='root'") }
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(replacement, original))
        assertEquals(ScanPublicationReceipt("root", original, 1, 0), receipts.receipt("root"))
    }

    @Test fun ignoredInsertCannotAcknowledgeMissingReceipt() = runBlocking {
        val generation = seed("root", "entry")
        store.assetTransaction { execSQL("CREATE TRIGGER receipt_fault BEFORE INSERT ON scan_publication_receipt BEGIN SELECT RAISE(IGNORE); END") }
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, store.scanPublicationReceipts().admit(generation, null))
        assertEquals(null, store.scanPublicationReceipts().receipt("root"))
    }

    @Test fun alteredInsertRollsBackInsteadOfAcknowledgingProposedValue() = runBlocking {
        val generation = seed("root", "entry")
        store.assetTransaction { execSQL("CREATE TRIGGER receipt_fault AFTER INSERT ON scan_publication_receipt BEGIN UPDATE scan_publication_receipt SET receiptRevision=999; END") }
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, store.scanPublicationReceipts().admit(generation, null))
        assertEquals(null, store.scanPublicationReceipts().receipt("root"))
    }

    @Test fun alteredReplacementKeepsPriorReceipt() = runBlocking {
        val original = seed("root", "entry")
        val receipts = store.scanPublicationReceipts(); receipts.admit(original, null)
        val before = receipts.receipt("root")
        val replacement = seed("root", "replacement", checkpoint = false)
        store.assetTransaction {
            execSQL("UPDATE scan_admission_checkpoint SET generationId='$replacement' WHERE rootId='root'")
            execSQL("CREATE TRIGGER receipt_fault AFTER UPDATE ON scan_publication_receipt BEGIN UPDATE scan_publication_receipt SET receiptRevision=999; END")
        }
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(replacement, original))
        assertEquals(before, receipts.receipt("root"))
    }

    @Test fun changedNamespaceCannotReuseCompletedGeneration() = runBlocking {
        val generation = seed("root", "entry")
        store.assetTransaction { execSQL("UPDATE library_root SET treeDocumentId='different-tree'") }
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, store.scanPublicationReceipts().admit(generation, null))
        assertEquals(null, store.scanPublicationReceipts().receipt("root"))
    }

    @Test fun fractionalStoredRevisionCannotBeCoercedIntoExactRetry() = runBlocking {
        val generation = seed("root", "entry")
        val receipts = store.scanPublicationReceipts(); receipts.admit(generation, null)
        store.assetTransaction { execSQL("UPDATE scan_publication_receipt SET receiptRevision=1.5") }
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(generation, null))
    }

    @Test fun insertTriggerChangingSourceRollsBackReceiptAndSourceMutation() = runBlocking {
        val generation = seed("root", "entry")
        store.assetTransaction { execSQL("CREATE TRIGGER receipt_fault AFTER INSERT ON scan_publication_receipt BEGIN UPDATE library_root SET availability='unavailable'; END") }
        assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, store.scanPublicationReceipts().admit(generation, null))
        assertEquals(null, store.scanPublicationReceipts().receipt("root"))
        assertEquals("available", store.assetTransaction { usePrepared("SELECT availability FROM library_root") { check(it.step()); it.getText(0) } })
    }

    @Test fun insertTriggerReplacingStoreCannotCommitUnderCapturedOwner() = runBlocking {
        val generation = seed("root", "entry")
        val receipts = store.scanPublicationReceipts()
        val priorStore = store.snapshot().generation
        store.assetTransaction { execSQL("CREATE TRIGGER receipt_fault AFTER INSERT ON scan_publication_receipt BEGIN UPDATE store_meta SET generation='${UUID.randomUUID()}'; END") }
        assertEquals(ScanPublicationAdmissionResult.StoreChanged, receipts.admit(generation, null))
        assertEquals(priorStore, store.snapshot().generation)
        assertEquals(null, receipts.receipt("root"))
    }

    @Test fun abortedAlteredAndSourceChangingWritesPreserveAbsentOrExistingReceipt() = runBlocking {
        val original = seed("root", "entry")
        val receipts = store.scanPublicationReceipts()
        for (replacement in listOf(false, true)) {
            val generation = if (replacement) {
                receipts.admit(original, null)
                seed("root", "replacement", checkpoint = false).also { replacementId ->
                    store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET generationId='$replacementId' WHERE rootId='root'") }
                }
            } else original
            val prior = receipts.receipt("root")
            val event = if (replacement) "UPDATE" else "INSERT"
            for (fault in listOf(
                "BEFORE $event ON scan_publication_receipt BEGIN SELECT RAISE(ABORT,'injected'); END",
                "AFTER $event ON scan_publication_receipt BEGIN UPDATE scan_publication_receipt SET rootAvailabilityRevision=1.5; END",
                "AFTER $event ON scan_publication_receipt BEGIN UPDATE scan_publication_receipt SET receiptRevision=zeroblob(100000); END",
                "AFTER $event ON scan_publication_receipt BEGIN UPDATE scan_frontier SET state='pending'; END",
                "AFTER $event ON scan_publication_receipt BEGIN UPDATE scan_admission_checkpoint SET terminalReason='cancelled'; END",
                "AFTER $event ON scan_publication_receipt BEGIN UPDATE scan_generation SET rootTreeDocumentId='changed'; END",
                "AFTER $event ON scan_publication_receipt BEGIN UPDATE library_root SET providerAuthority='changed'; END",
            )) {
                store.assetTransaction { execSQL("CREATE TRIGGER receipt_fault $fault") }
                assertEquals(fault, ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(generation, prior?.generationId))
                store.assetTransaction { execSQL("DROP TRIGGER receipt_fault") }
                assertEquals(prior, receipts.receipt("root"))
            }
            if (replacement) assertTrue(receipts.admit(generation, original) is ScanPublicationAdmissionResult.Admitted)
        }
    }

    @Test fun ignoredReplacementReturnsPriorCasWithoutDiscardingIt() = runBlocking {
        val original = seed("root", "entry")
        val receipts = store.scanPublicationReceipts(); receipts.admit(original, null)
        val prior = receipts.receipt("root")
        val replacement = seed("root", "replacement", checkpoint = false)
        store.assetTransaction {
            execSQL("UPDATE scan_admission_checkpoint SET generationId='$replacement' WHERE rootId='root'")
            execSQL("CREATE TRIGGER receipt_fault BEFORE UPDATE ON scan_publication_receipt BEGIN SELECT RAISE(IGNORE); END")
        }
        assertEquals(ScanPublicationAdmissionResult.ReceiptChanged(prior), receipts.admit(replacement, original))
        assertEquals(prior, receipts.receipt("root"))
    }

    @Test fun callerCancellationRollsBackAtEveryAdmissionCut() = runBlocking {
        val original = seed("root", "entry")
        val receipts = store.scanPublicationReceipts()
        for (replacement in listOf(false, true)) {
            val generation = if (replacement) {
                receipts.admit(original, null)
                seed("root", "replacement", checkpoint = false).also { replacementId ->
                    store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET generationId='$replacementId' WHERE rootId='root'") }
                }
            } else original
            val prior = receipts.receipt("root")
            for (cut in listOf("validated", "receipt", "commit")) {
                val job = Job()
                val cancellable = ScanPublicationReceipts(store, store.snapshot().generation) { if (it == cut) job.cancel() }
                var returned = false; var cancelled = false
                try { withContext(job) { cancellable.admit(generation, prior?.generationId); returned = true } }
                catch (_: CancellationException) { cancelled = true }
                assertTrue(cut, cancelled); assertEquals(false, returned); assertEquals(prior, receipts.receipt("root"))
            }
        }
    }

    @Test fun malformedRetainedNumericStorageCannotBeTreatedAsMissingOrRepaired() = runBlocking {
        val original = seed("root", "entry")
        val receipts = store.scanPublicationReceipts(); receipts.admit(original, null)
        val replacement = seed("root", "replacement", checkpoint = false)
        for (fault in listOf("rootAvailabilityRevision=1.5", "receiptRevision=1.5",
            "rootAvailabilityRevision=CAST('1' AS BLOB)", "receiptRevision=zeroblob(100000)",
            "receiptRevision=printf('%.*c',100000,'x')")) {
            store.assetTransaction { execSQL("UPDATE scan_publication_receipt SET $fault") }
            assertEquals(null, receipts.receipt("root"))
            assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(original, null))
            store.assetTransaction { execSQL("UPDATE scan_admission_checkpoint SET generationId='$replacement' WHERE rootId='root'") }
            assertEquals(ScanPublicationAdmissionResult.GenerationIneligible, receipts.admit(replacement, null))
            assertEquals(null, receipts.receipt("root"))
            store.assetTransaction {
                execSQL("UPDATE scan_publication_receipt SET rootAvailabilityRevision=1,receiptRevision=1")
                execSQL("UPDATE scan_admission_checkpoint SET generationId='$original' WHERE rootId='root'")
            }
        }
        assertTrue(receipts.admit(original, null) is ScanPublicationAdmissionResult.AlreadyAdmitted)
    }

    @Test fun completeRootReceiptDoesNotRequireDerivedProjectionClock() = runBlocking {
        val generation = seed("root", "entry")
        store.assetTransaction { execSQL("DROP TRIGGER projection_evidence_scan_publication_receipt_insert") }
        assertEquals(null, store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        assertTrue(store.scanPublicationReceipts().admit(generation, null) is ScanPublicationAdmissionResult.Admitted)
        assertEquals(null, store.assetTransaction { ProjectionEvidenceEpoch.current(this) })
        store.close(); store = DurableStore.open(context, name)
        assertTrue(store.scanPublicationReceipts().admit(generation, null) is ScanPublicationAdmissionResult.AlreadyAdmitted)
    }

    private suspend fun seed(rootId: String, suffix: String, checkpoint: Boolean = true,
        frontierState: String = "complete"): UUID {
        val generation = UUID.randomUUID()
        store.assetTransaction {
            execSQL("INSERT OR IGNORE INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('$rootId', NULL, 'content://fixture/tree/$rootId', 'available', 1, 'personal', 'fixture', '$rootId')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, rootGrantUri, rootAndroidProfile, rootProviderAuthority, rootTreeDocumentId, cleanupRevision, cleanupCursor) VALUES ('$generation', '$rootId', 1, 'complete_staged', 1, 'content://fixture/tree/$rootId', 'personal', 'fixture', '$rootId', 0, NULL)")
            execSQL("INSERT INTO scan_frontier(generationId, documentId, parentDocumentId, depth, state, leaseToken) VALUES ('$generation', '$suffix', NULL, 0, '$frontierState', NULL)")
            if (checkpoint) execSQL("INSERT INTO scan_admission_checkpoint(rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason) VALUES ('$rootId', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
        }
        return generation
    }
}
