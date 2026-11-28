/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Stable lookup tuple only. It is neither a game UUID nor proof of ownership across selected roots. */
internal data class LocalLibrarySourceKey(val androidProfile: String, val providerAuthority: String, val documentId: String)

internal sealed interface DescriptorProjectionShapeResult {
    data class Ready(val shape: DescriptorProjectionShape) : DescriptorProjectionShapeResult
    data object InvalidEvidence : DescriptorProjectionShapeResult
    data object CapacityRefused : DescriptorProjectionShapeResult
}

internal enum class DescriptorProjectionRelation { SameEntry, Subordinate, Independent, Conflicting, NeedsOwnership }

/** Immutable bounded structure, with no durable-currentness, suppression or publication authority. */
internal class DescriptorProjectionShape private constructor(
    val key: LocalLibrarySourceKey,
    val receipt: ScanPublicationReceipt,
    private val root: RootScopeObservation,
    private val nodes: Map<String, PlannedDescriptorRelationship>,
    private val sources: Map<String, ScanObservationRow>,
) {
    val descriptorCount: Int get() = nodes.size
    fun descriptorDocumentIds(): Set<String> = nodes.keys.toSet()
    fun coveredDocumentIds(): Set<String> = sources.keys.toSet()
    fun observation(documentId: String): ScanObservationRow? = sources[documentId]

    /** Pure complete-subtree comparison across independently validated generations; grants no ownership. */
    fun structuralRelationTo(other: DescriptorProjectionShape): DescriptorProjectionRelation {
        if (root == other.root && receipt == other.receipt) return relationTo(other)
        if (key.androidProfile != other.key.androidProfile || key.providerAuthority != other.key.providerAuthority ||
            receipt.rootId == other.receipt.rootId || receipt.generationId == other.receipt.generationId) {
            return DescriptorProjectionRelation.NeedsOwnership
        }
        if (other.key.documentId !in nodes) return DescriptorProjectionRelation.Independent
        val reachable = reachable(other.key.documentId)
        if (reachable != other.nodes.keys) return DescriptorProjectionRelation.Conflicting
        for (id in reachable) {
            if (ObservedRelationshipComparison.compare(evidence(id),other.evidence(id)) != ObservedRelationshipComparisonResult.Equivalent) {
                return DescriptorProjectionRelation.Conflicting
            }
        }
        return if (key == other.key) DescriptorProjectionRelation.SameEntry else DescriptorProjectionRelation.Subordinate
    }

    private fun evidence(id: String): ObservedRelationshipEvidence {
        val node = nodes.getValue(id)
        return ObservedRelationshipEvidence(receipt,root,node,listOf(sources.getValue(id))+node.members.map { sources.getValue(it.documentId) })
    }

    /** Directional: may this shape structurally contain the other's entire entry subtree? */
    fun relationTo(other: DescriptorProjectionShape): DescriptorProjectionRelation {
        if (root != other.root || receipt != other.receipt) return DescriptorProjectionRelation.NeedsOwnership
        if (key == other.key) return if (nodes == other.nodes && sources == other.sources) DescriptorProjectionRelation.SameEntry
            else DescriptorProjectionRelation.Conflicting
        if (other.key.documentId !in nodes) return DescriptorProjectionRelation.Independent
        val reachable = reachable(other.key.documentId)
        if (reachable != other.nodes.keys || reachable.any { nodes[it] != other.nodes[it] } ||
            other.sources.any { (id, source) -> sources[id] != source }) return DescriptorProjectionRelation.Conflicting
        return DescriptorProjectionRelation.Subordinate
    }

    private fun reachable(entry: String): Set<String> {
        val reachable = linkedSetOf<String>()
        val enqueued = hashSetOf(entry)
        val pending = ArrayDeque<String>()
        pending.add(entry)
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (!reachable.add(id)) continue
            for (member in nodes.getValue(id).members) if (member.documentId in nodes && enqueued.add(member.documentId)) pending.add(member.documentId)
        }
        return reachable
    }

    companion object {
        fun build(root: RootScopeObservation, plan: DescriptorRelationshipPlan,
            observations: List<ScanObservationRow>): DescriptorProjectionShapeResult {
            if (plan.relationships.size !in 1..DescriptorClosurePlans.MAX_NODES || observations.size > DescriptorClosurePlans.MAX_OBSERVATIONS) {
                return DescriptorProjectionShapeResult.CapacityRefused
            }
            val entry = plan.entryDescriptorDocumentId ?: plan.relationships.singleOrNull()?.descriptorDocumentId ?: return invalid()
            val normalized = plan.copy(entryDescriptorDocumentId = entry)
            val rejected = DescriptorClosurePlans.validate(normalized, allowSingleton = true)
            if (rejected != null) return if (rejected == DescriptorRelationshipPlanRejection.BoundedInputExceeded)
                DescriptorProjectionShapeResult.CapacityRefused else invalid()
            val budget = DescriptorClosurePlans.StringBudget()
            for (row in observations) {
                if (!budget.text(row.generationId, 36) || !budget.text(row.documentId) || !budget.optional(row.parentDocumentId) ||
                    !budget.optional(row.mimeType, 256) || !budget.optional(row.displayName, 255) ||
                    !budget.optional(row.referenceNameKey, 256) || !budget.text(row.referenceKeyVersion, 256, allowEmpty = true)) {
                    return if (budget.capacityExceeded) DescriptorProjectionShapeResult.CapacityRefused else invalid()
                }
            }
            val byId = observations.associateBy { it.documentId }
            val expectedIds = linkedSetOf<String>()
            for (node in plan.relationships) {
                expectedIds += node.descriptorDocumentId
                for (member in node.members) expectedIds += member.documentId
            }
            if (byId.size != observations.size || byId.keys != expectedIds) return invalid()
            val descriptorIds = plan.relationships.map { it.descriptorDocumentId }.toSet()
            for (node in plan.relationships) {
                val relevant = listOf(byId.getValue(node.descriptorDocumentId)) + node.members.map { byId.getValue(it.documentId) }
                val result = ObservedRelationshipComparison.validate(ObservedRelationshipEvidence(plan.receipt, root, node, relevant), budget)
                if (result != null) return if (result == ObservedRelationshipComparisonResult.CapacityRefused)
                    DescriptorProjectionShapeResult.CapacityRefused else invalid()
                if (node.members.any { member ->
                    byId.getValue(member.documentId).displayName?.let(DescriptorEligibility::grammarForDisplayName) != null &&
                        member.documentId !in descriptorIds
                }) return invalid()
            }
            // Copy collection structure: a caller editing an input list cannot change an accepted shape.
            val nodes = plan.relationships.associate { node -> node.descriptorDocumentId to node.copy(members = node.members.toList(), tracks = node.tracks.toList()) }
            val key = LocalLibrarySourceKey(requireNotNull(root.descriptor.androidProfile), requireNotNull(root.descriptor.providerAuthority), entry)
            return DescriptorProjectionShapeResult.Ready(DescriptorProjectionShape(key, plan.receipt, root, nodes, byId.toMap()))
        }
        private fun invalid() = DescriptorProjectionShapeResult.InvalidEvidence
    }
}
