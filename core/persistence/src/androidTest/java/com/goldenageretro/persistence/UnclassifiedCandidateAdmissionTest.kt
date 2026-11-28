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
class UnclassifiedCandidateAdmissionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000119")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)

    @Before fun setup() = runBlocking {
        name = "persistence-test-unclassified-admission-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name)
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('root', NULL, 'content://fixture/tree/root', 'available', 1, 'personal', 'fixture', 'root')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
            execSQL("INSERT INTO scan_admission_checkpoint(rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason) VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
        }
    }

    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun exactEvidenceCreatesAllRelationshipsAndExactRetryIsIdempotent() = runBlocking {
        val plan = plan(); val candidate = candidate(plan); val layout = layout(candidate, plan)
        val provenance = record(plan, candidate); val admission = UnclassifiedCandidateAdmissions(store, store.snapshot().generation)
        val competitors = competitors(plan)

        assertEquals(UnclassifiedCandidateAdmissionResult.Recorded, admission.admit(plan, provenance, candidate, layout, competitors))
        assertEquals(UnclassifiedCandidateAdmissionResult.AlreadyRecorded, admission.admit(plan, provenance, candidate, layout, competitors))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM game_identity") { check(it.step()); assertEquals(1L, it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM content_set") { check(it.step()); assertEquals(2L, it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM content_member") { check(it.step()); assertEquals(4L, it.getLong(0)) }
        }
    }

    @Test fun staleProvenanceRefusesWithoutContentMutation() = runBlocking {
        val plan = plan(); val candidate = candidate(plan); val layout = layout(candidate, plan)
        val stale = RootReconciliationProvenance("root", generation, 1, 1, candidate.planDigest, 2)
        val admission = UnclassifiedCandidateAdmissions(store, store.snapshot().generation)

        assertEquals(UnclassifiedCandidateAdmissionResult.ProvenanceChanged, admission.admit(plan, stale, candidate, layout, competitors(plan)))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM content_set") { check(it.step()); assertEquals(0L, it.getLong(0)) } }
    }

    @Test fun acceptedCompleteAssemblyAloneReachesTheAdmissionWriter() = runBlocking {
        val plan = plan(); val candidate = candidate(plan); val layout = layout(candidate, plan)
        val provenance = record(plan, candidate)
        val writer = CompleteAssemblyCandidateAdmission(UnclassifiedCandidateAdmissions(store, store.snapshot().generation))
        val rejected = MultiRelationshipEvidenceAssembly.assemble(plan, emptyList())
        val accepted = MultiRelationshipEvidenceAssembly.assemble(plan, competitors(plan))

        assertEquals(UnclassifiedCandidateAdmissionResult.EvidenceIneligible,
            writer.admit(plan, provenance, candidate, layout, rejected))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM game_identity") { check(it.step()); assertEquals(0L, it.getLong(0)) } }
        assertEquals(UnclassifiedCandidateAdmissionResult.Recorded,
            writer.admit(plan, provenance, candidate, layout, accepted))
    }

    @Test fun receiptChangeAfterAssemblyRefusesWithoutContentMutation() = runBlocking {
        val plan = plan(); val candidate = candidate(plan); val layout = layout(candidate, plan)
        val provenance = record(plan, candidate)
        val writer = CompleteAssemblyCandidateAdmission(UnclassifiedCandidateAdmissions(store, store.snapshot().generation))
        val accepted = MultiRelationshipEvidenceAssembly.assemble(plan, competitors(plan))
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root'") }

        assertEquals(UnclassifiedCandidateAdmissionResult.EvidenceIneligible,
            writer.admit(plan, provenance, candidate, layout, accepted))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM game_identity") { check(it.step()); assertEquals(0L, it.getLong(0)) } }
    }

    @Test fun provenanceChangeAfterAssemblyRefusesWithoutContentMutation() = runBlocking {
        val plan = plan(); val candidate = candidate(plan); val layout = layout(candidate, plan)
        val provenance = record(plan, candidate)
        val writer = CompleteAssemblyCandidateAdmission(UnclassifiedCandidateAdmissions(store, store.snapshot().generation))
        val accepted = MultiRelationshipEvidenceAssembly.assemble(plan, competitors(plan))
        store.reconciliationProvenance().record(receipt, "replaced-plan-digest", provenance.provenanceRevision)

        assertEquals(UnclassifiedCandidateAdmissionResult.ProvenanceChanged,
            writer.admit(plan, provenance, candidate, layout, accepted))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM game_identity") { check(it.step()); assertEquals(0L, it.getLong(0)) } }
    }

    @Test fun partialPriorCandidateIsConflictRatherThanIdempotentSuccess() = runBlocking {
        val plan = plan(); val candidate = candidate(plan); val layout = layout(candidate, plan)
        val provenance = record(plan, candidate); val admission = UnclassifiedCandidateAdmissions(store, store.snapshot().generation)
        assertEquals(UnclassifiedCandidateAdmissionResult.Recorded, admission.admit(plan, provenance, candidate, layout, competitors(plan)))
        store.assetTransaction { execSQL("DELETE FROM content_member WHERE ordinal = 1") }

        assertEquals(UnclassifiedCandidateAdmissionResult.Conflict, admission.admit(plan, provenance, candidate, layout, competitors(plan)))
    }

    @Test fun trackRowsAreRetainedOnRetryAndChildConstraintRollsBackTheWholeCandidate() = runBlocking {
        val plan = trackPlan(); val candidate = candidate(plan); val layout = layout(candidate, plan)
        val provenance = record(plan, candidate); val admission = UnclassifiedCandidateAdmissions(store, store.snapshot().generation)

        assertEquals(UnclassifiedCandidateAdmissionResult.Recorded, admission.admit(plan, provenance, candidate, layout, competitors(plan)))
        assertEquals(UnclassifiedCandidateAdmissionResult.AlreadyRecorded, admission.admit(plan, provenance, candidate, layout, competitors(plan)))
        store.assetTransaction {
            usePrepared("SELECT relationshipVersion FROM content_set WHERE gameId=?") { it.bindText(1, candidate.gameId.toString()); check(it.step()); assertEquals(2L, it.getLong(0)) }
            usePrepared("SELECT memberOrdinal, trackNumber, mode, indexFrames, evidenceHash FROM content_track ORDER BY ordinal") {
                check(it.step()); assertEquals(1L, it.getLong(0)); assertEquals(1L, it.getLong(1)); assertEquals("MODE1/2352", it.getText(2)); assertEquals(0L, it.getLong(3)); assertEquals("track-one-hash", it.getText(4))
                check(it.step()); assertEquals(1L, it.getLong(0)); assertEquals(2L, it.getLong(1)); assertEquals("AUDIO", it.getText(2)); assertEquals(150L, it.getLong(3)); assertEquals("track-two-hash", it.getText(4))
            }
        }

        val changed = trackPlan("changed-cue-hash")
        val changedCandidate = (UnclassifiedLocalGameIdentity.candidate(changed, 2) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val changedLayout = UnclassifiedContentLayout.layout(changedCandidate, changed, 2) as UnclassifiedContentLayoutResult.Layout
        val changedProvenance = (store.reconciliationProvenance().record(receipt, changedCandidate.planDigest, provenance.provenanceRevision)
            as RootReconciliationProvenanceResult.Recorded).value
        store.assetTransaction { execSQL("CREATE TRIGGER reject_track_insert BEFORE INSERT ON content_track BEGIN SELECT RAISE(ABORT, 'fixture'); END") }
        assertEquals(UnclassifiedCandidateAdmissionResult.ConstraintRefused,
            admission.admit(changed, changedProvenance, changedCandidate, changedLayout, competitors(changed)))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM game_identity WHERE gameId=?") { it.bindText(1, changedCandidate.gameId.toString()); check(it.step()); assertEquals(0L, it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM content_set WHERE gameId=?") { it.bindText(1, changedCandidate.gameId.toString()); check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun currentCompetitorProofAdmitsAndChangedProofRefusesWithoutRows() = runBlocking {
        val plan = plan(); val candidate = candidate(plan); val layout = layout(candidate, plan)
        val provenance = record(plan, candidate)
        val admission = CompleteAssemblyCandidateAdmission(UnclassifiedCandidateAdmissions(store, store.snapshot().generation))
        val competitorReceipt = ScanPublicationReceipt("parent", UUID.fromString("00000000-0000-0000-0000-000000000120"), 2, 1)
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('parent', NULL, 'content://fixture/tree/parent', 'available', 2, 'personal', 'fixture', 'parent')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('${competitorReceipt.generationId}', 'parent', 2, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('parent', '${competitorReceipt.generationId}', 2, 1)")
        }
        val proof = (store.rootScopeRelations().record("parent", "root", RootScopeRelation.FirstContainsSecond, RootScopeProofKind.ProviderValidated, null) as RootScopeRelationResult.Recorded).proof
        val current = RootScopeCurrentProof(proof, 2, 1)
        val withCompetitor = plan.relationships.map { relationship ->
            val competitor = if (relationship.descriptorDocumentId == "cue") RelationshipCompetitor(competitorReceipt, "cue", RelationshipCompetitorAggregation.fingerprint(relationship), current) else null
            RelationshipCompetitorSet(receipt, relationship.descriptorDocumentId, RelationshipCompetitorAggregation.fingerprint(relationship), true, listOfNotNull(competitor))
        }

        assertEquals(UnclassifiedCandidateAdmissionResult.Recorded,
            admission.admit(plan, provenance, candidate, layout, MultiRelationshipEvidenceAssembly.assemble(plan, withCompetitor)))
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=3 WHERE rootId='parent'") }
        val changedPlan = plan.copy(relationships = plan.relationships.map { relationship ->
            if (relationship.descriptorDocumentId == "cue") relationship.copy(descriptorEvidenceHash = "changed-cue-hash") else relationship
        })
        val changedCandidate = candidate(changedPlan)
        val changedLayout = layout(changedCandidate, changedPlan)
        val changedProvenance = (store.reconciliationProvenance().record(receipt, changedCandidate.planDigest, 1) as RootReconciliationProvenanceResult.Recorded).value
        val staleCompetitor = changedPlan.relationships.map { relationship ->
            val competitor = if (relationship.descriptorDocumentId == "cue") RelationshipCompetitor(competitorReceipt, "cue", RelationshipCompetitorAggregation.fingerprint(relationship), current) else null
            RelationshipCompetitorSet(receipt, relationship.descriptorDocumentId, RelationshipCompetitorAggregation.fingerprint(relationship), true, listOfNotNull(competitor))
        }
        assertEquals(UnclassifiedCandidateAdmissionResult.OwnershipIneligible,
            admission.admit(changedPlan, changedProvenance, changedCandidate, changedLayout,
                MultiRelationshipEvidenceAssembly.assemble(changedPlan, staleCompetitor)))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM game_identity") { check(it.step()); assertEquals(1L, it.getLong(0)) } }
    }

    private suspend fun record(plan: DescriptorRelationshipPlan, candidate: UnclassifiedLocalGameCandidate): RootReconciliationProvenance {
        val result = store.reconciliationProvenance().record(receipt, candidate.planDigest, null)
        return (result as RootReconciliationProvenanceResult.Recorded).value
    }

    private fun candidate(plan: DescriptorRelationshipPlan) =
        (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
    private fun layout(candidate: UnclassifiedLocalGameCandidate, plan: DescriptorRelationshipPlan) =
        (UnclassifiedContentLayout.layout(candidate, plan, 1) as UnclassifiedContentLayoutResult.Layout)
    private fun competitors(plan: DescriptorRelationshipPlan) = plan.relationships.map { relationship ->
        RelationshipCompetitorSet(receipt, relationship.descriptorDocumentId, RelationshipCompetitorAggregation.fingerprint(relationship), true, emptyList())
    }
    private fun plan() = DescriptorRelationshipPlan(receipt, listOf(
        PlannedDescriptorRelationship("cue", "cue-hash", "track", listOf(PlannedDescriptorMember(0, "track", "tracks/one.bin", "track-hash"))),
        PlannedDescriptorRelationship("playlist", "playlist-hash", "disc", listOf(PlannedDescriptorMember(0, "disc", "disc.chd", "disc-hash"))),
    ))

    private fun trackPlan(cueHash: String = "cue-hash") = DescriptorRelationshipPlan(receipt, listOf(
        PlannedDescriptorRelationship("cue", cueHash, "track", listOf(
            PlannedDescriptorMember(0, "track", "tracks/one.bin", "track-hash"),
        ), listOf(
            PlannedDescriptorTrack(0, 0, 1, "MODE1/2352", 0, "track-one-hash"),
            PlannedDescriptorTrack(1, 0, 2, "AUDIO", 150, "track-two-hash"),
        )),
    ))
}
