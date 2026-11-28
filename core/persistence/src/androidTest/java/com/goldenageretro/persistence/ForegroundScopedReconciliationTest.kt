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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ForegroundScopedReconciliationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000201")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)

    @Before fun setup() = runBlocking {
        name = "persistence-test-foreground-reconciliation-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name)
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('root', NULL, 'content://fixture/tree/root', 'available', 1, 'personal', 'fixture', 'root')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
            execSQL("INSERT INTO scan_admission_checkpoint(rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason) VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
            execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$generation', 'cue', NULL, NULL, NULL, NULL, NULL, NULL)")
        }
    }

    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun directExactDescriptorCreatesTheCandidateOutcomePair() = runBlocking {
        val fixture = fixture()
        val result = ForegroundScopedReconciliation.forStore(store).reconcile(fixture.request)
        assertTrue(result is ForegroundScopedReconciliationResult.Admission)
        assertTrue((result as ForegroundScopedReconciliationResult.Admission).value is AtomicReconciliationAdmissionResult.Recorded)
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM game_identity WHERE gameId=?") { it.bindText(1, fixture.candidate.gameId.toString()); check(it.step()); assertEquals(1L, it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM reconciliation_outcome WHERE candidateGameId=?") { it.bindText(1, fixture.candidate.gameId.toString()); check(it.step()); assertEquals(1L, it.getLong(0)) }
        }
    }

    @Test fun staleDiscoveryIsFiniteAndCannotCreateTheCandidate() = runBlocking {
        val fixture = fixture()
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root'") }
        assertEquals(ForegroundScopedReconciliationResult.Discovery(CurrentDocumentCompetitorsResult.EvidenceIneligible),
            ForegroundScopedReconciliation.forStore(store).reconcile(fixture.request))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM game_identity") { check(it.step()); assertEquals(0L, it.getLong(0)) } }
    }

    @Test fun multiDescriptorPlanAndClosedOwnerRefuseBeforeDiscovery() = runBlocking {
        val fixture = fixture()
        val multi = fixture.request.copy(candidate = fixture.input.copy(plan = fixture.input.plan.copy(relationships = fixture.input.plan.relationships +
            PlannedDescriptorRelationship("second", "second-hash", "track", listOf(PlannedDescriptorMember(0, "track", "two.bin", "two-hash"))))))
        assertEquals(ForegroundScopedReconciliationResult.EvidenceIneligible,
            ForegroundScopedReconciliation.forStore(store).reconcile(multi))
        val closed = ForegroundScopedReconciliation.forStore(store); closed.close()
        assertEquals(ForegroundScopedReconciliationResult.Closed, closed.reconcile(fixture.request))
    }

    @Test fun ownerIsOneShotAfterACompletedAttempt() = runBlocking {
        val fixture = fixture(); val owner = ForegroundScopedReconciliation.forStore(store)
        assertTrue(owner.reconcile(fixture.request) is ForegroundScopedReconciliationResult.Admission)
        assertEquals(ForegroundScopedReconciliationResult.Closed, owner.reconcile(fixture.request))
    }

    @Test fun inFlightDiscoveryRejectsASecondForegroundEventAsBusy() = runBlocking {
        val fixture = fixture(); val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val ownerGeneration = store.snapshot().generation
        val owner = ForegroundScopedReconciliation(CurrentDocumentCompetitorSource { _, _ ->
            started.complete(Unit); release.await(); CurrentDocumentCompetitorsResult.EvidenceIneligible
        }, AtomicReconciliationAdmissions(UnclassifiedCandidateAdmissions(store, ownerGeneration), ReconciliationOutcomes(store, ownerGeneration)))
        val first = async { owner.reconcile(fixture.request) }
        started.await()
        assertEquals(ForegroundScopedReconciliationResult.Busy, owner.reconcile(fixture.request))
        release.complete(Unit)
        assertEquals(ForegroundScopedReconciliationResult.Discovery(CurrentDocumentCompetitorsResult.EvidenceIneligible), first.await())
    }

    @Test fun cancelledDiscoveryCannotReachAdmission() = runBlocking {
        val fixture = fixture(); val ownerGeneration = store.snapshot().generation
        val owner = ForegroundScopedReconciliation(CurrentDocumentCompetitorSource { _, _ -> throw CancellationException() },
            AtomicReconciliationAdmissions(UnclassifiedCandidateAdmissions(store, ownerGeneration), ReconciliationOutcomes(store, ownerGeneration)))
        assertEquals(ForegroundScopedReconciliationResult.Cancelled, owner.reconcile(fixture.request))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM game_identity") { check(it.step()); assertEquals(0L, it.getLong(0)) } }
    }

    @Test fun insufficientSpaceRefusesBeforeTheForegroundCandidateWrite() = runBlocking {
        val fixture = fixture()
        store.assetTransaction { repeat(1024) { index ->
            val id = UUID(0, (8000 + index).toLong())
            execSQL("INSERT INTO game_identity VALUES ('$id', 'local_unclassified', NULL, 1, 0)")
            execSQL("INSERT INTO reconciliation_outcome(candidateGameId,rootId,generationId,rootAvailabilityRevision,receiptRevision,provenanceRevision,planDigest,assemblyFingerprint,outcomeKind,outcomeRevision) VALUES ('$id', 'root', '$generation', 1, 1, 1, 'plan', '${"0".repeat(64)}', 'Recorded', 1)")
        } }
        val owner = store.snapshot().generation
        val foreground = ForegroundScopedReconciliation(CurrentDocumentCompetitorQueries(store, owner),
            AtomicReconciliationAdmissions(UnclassifiedCandidateAdmissions(store, owner),
                ReconciliationOutcomes(store, owner, ReconciliationGrowthBudget({ false }))))
        assertEquals(ForegroundScopedReconciliationResult.Admission(AtomicReconciliationAdmissionResult.CapacityRefused), foreground.reconcile(fixture.request))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM game_identity WHERE gameId=?") { it.bindText(1, fixture.candidate.gameId.toString()); check(it.step()); assertEquals(0L, it.getLong(0)) } }
    }

    @Test fun outcomeInsertFailureRollsBackForegroundCandidateEvidence() = runBlocking {
        val fixture = fixture(); store.assetTransaction { execSQL("CREATE TRIGGER reject_outcome BEFORE INSERT ON reconciliation_outcome BEGIN SELECT RAISE(ABORT, 'fixture'); END") }
        assertEquals(ForegroundScopedReconciliationResult.Admission(AtomicReconciliationAdmissionResult.ConstraintRefused), ForegroundScopedReconciliation.forStore(store).reconcile(fixture.request))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM game_identity WHERE gameId=?") { it.bindText(1, fixture.candidate.gameId.toString()); check(it.step()); assertEquals(0L, it.getLong(0)) } }
    }

    @Test fun currentContainingRootProofLetsTheNestedCandidateBeAdmitted() = runBlocking {
        val fixture = fixture(); val competitorReceipt = ScanPublicationReceipt("parent", UUID.fromString("00000000-0000-0000-0000-000000000202"), 2, 1)
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('parent', NULL, 'content://fixture/tree/parent', 'available', 2, 'personal', 'fixture', 'parent')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('${competitorReceipt.generationId}', 'parent', 2, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('parent', '${competitorReceipt.generationId}', 2, 1)")
            execSQL("INSERT INTO scan_admission_checkpoint(rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason) VALUES ('parent', '${competitorReceipt.generationId}', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
            execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('${competitorReceipt.generationId}', 'cue', NULL, NULL, NULL, NULL, NULL, NULL)")
        }
        val competitorPlan = fixture.input.plan.copy(receipt = competitorReceipt)
        val competitorCandidate = (UnclassifiedLocalGameIdentity.candidate(competitorPlan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val competitorProvenance = (store.reconciliationProvenance().record(competitorReceipt, competitorCandidate.planDigest, null) as RootReconciliationProvenanceResult.Recorded).value
        val proof = (store.rootScopeRelations().record("parent", "root", RootScopeRelation.FirstContainsSecond, RootScopeProofKind.ProviderValidated, null) as RootScopeRelationResult.Recorded).proof
        val request = fixture.request.copy(inputs = listOf(fixture.input, CompetitorPlanInput(competitorReceipt, competitorProvenance, competitorCandidate, competitorPlan)),
            proofs = listOf(CompetitorScopeProofInput(competitorReceipt, RootScopeCurrentProof(proof, 2, 1))))
        assertTrue(ForegroundScopedReconciliation.forStore(store).reconcile(request) is ForegroundScopedReconciliationResult.Admission)
    }

    @Test fun proofSelectingTheCompetitorRefusesBeforeAtomicAdmission() = runBlocking {
        val fixture = fixture(); val competitorReceipt = ScanPublicationReceipt("parent", UUID.fromString("00000000-0000-0000-0000-000000000203"), 2, 1)
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('parent', NULL, 'content://fixture/tree/parent', 'available', 2, 'personal', 'fixture', 'parent')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('${competitorReceipt.generationId}', 'parent', 2, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('parent', '${competitorReceipt.generationId}', 2, 1)")
            execSQL("INSERT INTO scan_admission_checkpoint(rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason) VALUES ('parent', '${competitorReceipt.generationId}', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
            execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('${competitorReceipt.generationId}', 'cue', NULL, NULL, NULL, NULL, NULL, NULL)")
        }
        val plan = fixture.input.plan.copy(receipt = competitorReceipt); val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val provenance = (store.reconciliationProvenance().record(competitorReceipt, candidate.planDigest, null) as RootReconciliationProvenanceResult.Recorded).value
        val proof = (store.rootScopeRelations().record("parent", "root", RootScopeRelation.SecondContainsFirst, RootScopeProofKind.ProviderValidated, null) as RootScopeRelationResult.Recorded).proof
        val request = fixture.request.copy(inputs = listOf(fixture.input, CompetitorPlanInput(competitorReceipt, provenance, candidate, plan)), proofs = listOf(CompetitorScopeProofInput(competitorReceipt, RootScopeCurrentProof(proof, 2, 1))))
        assertEquals(ForegroundScopedReconciliationResult.Assembly(MultiRelationshipEvidenceAssemblyResult.OwnershipIneligible), ForegroundScopedReconciliation.forStore(store).reconcile(request))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM game_identity") { check(it.step()); assertEquals(0L, it.getLong(0)) } }
    }

    private suspend fun fixture(): Fixture {
        val plan = DescriptorRelationshipPlan(receipt, listOf(PlannedDescriptorRelationship("cue", "cue-hash", "track", listOf(
            PlannedDescriptorMember(0, "track", "track.bin", "track-hash"),
        ))))
        val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val layout = UnclassifiedContentLayout.layout(candidate, plan, 1) as UnclassifiedContentLayoutResult.Layout
        val provenance = (store.reconciliationProvenance().record(receipt, candidate.planDigest, null) as RootReconciliationProvenanceResult.Recorded).value
        val input = CompetitorPlanInput(receipt, provenance, candidate, plan)
        return Fixture(candidate, input, ForegroundScopedReconciliationRequest(input, layout, listOf(input), emptyList()))
    }

    private data class Fixture(
        val candidate: UnclassifiedLocalGameCandidate,
        val input: CompetitorPlanInput,
        val request: ForegroundScopedReconciliationRequest,
    )
}
