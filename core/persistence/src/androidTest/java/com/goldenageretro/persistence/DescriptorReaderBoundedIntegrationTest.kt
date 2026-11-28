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
import android.os.CancellationSignal
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorReaderBoundedIntegrationTest {
    @Test fun largeGenerationSelectsOneDescriptorThenResolvesOnlyItsGraphForThePlanner() = runBlocking {
        fixture { f ->
            f.add((0 until 8_330).map { f.row("extra-$it", "parent", "extra-$it") })
            val selected = StoreDescriptorReaderForegroundSelections.forStore(f.store).select(f.request) as DescriptorReaderForegroundSelectionResult.Selected
            assertEquals(listOf(f.descriptor), selected.request.readerRequest.observations)
            val before = f.count()
            val result = DescriptorReaderForegroundCaller.forAndroidAuthority(f.authority()).plan(selected.request)
            assertTrue(result.toString(), result is DescriptorReaderForegroundCallerResult.Planned)
            assertEquals(1, f.opens)
            assertEquals(1, f.closes)
            assertEquals(2, f.queries)
            assertEquals(1, f.lookups)
            assertEquals(3, f.graphSize)
            assertEquals(before, f.count())
        }
    }

    @Test fun ambiguityMissingAndOldIndexAreFiniteWithoutAnExtraProviderRead() = runBlocking {
        for (expected in listOf(DescriptorObservationReferenceLookupResult.Ambiguous,
            DescriptorObservationReferenceLookupResult.Missing, DescriptorObservationReferenceLookupResult.Ineligible)) fixture { f ->
            when (expected) {
                DescriptorObservationReferenceLookupResult.Ambiguous -> f.add(listOf(f.row("collision", "discs", "GAME.BIN")))
                DescriptorObservationReferenceLookupResult.Missing -> f.store.assetTransaction { execSQL("DELETE FROM scan_observation WHERE documentId='member'") }
                else -> f.store.assetTransaction { execSQL("UPDATE scan_observation SET referenceKeyVersion='' WHERE documentId='member'") }
            }
            val before = f.count()
            val result = f.authority().bindForPlanner(f.request)
            assertEquals(DescriptorReaderStreamBindingResult.ReferenceRefused(expected), result.result)
            assertEquals(null, result.readerRequest)
            assertEquals(1, f.opens)
            assertEquals(1, f.closes)
            assertEquals(before, f.count())
        }
    }

    @Test fun changedRootTupleOrDescriptorAfterLookupDiscardsAnOtherwiseParsedResult() = runBlocking {
        for (sql in listOf(
            "UPDATE library_root SET grantUri='content://example/tree/changed',treeDocumentId='changed'",
            "UPDATE library_root SET androidProfile='different'",
            "UPDATE scan_observation SET lastModifiedMillis=2 WHERE documentId='descriptor'",
            "UPDATE scan_publication_receipt SET receiptRevision=2")) fixture { f ->
            f.afterLookup = { f.store.assetTransaction { execSQL(sql) } }
            val result = f.authority().bindForPlanner(f.request)
            assertEquals(sql, DescriptorReaderStreamBindingResult.DurableFenceChanged, result.result)
            assertEquals(null, result.readerRequest)
            assertEquals(1, f.opens)
            assertEquals(1, f.closes)
        }
    }

    @Test fun malformedSyntaxNeverInvokesLookupAndStillClosesTheSingleStream() = runBlocking {
        fixture("../escape.bin\n") { f ->
            val result = f.authority().bind(f.request) as DescriptorReaderStreamBindingResult.ReaderResult
            assertEquals(DescriptorRelationshipReadResult.ReferenceIneligible, result.result)
            assertEquals(0, f.lookups)
            assertEquals(1, f.opens)
            assertEquals(1, f.closes)
        }
    }

    @Test fun lookupTimeAndCancellationRemainInsideTheSingleBindingBudget() = runBlocking {
        fixture { f ->
            f.afterLookup = { f.clock = 30_000 }
            val result = f.authority().bindForPlanner(f.request)
            assertEquals(DescriptorReaderStreamBindingResult.DeadlineExceeded, result.result)
            assertEquals(null, result.readerRequest)
            assertEquals(1, f.closes)
        }
        fixture { f ->
            f.afterLookup = { throw CancellationException("foreground stopped") }
            val result = f.authority().bindForPlanner(f.request)
            assertEquals(DescriptorReaderStreamBindingResult.Cancelled, result.result)
            assertEquals(null, result.readerRequest)
            assertEquals(1, f.closes)
        }
    }

    @Test fun missingJournalRefusesBeforeOpeningProvider() = runBlocking {
        fixture { f ->
            f.store.assetTransaction { execSQL("DELETE FROM scan_descriptor_observation") }
            assertEquals(DescriptorReaderStreamBindingResult.DurableFenceChanged, f.authority().bind(f.request))
            assertEquals(0, f.opens)
            assertEquals(0, f.lookups)
        }
    }

    @Test fun firstReadRequiresNoInventedPlanProvenanceAndThenAdmitsItsActualScopedPlan() = runBlocking {
        fixture { f ->
            f.store.assetTransaction { execSQL("DELETE FROM root_reconciliation_provenance") }
            val request = f.request.copy(provenance = null)
            val page = StoreDescriptorObservationPages.forStore(f.store).page(DescriptorObservationPageRequest(f.receipt, null))
                as DescriptorObservationPageResult.Page
            assertEquals(listOf("descriptor"), page.documentIds)
            val selected = StoreDescriptorReaderForegroundSelections.forStore(f.store).select(request) as DescriptorReaderForegroundSelectionResult.Selected
            val plan = (DescriptorReaderForegroundCaller.forAndroidAuthority(f.authority()).plan(selected.request)
                as DescriptorReaderForegroundCallerResult.Planned).plan
            f.store.assetTransaction {
                usePrepared("SELECT (SELECT COUNT(*) FROM root_reconciliation_provenance)+(SELECT COUNT(*) FROM descriptor_reconciliation_provenance)") {
                    check(it.step()); assertEquals(0L, it.getLong(0))
                }
            }
            val provenance = (f.store.reconciliationProvenance().recordDescriptor(plan, null) as RootReconciliationProvenanceResult.Recorded).value
            val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, provenance.provenanceRevision) as UnclassifiedLocalGameIdentityResult.Candidate).value
            val layout = UnclassifiedContentLayout.layout(candidate, plan, provenance.provenanceRevision) as UnclassifiedContentLayoutResult.Layout
            val relation = plan.relationships.single()
            val set = RelationshipCompetitorSet(f.receipt, relation.descriptorDocumentId,
                RelationshipCompetitorAggregation.fingerprint(relation), true, emptyList())
            val atomic = AtomicReconciliationAdmissions(UnclassifiedCandidateAdmissions(f.store, f.store.snapshot().generation), f.store.reconciliationOutcomes())
            assertTrue(atomic.admit(plan, provenance, candidate, layout, MultiRelationshipEvidenceAssembly.assemble(plan, listOf(set))) is AtomicReconciliationAdmissionResult.Recorded)
            assertTrue(f.store.currentReconciliationOutcomes().read(candidate.gameId) is CurrentReconciliationOutcomeResult.Ready)
            assertEquals(1, f.opens)
        }
    }

    @Test fun scanOnlyAuthorityStillRefusesStaleReceiptAndJournalBeforeProviderOpen() = runBlocking {
        for (sql in listOf("UPDATE library_root SET availabilityRevision=2",
            "UPDATE scan_publication_receipt SET receiptRevision=2",
            "UPDATE scan_descriptor_observation SET evidenceDigest='changed'")) fixture { f ->
            f.store.assetTransaction { execSQL("DELETE FROM root_reconciliation_provenance"); execSQL(sql) }
            assertEquals(DescriptorReaderStreamBindingResult.DurableFenceChanged, f.authority().bind(f.request.copy(provenance = null)))
            assertEquals(0, f.opens)
        }
    }

    @Test fun suppliedScopedPlanRemainsAnExactAdditionalFence() = runBlocking {
        fixture { f ->
            val initial = f.authority().bindForPlanner(f.request.copy(provenance = null))
            val declaration = ((initial.result as DescriptorReaderStreamBindingResult.ReaderResult).result as DescriptorRelationshipReadResult.Parsed).declaration
            val read = requireNotNull(initial.readerRequest)
            val plan = (DescriptorRelationshipPlanner(f.receipt, read.observations).plan(listOf(declaration)) as DescriptorRelationshipPlanResult.Planned).plan
            val provenance = (f.store.reconciliationProvenance().recordDescriptor(plan, null) as RootReconciliationProvenanceResult.Recorded).value
            val request = f.request.copy(provenance = provenance)
            assertTrue((f.authority().bind(request) as DescriptorReaderStreamBindingResult.ReaderResult).result is DescriptorRelationshipReadResult.Parsed)
            val opens = f.opens
            assertEquals(DescriptorReaderStreamBindingResult.DurableFenceChanged,
                f.authority().bind(request.copy(provenance = provenance.copy(descriptorDocumentId = "different"))))
            assertEquals(opens, f.opens)
            f.afterLookup = {
                val changed = plan.copy(relationships = listOf(plan.relationships.single().copy(descriptorEvidenceHash = "new-bytes")))
                f.store.reconciliationProvenance().recordDescriptor(changed, provenance.provenanceRevision)
            }
            val result = f.authority().bindForPlanner(request)
            assertEquals(DescriptorReaderStreamBindingResult.DurableFenceChanged, result.result)
            assertEquals(null, result.readerRequest)
            assertEquals(opens + 1, f.opens)
        }
    }

    private class Fixture(val store: DurableStore, source: String) {
        val bytes = source.toByteArray()
        val generation = UUID.randomUUID()
        val receipt = ScanPublicationReceipt("root", generation, 1, 1)
        val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)
        val descriptor = row("descriptor", "parent", "set.m3u").copy(sizeBytes = bytes.size.toLong())
        val request = DescriptorReaderAndroidAuthorityRequest(receipt, provenance, "descriptor")
        var opens = 0
        var closes = 0
        var queries = 0
        var lookups = 0
        var graphSize = 0
        var clock = 0L
        var afterLookup: suspend () -> Unit = {}
        fun row(id: String, parent: String?, name: String, mime: String? = null) =
            ScanObservationRow(generation.toString(), id, parent, mime, name, 20, 1, 0)
        suspend fun count() = store.assetTransaction { usePrepared("SELECT COUNT(*) FROM scan_observation") { it.step(); it.getLong(0) } }
        suspend fun authority(): DescriptorReaderAndroidAuthority {
            val lookup = StoreDescriptorObservationReferenceLookup.forStore(store)
            return DescriptorReaderAndroidAuthority(
                StoreDescriptorReaderAndroidAuthoritySnapshots(store, store.snapshot().generation),
                object : DescriptorReaderAndroidDocumentCalls {
                    override fun hasPersistedRead(treeUri: Uri) = treeUri.toString() == "content://example/tree/parent"
                    override fun isChildDocument(rootDocumentUri: Uri, documentUri: Uri) = true
                    override fun currentDescriptor(documentUri: Uri, expected: ScanObservationRow, cancellation: CancellationSignal): ScanObservationRow {
                        queries++
                        return descriptor
                    }
                    override fun openDescriptor(documentUri: Uri, cancellation: CancellationSignal): InputStream {
                        opens++
                        return object : ByteArrayInputStream(bytes) {
                            override fun close() { closes++; super.close() }
                        }
                    }
                }, { "profile" }, DescriptorReaderStreamBinding { clock },
            ) { request ->
                lookups++
                lookup.resolve(request).also {
                    if (it is DescriptorObservationReferenceLookupResult.Graph) graphSize = it.observations.size
                    afterLookup()
                }
            }
        }
        suspend fun add(rows: List<ScanObservationRow>) = store.assetTransaction {
            usePrepared("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags,referenceNameKey,referenceKeyVersion) VALUES (?,?,?,?,?,?,?,?,?,?)") { statement ->
                for (row in rows) {
                    statement.bindText(1, row.generationId); statement.bindText(2, row.documentId)
                    if (row.parentDocumentId == null) statement.bindNull(3) else statement.bindText(3, row.parentDocumentId)
                    if (row.mimeType == null) statement.bindNull(4) else statement.bindText(4, row.mimeType)
                    statement.bindText(5, requireNotNull(row.displayName)); statement.bindLong(6, requireNotNull(row.sizeBytes))
                    statement.bindLong(7, 1); statement.bindLong(8, 0)
                    statement.bindText(9, requireNotNull(ReferenceNameKeys.key(row.displayName))); statement.bindText(10, ReferenceNameKeys.version)
                    statement.step(); statement.reset()
                }
            }
        }
    }

    private suspend fun fixture(source: String = "discs/game.bin\n", block: suspend (Fixture) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-bounded-reader-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            val f = Fixture(store, source)
            store.assetTransaction {
                execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://example/tree/parent','available',1,'profile','example','parent')")
                execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision) VALUES ('${f.generation}','root',1,'complete_staged',1,0)")
                execSQL("INSERT INTO scan_admission_checkpoint VALUES ('root','${f.generation}',1,1,1,0,'terminal','completed_frontier')")
                execSQL("INSERT INTO scan_publication_receipt VALUES ('root','${f.generation}',1,1)")
                execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root','${f.generation}',1,1,'plan',1)")
                execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('${f.generation}','available')")
                val digest = descriptorObservationEvidenceDigest("descriptor", "parent", null, "set.m3u", f.bytes.size.toLong(), 1, 0)
                execSQL("INSERT INTO scan_descriptor_observation VALUES ('${f.generation}','descriptor','$digest','Playlist')")
            }
            f.add(listOf(f.descriptor, f.row("discs", "parent", "discs", "vnd.android.document/directory"), f.row("member", "discs", "game.bin")))
            block(f)
        } finally { store.close(); deleteTestDatabase(context, name) }
    }
}
