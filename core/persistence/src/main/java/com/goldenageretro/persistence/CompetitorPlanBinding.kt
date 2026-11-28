/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

internal data class CompetitorPlanInput(
    val receipt: ScanPublicationReceipt,
    val provenance: RootReconciliationProvenance,
    val candidate: UnclassifiedLocalGameCandidate,
    val plan: DescriptorRelationshipPlan,
)
internal data class BoundCompetitorPlan(val receipt: ScanPublicationReceipt, val relationship: PlannedDescriptorRelationship)
internal sealed interface CompetitorPlanBindingResult {
    data class Bound(val plans: List<BoundCompetitorPlan>) : CompetitorPlanBindingResult
    data object EvidenceIneligible : CompetitorPlanBindingResult
}

/** Purely binds one current document discovery result to exact immutable relationship plans. */
internal object CompetitorPlanBinding {
    fun bind(discovery: CurrentDocumentCompetitors, inputs: List<CompetitorPlanInput>): CompetitorPlanBindingResult {
        if (inputs.size != discovery.receipts.size ||
            discovery.receipts.associateBy { it.rootId }.size != discovery.receipts.size ||
            inputs.associateBy { it.receipt.rootId }.size != inputs.size ||
            inputs.map { it.receipt }.toSet() != discovery.receipts.toSet()) return CompetitorPlanBindingResult.EvidenceIneligible
        val candidate = inputs.singleOrNull { it.receipt == discovery.candidateReceipt } ?: return CompetitorPlanBindingResult.EvidenceIneligible
        val expected = relationship(candidate, discovery.documentId) ?: return CompetitorPlanBindingResult.EvidenceIneligible
        val fingerprint = RelationshipCompetitorAggregation.fingerprint(expected)
        val bound = inputs.sortedBy { it.receipt.rootId }.map { input ->
            if (!valid(input) || input.plan.receipt != input.receipt) return CompetitorPlanBindingResult.EvidenceIneligible
            val relationship = relationship(input, discovery.documentId) ?: return CompetitorPlanBindingResult.EvidenceIneligible
            // The preserved v1 fingerprint predates track evidence; compare the complete immutable value too.
            if (relationship != expected || RelationshipCompetitorAggregation.fingerprint(relationship) != fingerprint) return CompetitorPlanBindingResult.EvidenceIneligible
            BoundCompetitorPlan(input.receipt, relationship)
        }
        return CompetitorPlanBindingResult.Bound(bound)
    }

    private fun valid(input: CompetitorPlanInput): Boolean {
        val provenance = input.provenance
        if (!provenance.matchesPlanScope(input.plan) || provenance.rootId != input.receipt.rootId || provenance.generationId != input.receipt.generationId ||
            provenance.rootAvailabilityRevision != input.receipt.rootAvailabilityRevision || provenance.receiptRevision != input.receipt.receiptRevision) return false
        val candidate = UnclassifiedLocalGameIdentity.candidate(input.plan, provenance.provenanceRevision)
        return candidate is UnclassifiedLocalGameIdentityResult.Candidate &&
            candidate.value == input.candidate && input.candidate.planDigest == provenance.planDigest
    }

    private fun relationship(input: CompetitorPlanInput, descriptorDocumentId: String) = relationship(input.plan, descriptorDocumentId)
    private fun relationship(plan: DescriptorRelationshipPlan, descriptorDocumentId: String) = plan.relationships.singleOrNull { it.descriptorDocumentId == descriptorDocumentId }
}
