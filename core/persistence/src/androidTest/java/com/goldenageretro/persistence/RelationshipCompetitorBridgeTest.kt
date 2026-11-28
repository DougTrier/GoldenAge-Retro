/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RelationshipCompetitorBridgeTest {
    @Test fun selectedCandidateProofBuildsAnAggregationSet() {
        val candidate = input("child", "00000000-0000-0000-0000-000000000131", 4)
        val competitor = input("parent", "00000000-0000-0000-0000-000000000132", 5)
        val discovery = CurrentDocumentCompetitors(candidate.receipt, "cue", listOf(competitor.receipt, candidate.receipt))
        val built = RelationshipCompetitorBridge.bridge(
            discovery,
            bound(discovery, candidate, competitor),
            listOf(CompetitorScopeProofInput(competitor.receipt, proof(RootScopeRelation.SecondContainsFirst))),
        ) as RelationshipCompetitorBridgeResult.Built

        assertEquals(
            RelationshipCompetitorAggregationResult.Accepted(mapOf("cue" to "child")),
            RelationshipCompetitorAggregation.aggregate(candidate.plan, listOf(built.set)),
        )
    }

    @Test fun missingStaleSelectedCompetitorAndCapacityEvidenceRefuse() {
        val candidate = input("child", "00000000-0000-0000-0000-000000000131", 4)
        val competitor = input("parent", "00000000-0000-0000-0000-000000000132", 5)
        val discovery = CurrentDocumentCompetitors(candidate.receipt, "cue", listOf(candidate.receipt, competitor.receipt))
        val binding = bound(discovery, candidate, competitor)
        val selectedCompetitor = RelationshipCompetitorBridge.bridge(
            discovery,
            binding,
            listOf(CompetitorScopeProofInput(competitor.receipt, proof(RootScopeRelation.FirstContainsSecond))),
        ) as RelationshipCompetitorBridgeResult.Built
        val stale = RelationshipCompetitorBridge.bridge(
            discovery,
            binding,
            listOf(CompetitorScopeProofInput(competitor.receipt, proof(RootScopeRelation.SecondContainsFirst, 6))),
        ) as RelationshipCompetitorBridgeResult.Built
        val overflow = CurrentDocumentCompetitors(candidate.receipt, "cue", List(18) { index ->
            candidate.receipt.copy(rootId = "root-$index")
        })

        assertEquals(RelationshipCompetitorBridgeResult.EvidenceIneligible,
            RelationshipCompetitorBridge.bridge(discovery, binding, emptyList()))
        assertEquals(RelationshipCompetitorAggregationResult.OwnershipIneligible,
            RelationshipCompetitorAggregation.aggregate(candidate.plan, listOf(selectedCompetitor.set)))
        assertEquals(RelationshipCompetitorAggregationResult.OwnershipIneligible,
            RelationshipCompetitorAggregation.aggregate(candidate.plan, listOf(stale.set)))
        assertEquals(RelationshipCompetitorBridgeResult.CapacityRefused,
            RelationshipCompetitorBridge.bridge(overflow, binding, emptyList()))
    }

    @Test fun forgedBoundTrackDifferenceCannotPassTheBridgeWithAnEqualLegacyFingerprint() {
        val candidate = input("child", "00000000-0000-0000-0000-000000000131", 4)
        val competitor = input("parent", "00000000-0000-0000-0000-000000000132", 5)
        val discovery = CurrentDocumentCompetitors(candidate.receipt, "cue", listOf(candidate.receipt, competitor.receipt))
        val changed = competitor.plan.relationships.single().copy(tracks = listOf(PlannedDescriptorTrack(0, 0, 1, "AUDIO", 150, "different-track")))
        assertEquals(RelationshipCompetitorAggregation.fingerprint(candidate.plan.relationships.single()), RelationshipCompetitorAggregation.fingerprint(changed))
        val binding = CompetitorPlanBindingResult.Bound(listOf(BoundCompetitorPlan(candidate.receipt, candidate.plan.relationships.single()), BoundCompetitorPlan(competitor.receipt, changed)))
        assertEquals(RelationshipCompetitorBridgeResult.EvidenceIneligible, RelationshipCompetitorBridge.bridge(discovery, binding,
            listOf(CompetitorScopeProofInput(competitor.receipt, proof(RootScopeRelation.SecondContainsFirst)))))
    }

    private fun bound(
        discovery: CurrentDocumentCompetitors,
        candidate: CompetitorPlanInput,
        competitor: CompetitorPlanInput,
    ) = CompetitorPlanBinding.bind(discovery, listOf(candidate, competitor)) as CompetitorPlanBindingResult.Bound

    private fun input(rootId: String, id: String, availabilityRevision: Long): CompetitorPlanInput {
        val receipt = ScanPublicationReceipt(rootId, UUID.fromString(id), availabilityRevision, 1)
        val plan = DescriptorRelationshipPlan(receipt, listOf(PlannedDescriptorRelationship(
            "cue", "cue-hash", "track", listOf(PlannedDescriptorMember(0, "track", "tracks/one.bin", "track-hash")),
        )))
        val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val provenance = RootReconciliationProvenance(rootId, receipt.generationId, availabilityRevision, 1, candidate.planDigest, 1)
        return CompetitorPlanInput(receipt, provenance, candidate, plan)
    }

    private fun proof(relation: RootScopeRelation, parentRevision: Long = 5) = RootScopeCurrentProof(
        RootScopeProof("child", "parent", relation, RootScopeProofKind.ProviderValidated, 1),
        4,
        parentRevision,
    )
}
