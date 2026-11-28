/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

internal sealed interface MultiRelationshipEvidenceAssemblyResult {
    data class Accepted(val competitorSets: List<RelationshipCompetitorSet>) : MultiRelationshipEvidenceAssemblyResult
    data object EvidenceIneligible : MultiRelationshipEvidenceAssemblyResult
    data object OwnershipIneligible : MultiRelationshipEvidenceAssemblyResult
    data object CapacityRefused : MultiRelationshipEvidenceAssemblyResult
}

/** Pure whole-plan gate; the writer remains responsible for all durable revalidation. */
internal object MultiRelationshipEvidenceAssembly {
    fun assemble(
        plan: DescriptorRelationshipPlan,
        competitorSets: List<RelationshipCompetitorSet>,
    ): MultiRelationshipEvidenceAssemblyResult {
        val expectedDescriptors = plan.relationships.sortedBy { it.descriptorDocumentId }
            .map { it.descriptorDocumentId }
        if (competitorSets.size > RelationshipCompetitorAggregation.MAX_RELATIONSHIPS) {
            return MultiRelationshipEvidenceAssemblyResult.CapacityRefused
        }
        if (competitorSets.map { it.descriptorDocumentId } != expectedDescriptors) {
            return MultiRelationshipEvidenceAssemblyResult.EvidenceIneligible
        }
        val pairs = HashSet<Pair<String, String>>()
        for (set in competitorSets) {
            if (set.competitors.size > RelationshipCompetitorAggregation.MAX_COMPETITORS_PER_RELATIONSHIP) {
                return MultiRelationshipEvidenceAssemblyResult.CapacityRefused
            }
            for (competitor in set.competitors) {
                val pair = canonical(plan.receipt.rootId, competitor.receipt.rootId)
                    ?: return MultiRelationshipEvidenceAssemblyResult.EvidenceIneligible
                if (!pairs.add(pair)) return MultiRelationshipEvidenceAssemblyResult.EvidenceIneligible
                if (pairs.size > RootScopeProofConsumer.MAX_PAIRS) {
                    return MultiRelationshipEvidenceAssemblyResult.CapacityRefused
                }
            }
        }
        return when (RelationshipCompetitorAggregation.aggregate(plan, competitorSets)) {
            is RelationshipCompetitorAggregationResult.Accepted ->
                MultiRelationshipEvidenceAssemblyResult.Accepted(competitorSets)
            RelationshipCompetitorAggregationResult.CapacityRefused ->
                MultiRelationshipEvidenceAssemblyResult.CapacityRefused
            RelationshipCompetitorAggregationResult.OwnershipIneligible ->
                MultiRelationshipEvidenceAssemblyResult.OwnershipIneligible
            RelationshipCompetitorAggregationResult.EvidenceIneligible ->
                MultiRelationshipEvidenceAssemblyResult.EvidenceIneligible
        }
    }

    private fun canonical(first: String, second: String): Pair<String, String>? =
        if (first.isBlank() || second.isBlank() || first == second) null
        else if (first < second) first to second else second to first
}
