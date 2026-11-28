/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Pure closure over caller-supplied parsed nodes; never opens a document or admits durable content. */
internal class DescriptorClosurePlanner(
    private val receipt: ScanPublicationReceipt,
    private val observations: List<ScanObservationRow>,
) {
    fun plan(entryDocumentId: String, declarations: List<DescriptorRelationshipDeclaration>): DescriptorRelationshipPlanResult {
        val budget = DescriptorClosurePlans.StringBudget()
        if (declarations.size !in 1..DescriptorClosurePlans.MAX_NODES || observations.size > DescriptorClosurePlans.MAX_OBSERVATIONS) {
            return rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded)
        }
        if (!budget.text(entryDocumentId) || !budget.text(receipt.rootId) ||
            receipt.rootAvailabilityRevision <= 0 || receipt.receiptRevision <= 0) {
            return rejected(DescriptorRelationshipPlanRejection.InvalidReceipt)
        }
        val observed = HashMap<String, ScanObservationRow>()
        for (row in observations) {
            if (row.generationId != receipt.generationId.toString() || !budget.text(row.documentId) ||
                !budget.optional(row.parentDocumentId) || !budget.optional(row.displayName, 255) ||
                !budget.optional(row.mimeType, 256) || !budget.optional(row.referenceNameKey, 256) ||
                !budget.text(row.referenceKeyVersion, 256, allowEmpty = true)) {
                return rejected(DescriptorRelationshipPlanRejection.InvalidObservation)
            }
            if (observed.put(row.documentId, row) != null) return rejected(DescriptorRelationshipPlanRejection.DuplicateObservation)
        }
        val descriptorIds = HashSet<String>()
        var trackCount = 0
        for (node in declarations) {
            if (node.members.size !in 1..DescriptorClosurePlans.MAX_MEMBERS || node.tracks.size > DescriptorClosurePlans.MAX_TRACKS ||
                trackCount + node.tracks.size > DescriptorClosurePlans.MAX_TRACKS) {
                return rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded)
            }
            trackCount += node.tracks.size
            if (!budget.text(node.descriptorDocumentId) || !budget.text(node.descriptorEvidenceHash, 256) ||
                !budget.text(node.primaryMemberDocumentId) || node.members.any {
                    !budget.text(it.documentId) || !budget.text(it.relativeLocator) || !budget.text(it.evidenceHash, 256)
                } || node.tracks.any {
                    !budget.text(it.memberDocumentId) || !budget.text(it.mode, 32) || !budget.text(it.evidenceHash, 256)
                }) return rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded)
            if (!descriptorIds.add(node.descriptorDocumentId)) return rejected(DescriptorRelationshipPlanRejection.DuplicateDescriptor)
            val row = observed[node.descriptorDocumentId]
                ?: return rejected(DescriptorRelationshipPlanRejection.InvalidDescriptor)
            if (DescriptorEligibility.check(DescriptorEligibilityInput(receipt, null, row)) !is DescriptorEligibilityResult.Eligible) {
                return rejected(DescriptorRelationshipPlanRejection.InvalidDescriptor)
            }
        }
        if (entryDocumentId !in descriptorIds) return rejected(DescriptorRelationshipPlanRejection.IncompleteDescriptorClosure)
        val relationships = ArrayList<PlannedDescriptorRelationship>(declarations.size)
        for (node in declarations) {
            val subset = ArrayList<ScanObservationRow>(node.members.size + 1)
            subset += observed.getValue(node.descriptorDocumentId)
            for (member in node.members) {
                val row = observed[member.documentId] ?: return rejected(DescriptorRelationshipPlanRejection.MissingMember)
                if (row.mimeType == "vnd.android.document/directory") return rejected(DescriptorRelationshipPlanRejection.InvalidObservation)
                if (row.displayName?.let { DescriptorEligibility.grammarForDisplayName(it) } != null && member.documentId !in descriptorIds) {
                    return rejected(DescriptorRelationshipPlanRejection.IncompleteDescriptorClosure)
                }
                // Repeated member IDs remain the legacy planner's ambiguity failure, not a duplicate observation.
                if (subset.none { it.documentId == row.documentId }) subset += row
            }
            when (val result = DescriptorRelationshipPlanner(receipt, subset).plan(listOf(node))) {
                is DescriptorRelationshipPlanResult.Rejected -> return result
                is DescriptorRelationshipPlanResult.Planned -> relationships += result.plan.relationships.single()
            }
        }
        val plan = DescriptorRelationshipPlan(receipt, relationships.sortedBy { it.descriptorDocumentId }, entryDocumentId)
        DescriptorClosurePlans.validate(plan, allowSingleton = true)?.let { return rejected(it) }
        return DescriptorRelationshipPlanResult.Planned(if (relationships.size == 1) plan.copy(entryDescriptorDocumentId = null) else plan)
    }

    private fun rejected(reason: DescriptorRelationshipPlanRejection) = DescriptorRelationshipPlanResult.Rejected(reason)
}

/** Shared bounded structural checks for new explicit-entry plans; legacy plan semantics stay separate. */
internal object DescriptorClosurePlans {
    const val MAX_NODES = 128
    const val MAX_MEMBERS = 64
    const val MAX_TRACKS = 4_096
    const val MAX_OBSERVATIONS = MAX_NODES * (MAX_MEMBERS + 1)
    const val MAX_DEPTH = 8
    const val MAX_EVIDENCE_BYTES = 8L * 1_024 * 1_024

    fun validate(plan: DescriptorRelationshipPlan, allowSingleton: Boolean = false): DescriptorRelationshipPlanRejection? {
        val budget = StringBudget()
        if (plan.relationships.size !in (if (allowSingleton) 1 else 2)..MAX_NODES) {
            return DescriptorRelationshipPlanRejection.BoundedInputExceeded
        }
        val entry = plan.entryDescriptorDocumentId ?: return DescriptorRelationshipPlanRejection.InvalidDescriptor
        if (!budget.text(entry) || !budget.text(plan.receipt.rootId) || plan.receipt.rootAvailabilityRevision <= 0 ||
            plan.receipt.receiptRevision <= 0) return DescriptorRelationshipPlanRejection.InvalidReceipt
        val nodes = HashMap<String, PlannedDescriptorRelationship>()
        val memberHashes = HashMap<String, String>()
        var totalTracks = 0
        for (node in plan.relationships) {
            if (node.members.size !in 1..MAX_MEMBERS || node.tracks.size > MAX_TRACKS || totalTracks + node.tracks.size > MAX_TRACKS) {
                return DescriptorRelationshipPlanRejection.BoundedInputExceeded
            }
            totalTracks += node.tracks.size
            if (!budget.text(node.descriptorDocumentId) || !budget.text(node.descriptorEvidenceHash, 256) ||
                !budget.text(node.primaryMemberDocumentId)) return DescriptorRelationshipPlanRejection.InvalidDescriptor
            if (nodes.put(node.descriptorDocumentId, node) != null) return DescriptorRelationshipPlanRejection.DuplicateDescriptor
            val members = HashSet<String>()
            for ((ordinal, member) in node.members.withIndex()) {
                if (member.ordinal != ordinal || !budget.text(member.documentId) || !budget.text(member.evidenceHash, 256) ||
                    !budget.text(member.relativeLocator)) return DescriptorRelationshipPlanRejection.InvalidDescriptor
                if (!safeLocator(member.relativeLocator)) return DescriptorRelationshipPlanRejection.EscapingMemberLocator
                if (!members.add(member.documentId)) return DescriptorRelationshipPlanRejection.AmbiguousMember
                val previousHash = memberHashes.put(member.documentId, member.evidenceHash)
                if (previousHash != null && previousHash != member.evidenceHash) return DescriptorRelationshipPlanRejection.ConflictingMemberEvidence
            }
            if (node.primaryMemberDocumentId !in members) return DescriptorRelationshipPlanRejection.MissingPrimaryMember
            val trackNumbers = HashSet<Int>()
            for ((ordinal, track) in node.tracks.withIndex()) {
                if (track.ordinal != ordinal || track.memberOrdinal !in node.members.indices || track.trackNumber <= 0 ||
                    !trackNumbers.add(track.trackNumber) || track.indexFrames < 0 || !budget.text(track.mode, 32) ||
                    !budget.text(track.evidenceHash, 256)) return DescriptorRelationshipPlanRejection.InvalidDescriptor
            }
        }
        if (entry !in nodes) return DescriptorRelationshipPlanRejection.IncompleteDescriptorClosure
        return graphFailure(entry, nodes)
    }

    private fun graphFailure(entry: String, nodes: Map<String, PlannedDescriptorRelationship>): DescriptorRelationshipPlanRejection? {
        val visiting = HashSet<String>()
        val heights = HashMap<String, Int>()
        var failure: DescriptorRelationshipPlanRejection? = null
        fun height(id: String, depth: Int): Int {
            if (id in visiting) { failure = DescriptorRelationshipPlanRejection.DescriptorCycle; return 0 }
            if (depth > MAX_DEPTH) { failure = DescriptorRelationshipPlanRejection.ClosureDepthExceeded; return 0 }
            heights[id]?.let { return it }
            visiting += id
            var result = 1
            for (member in nodes.getValue(id).members) {
                if (member.documentId in nodes) result = maxOf(result, 1 + height(member.documentId, depth + 1))
                if (failure != null) return 0
            }
            visiting -= id
            heights[id] = result
            return result
        }
        val longest = height(entry, 1)
        if (failure != null) return failure
        if (longest > MAX_DEPTH) return DescriptorRelationshipPlanRejection.ClosureDepthExceeded
        if (heights.size != nodes.size) return DescriptorRelationshipPlanRejection.DisconnectedDescriptorClosure
        return null
    }

    private fun safeLocator(value: String): Boolean = !value.startsWith('/') && !value.contains('\\') &&
        value.split('/').all { it.isNotBlank() && it != "." && it != ".." }

    /** Accounts retained UTF8 evidence before any expanded canonical buffer is allocated. */
    class StringBudget {
        private var bytes = 0L
        var capacityExceeded: Boolean = false
            private set
        fun optional(value: String?, limit: Int = 4_096): Boolean = value == null || text(value, limit)
        fun text(value: String, limit: Int = 4_096, allowEmpty: Boolean = false): Boolean {
            if (value.length > limit) { capacityExceeded = true; return false }
            if (!allowEmpty && value.isBlank()) return false
            bytes += value.length.toLong() * 3
            if (bytes > MAX_EVIDENCE_BYTES) { capacityExceeded = true; return false }
            var index = 0
            while (index < value.length) {
                val char = value[index++]
                if (char == '\u0000' || Character.isLowSurrogate(char)) return false
                if (Character.isHighSurrogate(char) && (index == value.length || !Character.isLowSurrogate(value[index++]))) return false
            }
            return true
        }
    }
}
