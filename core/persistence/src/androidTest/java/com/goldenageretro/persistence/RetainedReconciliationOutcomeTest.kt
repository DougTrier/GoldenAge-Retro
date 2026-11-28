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
class RetainedReconciliationOutcomeTest {
    @Test fun exactRecordedRetryAndConflictRetainCompleteEvidence() {
        val plan = plan(); val candidate = candidate(plan); val provenance = provenance(plan, candidate)
        val assembly = MultiRelationshipEvidenceAssembly.assemble(plan, sets(plan))
        val recorded = RetainedReconciliationOutcomes.retain(RetainedReconciliationOutcomeKind.Recorded, plan, provenance, candidate, assembly)
        val retry = RetainedReconciliationOutcomes.retain(RetainedReconciliationOutcomeKind.AlreadyRecorded, plan, provenance, candidate, assembly)
        val conflict = RetainedReconciliationOutcomes.retain(RetainedReconciliationOutcomeKind.Conflict, plan, provenance, candidate, assembly)

        assertEquals(RetainedReconciliationOutcomeKind.Recorded, (recorded as RetainedReconciliationOutcomeResult.Retained).value.kind)
        assertEquals(RetainedReconciliationOutcomeKind.AlreadyRecorded, (retry as RetainedReconciliationOutcomeResult.Retained).value.kind)
        assertEquals(RetainedReconciliationOutcomeKind.Conflict, (conflict as RetainedReconciliationOutcomeResult.Retained).value.kind)
    }

    @Test fun changedCandidateOrIncompleteAssemblyIsNotRetained() {
        val plan = plan(); val candidate = candidate(plan); val provenance = provenance(plan, candidate)
        val changedPlan = plan.copy(relationships = listOf(plan.relationships.single().copy(descriptorEvidenceHash = "changed")))

        assertEquals(RetainedReconciliationOutcomeResult.EvidenceIneligible,
            RetainedReconciliationOutcomes.retain(RetainedReconciliationOutcomeKind.Recorded, changedPlan, provenance, candidate,
                MultiRelationshipEvidenceAssembly.assemble(changedPlan, sets(changedPlan))))
        assertEquals(RetainedReconciliationOutcomeResult.EvidenceIneligible,
            RetainedReconciliationOutcomes.retain(RetainedReconciliationOutcomeKind.Recorded, plan, provenance, candidate,
                MultiRelationshipEvidenceAssembly.assemble(plan, emptyList())))
    }

    private fun plan() = DescriptorRelationshipPlan(
        ScanPublicationReceipt("root", UUID.fromString("00000000-0000-0000-0000-000000000151"), 1, 1),
        listOf(PlannedDescriptorRelationship("cue", "cue-hash", "track", listOf(PlannedDescriptorMember(0, "track", "track.bin", "track-hash")))),
    )
    private fun candidate(plan: DescriptorRelationshipPlan) =
        (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
    private fun provenance(plan: DescriptorRelationshipPlan, candidate: UnclassifiedLocalGameCandidate) =
        RootReconciliationProvenance(plan.receipt.rootId, plan.receipt.generationId, 1, 1, candidate.planDigest, 1)
    private fun sets(plan: DescriptorRelationshipPlan) = plan.relationships.map { relationship ->
        RelationshipCompetitorSet(plan.receipt, relationship.descriptorDocumentId,
            RelationshipCompetitorAggregation.fingerprint(relationship), true, emptyList())
    }
}
