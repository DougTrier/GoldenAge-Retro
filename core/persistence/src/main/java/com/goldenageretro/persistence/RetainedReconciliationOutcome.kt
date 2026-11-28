/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

internal enum class RetainedReconciliationOutcomeKind { Recorded, AlreadyRecorded, Conflict }

/** Immutable non-projection record for one complete candidate-wide reconciliation result. */
internal data class RetainedReconciliationOutcome(
    val kind: RetainedReconciliationOutcomeKind,
    val receipt: ScanPublicationReceipt,
    val provenance: RootReconciliationProvenance,
    val candidate: UnclassifiedLocalGameCandidate,
    val competitorSets: List<RelationshipCompetitorSet>,
)

internal sealed interface RetainedReconciliationOutcomeResult {
    data class Retained(val value: RetainedReconciliationOutcome) : RetainedReconciliationOutcomeResult
    data object EvidenceIneligible : RetainedReconciliationOutcomeResult
}

/** Validates a reviewable finite outcome without persisting or projecting it. */
internal object RetainedReconciliationOutcomes {
    fun retain(
        kind: RetainedReconciliationOutcomeKind,
        plan: DescriptorRelationshipPlan,
        provenance: RootReconciliationProvenance,
        candidate: UnclassifiedLocalGameCandidate,
        assembly: MultiRelationshipEvidenceAssemblyResult,
    ): RetainedReconciliationOutcomeResult {
        val accepted = assembly as? MultiRelationshipEvidenceAssemblyResult.Accepted
            ?: return RetainedReconciliationOutcomeResult.EvidenceIneligible
        if (plan.receipt != provenance.receipt() || candidate.planDigest != provenance.planDigest ||
            UnclassifiedLocalGameIdentity.candidate(plan, provenance.provenanceRevision) !=
            UnclassifiedLocalGameIdentityResult.Candidate(candidate) ||
            MultiRelationshipEvidenceAssembly.assemble(plan, accepted.competitorSets) != accepted) {
            return RetainedReconciliationOutcomeResult.EvidenceIneligible
        }
        return RetainedReconciliationOutcomeResult.Retained(
            RetainedReconciliationOutcome(kind, plan.receipt, provenance, candidate, accepted.competitorSets),
        )
    }

    private fun RootReconciliationProvenance.receipt() = ScanPublicationReceipt(
        rootId,
        generationId,
        rootAvailabilityRevision,
        receiptRevision,
    )
}
