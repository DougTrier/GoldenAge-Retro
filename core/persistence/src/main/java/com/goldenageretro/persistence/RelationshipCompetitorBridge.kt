/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Exact current proof supplied for one non-candidate receipt in a discovered descriptor group. */
internal data class CompetitorScopeProofInput(
    val receipt: ScanPublicationReceipt,
    val proof: RootScopeCurrentProof,
)

internal sealed interface RelationshipCompetitorBridgeResult {
    data class Built(val set: RelationshipCompetitorSet) : RelationshipCompetitorBridgeResult
    data object EvidenceIneligible : RelationshipCompetitorBridgeResult
    data object CapacityRefused : RelationshipCompetitorBridgeResult
}

/**
 * Purely joins complete same-document discovery, bound relationship plans and caller-supplied proofs.
 * It neither reads current state nor decides a root owner; [RelationshipCompetitorAggregation] does that.
 */
internal object RelationshipCompetitorBridge {
    fun bridge(
        discovery: CurrentDocumentCompetitors,
        binding: CompetitorPlanBindingResult,
        proofs: List<CompetitorScopeProofInput>,
    ): RelationshipCompetitorBridgeResult {
        val plans = (binding as? CompetitorPlanBindingResult.Bound)?.plans
            ?: return RelationshipCompetitorBridgeResult.EvidenceIneligible
        if (discovery.receipts.size > RelationshipCompetitorAggregation.MAX_COMPETITORS_PER_RELATIONSHIP + 1 ||
            plans.size > RelationshipCompetitorAggregation.MAX_COMPETITORS_PER_RELATIONSHIP + 1) {
            return RelationshipCompetitorBridgeResult.CapacityRefused
        }
        if (plans.size != discovery.receipts.size ||
            plans.map { it.receipt }.toSet() != discovery.receipts.toSet() ||
            discovery.receipts.associateBy { it.rootId }.size != discovery.receipts.size) {
            return RelationshipCompetitorBridgeResult.EvidenceIneligible
        }
        val candidate = plans.singleOrNull { it.receipt == discovery.candidateReceipt }
            ?: return RelationshipCompetitorBridgeResult.EvidenceIneligible
        if (candidate.relationship.descriptorDocumentId != discovery.documentId) {
            return RelationshipCompetitorBridgeResult.EvidenceIneligible
        }
        val competitors = plans.filterNot { it.receipt == candidate.receipt }
        if (proofs.size != competitors.size || proofs.associateBy { it.receipt.rootId }.size != proofs.size ||
            proofs.map { it.receipt }.toSet() != competitors.map { it.receipt }.toSet()) {
            return RelationshipCompetitorBridgeResult.EvidenceIneligible
        }
        val fingerprint = RelationshipCompetitorAggregation.fingerprint(candidate.relationship)
        val byReceipt = proofs.associateBy { it.receipt }
        val assembled = competitors.sortedBy { it.receipt.rootId }.map { competitor ->
            if (competitor.relationship != candidate.relationship || competitor.relationship.descriptorDocumentId != discovery.documentId ||
                RelationshipCompetitorAggregation.fingerprint(competitor.relationship) != fingerprint) {
                return RelationshipCompetitorBridgeResult.EvidenceIneligible
            }
            RelationshipCompetitor(
                competitor.receipt,
                discovery.documentId,
                fingerprint,
                byReceipt.getValue(competitor.receipt).proof,
            )
        }
        return RelationshipCompetitorBridgeResult.Built(
            RelationshipCompetitorSet(candidate.receipt, discovery.documentId, fingerprint, true, assembled),
        )
    }
}
