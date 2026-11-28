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
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorObservationPageTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000281")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)
    private val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)

    @Test fun orphanJournalIsChangedRatherThanAnEmptyPage() = runBlocking {
        withStore { store ->
            seed(store, 1)
            val source = StoreDescriptorObservationPages.forStore(store)
            store.assetTransaction { execSQL("DELETE FROM scan_observation WHERE generationId='$generation'") }
            assertEquals(DescriptorObservationPageResult.Changed, source.page(DescriptorObservationPageRequest(receipt, provenance)))
        }
    }

    @Test fun individuallyCurrentRowsMustStillBelongToTheSameReceipt() = runBlocking {
        withStore { store ->
            seed(store, 1)
            // The current stored provenance can lag a receipt CAS. Matching each row separately
            // must not authorize a mixed-generation/revision snapshot.
            val mismatched = provenance.copy(receiptRevision = 2)
            store.assetTransaction { execSQL("UPDATE root_reconciliation_provenance SET receiptRevision=2 WHERE rootId='root'") }
            val page = StoreDescriptorObservationPages.forStore(store).page(DescriptorObservationPageRequest(receipt, mismatched))
            val nomination = StoreDescriptorObservationNominations.forStore(store).current(
                DescriptorObservationNominationRequest(receipt, mismatched, "descriptor-000"),
            )
            val snapshot = StoreDescriptorReaderAndroidAuthoritySnapshots(store, store.snapshot().generation).current(
                DescriptorReaderAndroidAuthorityRequest(receipt, mismatched, "descriptor-000"),
            )
            assertEquals(listOf(DescriptorObservationPageResult.Changed, DescriptorObservationNominationResult.Changed,
                DescriptorReaderAndroidAuthoritySnapshotResult.Changed), listOf(page, nomination, snapshot))
        }
    }

    @Test fun pagesAtTwoHundredWithoutFullGenerationMaterialization() = runBlocking {
        withStore { store ->
            seed(store, 202); val source = StoreDescriptorObservationPages.forStore(store)
            val first = source.page(DescriptorObservationPageRequest(receipt, provenance)) as DescriptorObservationPageResult.Page
            assertEquals(200, first.documentIds.size); assertEquals("descriptor-199", first.nextAfterDocumentId)
            val last = source.page(DescriptorObservationPageRequest(receipt, provenance, first.nextAfterDocumentId)) as DescriptorObservationPageResult.Page
            assertEquals(listOf("descriptor-200", "descriptor-201"), last.documentIds); assertEquals(null, last.nextAfterDocumentId)
        }
    }

    @Test fun changedEvidenceAndLegacyOverflowRefusePage() = runBlocking {
        withStore { store ->
            seed(store, 1); val source = StoreDescriptorObservationPages.forStore(store)
            store.assetTransaction { execSQL("UPDATE scan_descriptor_observation SET grammar='Gdi' WHERE generationId='$generation'") }
            assertEquals(DescriptorObservationPageResult.Changed, source.page(DescriptorObservationPageRequest(receipt, provenance)))
        }
        withStore { store ->
            seed(store, 1); val source = StoreDescriptorObservationPages.forStore(store)
            store.assetTransaction { execSQL("UPDATE scan_descriptor_observation_state SET state='overflowed' WHERE generationId='$generation'") }
            assertEquals(DescriptorObservationPageResult.Ineligible, source.page(DescriptorObservationPageRequest(receipt, provenance)))
        }
    }

    @Test fun invalidLimitAndRootDriftAreFinite() = runBlocking {
        withStore { store ->
            seed(store, 1); val source = StoreDescriptorObservationPages.forStore(store)
            assertEquals(DescriptorObservationPageResult.Ineligible, source.page(DescriptorObservationPageRequest(receipt, provenance, limit = 201)))
            store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root'") }
            assertEquals(DescriptorObservationPageResult.Changed, source.page(DescriptorObservationPageRequest(receipt, provenance)))
        }
    }

    @Test fun exactBoundaryMiddleFinalAndEmptyPagesPreserveEvidence() = runBlocking {
        for (count in listOf(0, 200, 201, 401)) withStore { store ->
            seed(store, count)
            val before = store.snapshot()
            val source = StoreDescriptorObservationPages.forStore(store)
            val seen = mutableListOf<String>()
            var after: String? = null
            do {
                val page = source.page(DescriptorObservationPageRequest(receipt, provenance, after)) as DescriptorObservationPageResult.Page
                assertEquals(minOf(200, count - seen.size), page.documentIds.size)
                seen += page.documentIds
                after = page.nextAfterDocumentId
            } while (after != null)
            assertEquals((0 until count).map { "descriptor-%03d".format(it) }, seen)
            assertEquals(before, store.snapshot())
            assertEquals(count, store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM scan_descriptor_observation") { it.step(); it.getLong(0).toInt() }
            })
        }
    }

    @Test fun staleReceiptProvenanceDigestAndLookaheadOrphanRefuse() = runBlocking {
        withStore { store ->
            seed(store, 201)
            val source = StoreDescriptorObservationPages.forStore(store)
            assertEquals(DescriptorObservationPageResult.Changed,
                source.page(DescriptorObservationPageRequest(receipt.copy(receiptRevision = 2), provenance)))
            assertEquals(DescriptorObservationPageResult.Changed,
                source.page(DescriptorObservationPageRequest(receipt, provenance.copy(provenanceRevision = 2))))
            store.assetTransaction { execSQL("UPDATE scan_descriptor_observation SET evidenceDigest='wrong' WHERE documentId='descriptor-200'") }
            assertEquals(DescriptorObservationPageResult.Changed, source.page(DescriptorObservationPageRequest(receipt, provenance)))
            store.assetTransaction { execSQL("DELETE FROM scan_observation WHERE documentId='descriptor-200'") }
            assertEquals(DescriptorObservationPageResult.Changed, source.page(DescriptorObservationPageRequest(receipt, provenance)))
        }
    }

    @Test fun invalidCursorAndCancelledCallerNeverYieldAPage() = runBlocking {
        withStore { store ->
            seed(store, 1)
            val source = StoreDescriptorObservationPages.forStore(store)
            for (cursor in listOf("", " ", "x".repeat(4097))) {
                assertEquals(DescriptorObservationPageResult.Ineligible,
                    source.page(DescriptorObservationPageRequest(receipt, provenance, cursor)))
            }
            var result: DescriptorObservationPageResult? = null
            try {
                withContext(Job()) {
                    coroutineContext[Job]!!.cancel()
                    result = source.page(DescriptorObservationPageRequest(receipt, provenance))
                }
            } catch (_: CancellationException) { /* The cancelled child must not escape as a success. */ }
            assertEquals(DescriptorObservationPageResult.Cancelled, result)
        }
    }

    private suspend fun seed(store: DurableStore, count: Int) = store.assetTransaction {
        execSQL("INSERT INTO library_root VALUES ('root', NULL, 'content://example/tree/root', 'available', 1, 'profile', 'example', 'root')")
        execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
        execSQL("INSERT INTO scan_admission_checkpoint VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
        execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
        execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root', '$generation', 1, 1, 'plan', 1)")
        execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation', 'available')")
        repeat(count) { index ->
            val id = "descriptor-%03d".format(index); val name = "$id.m3u"
            execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$generation', '$id', NULL, NULL, '$name', 1, 1, NULL)")
            val digest = descriptorObservationEvidenceDigest(id, null, null, name, 1, 1, null)
            usePrepared("INSERT INTO scan_descriptor_observation VALUES (?, ?, ?, ?)") { it.bindText(1, generation.toString()); it.bindText(2, id); it.bindText(3, digest); it.bindText(4, "Playlist"); it.step() }
        }
    }

    private suspend fun withStore(block: suspend (DurableStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-descriptor-page-${UUID.randomUUID()}.db"; val store = DurableStore.open(context, name)
        try { block(store) } finally { store.close(); deleteTestDatabase(context, name) }
    }
}
