/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** A caller-supplied snapshot, not a certificate that the source remains current. */
internal data class ObservedRelationshipEvidence(
    val receipt: ScanPublicationReceipt,
    val root: RootScopeObservation,
    val relationship: PlannedDescriptorRelationship,
    val observations: List<ScanObservationRow>,
)

internal enum class ObservedRelationshipComparisonResult {
    Equivalent, DifferentSourceEvidence, EvidenceIneligible, CapacityRefused,
}

/**
 * Compares actual reader evidence across independent generations without changing either saved hash.
 * Equivalent is purely structural: it grants no ownership, currentness, discovery or admission authority.
 */
internal object ObservedRelationshipComparison {
    fun compare(first: ObservedRelationshipEvidence, second: ObservedRelationshipEvidence): ObservedRelationshipComparisonResult {
        if (first.receipt.rootId == second.receipt.rootId || first.receipt.generationId == second.receipt.generationId) {
            return ObservedRelationshipComparisonResult.EvidenceIneligible
        }
        val budget = DescriptorClosurePlans.StringBudget()
        for (side in listOf(first, second)) {
            validate(side, budget)?.let { return it }
        }
        if (first.root.descriptor.androidProfile != second.root.descriptor.androidProfile ||
            first.root.descriptor.providerAuthority != second.root.descriptor.providerAuthority) {
            return ObservedRelationshipComparisonResult.EvidenceIneligible
        }
        val firstRelationship = first.relationship
        val secondRelationship = second.relationship
        if (firstRelationship.descriptorDocumentId != secondRelationship.descriptorDocumentId ||
            firstRelationship.descriptorEvidenceHash != secondRelationship.descriptorEvidenceHash ||
            firstRelationship.primaryMemberDocumentId != secondRelationship.primaryMemberDocumentId ||
            firstRelationship.tracks != secondRelationship.tracks || firstRelationship.members.size != secondRelationship.members.size) {
            return ObservedRelationshipComparisonResult.DifferentSourceEvidence
        }
        for ((left, right) in firstRelationship.members.zip(secondRelationship.members)) {
            // Evidence hashes differ by generation; each was independently verified against its own snapshot.
            if (left.ordinal != right.ordinal || left.documentId != right.documentId || left.relativeLocator != right.relativeLocator) {
                return ObservedRelationshipComparisonResult.DifferentSourceEvidence
            }
        }
        val secondById = second.observations.associateBy { it.documentId }
        if (first.observations.any { !sameSource(it, secondById[it.documentId]) }) {
            return ObservedRelationshipComparisonResult.DifferentSourceEvidence
        }
        return ObservedRelationshipComparisonResult.Equivalent
    }

    /** Null means structurally eligible only; the caller supplies the attempt-wide string budget. */
    fun validate(side: ObservedRelationshipEvidence, budget: DescriptorClosurePlans.StringBudget): ObservedRelationshipComparisonResult? {
        if (side.observations.size > 65 || side.relationship.members.size > 64 || side.relationship.tracks.size > 4_096) {
            return ObservedRelationshipComparisonResult.CapacityRefused
        }
        if (!stringsFit(side, budget)) return if (budget.capacityExceeded) ObservedRelationshipComparisonResult.CapacityRefused
            else ObservedRelationshipComparisonResult.EvidenceIneligible
        return if (valid(side)) null else ObservedRelationshipComparisonResult.EvidenceIneligible
    }

    private fun valid(side: ObservedRelationshipEvidence): Boolean {
        val receipt = side.receipt
        val root = side.root
        val relationship = side.relationship
        if (root.rootId != receipt.rootId || root.revision != receipt.rootAvailabilityRevision ||
            receipt.rootAvailabilityRevision <= 0 || receipt.receiptRevision <= 0 ||
            root.descriptor.androidProfile.isNullOrBlank() || root.descriptor.providerAuthority.isNullOrBlank() ||
            root.descriptor.treeDocumentId.isNullOrBlank() || relationship.members.isEmpty() ||
            !digest(relationship.descriptorEvidenceHash)) return false
        val rows = side.observations.associateBy { it.documentId }
        if (rows.size != side.observations.size || rows.size != relationship.members.size + 1 || side.observations.any {
            it.generationId != receipt.generationId.toString() || it.mimeType == "vnd.android.document/directory" ||
                it.sizeBytes?.let { size -> size < 0 } == true || it.lastModifiedMillis?.let { time -> time < 0 } == true ||
                it.flags?.let { flags -> flags < 0 } == true
        }) return false
        val descriptor = rows[relationship.descriptorDocumentId] ?: return false
        if (DescriptorEligibility.check(DescriptorEligibilityInput(receipt, null, descriptor)) !is DescriptorEligibilityResult.Eligible) return false
        val members = hashSetOf(relationship.descriptorDocumentId)
        for ((ordinal, member) in relationship.members.withIndex()) {
            val row = rows[member.documentId] ?: return false
            if (member.ordinal != ordinal || !members.add(member.documentId) || !safeLocator(member.relativeLocator) ||
                member.evidenceHash != DescriptorMemberEvidence.hash(row)) return false
        }
        if (relationship.members.none { it.documentId == relationship.primaryMemberDocumentId }) return false
        val numbers = HashSet<Int>()
        return relationship.tracks.withIndex().all { (ordinal, track) ->
            track.ordinal == ordinal && track.memberOrdinal in relationship.members.indices && track.trackNumber > 0 &&
                numbers.add(track.trackNumber) && track.indexFrames >= 0 && digest(track.evidenceHash)
        }
    }

    private fun stringsFit(side: ObservedRelationshipEvidence, budget: DescriptorClosurePlans.StringBudget): Boolean {
        val root = side.root.descriptor
        val relationship = side.relationship
        return budget.text(side.receipt.rootId) && budget.text(side.root.rootId) &&
            root.androidProfile?.let { budget.text(it, 256) } == true &&
            root.providerAuthority?.let { budget.text(it, 256) } == true &&
            root.treeDocumentId?.let { budget.text(it) } == true &&
            budget.text(relationship.descriptorDocumentId) && budget.text(relationship.descriptorEvidenceHash, 256) &&
            budget.text(relationship.primaryMemberDocumentId) && side.observations.all {
                budget.text(it.documentId) && budget.optional(it.parentDocumentId) && budget.optional(it.displayName, 255) &&
                    budget.optional(it.mimeType, 256)
            } && relationship.members.all {
                budget.text(it.documentId) && budget.text(it.relativeLocator) && budget.text(it.evidenceHash, 256)
            } && relationship.tracks.all { budget.text(it.mode, 32) && budget.text(it.evidenceHash, 256) }
    }

    private fun sameSource(first: ScanObservationRow, second: ScanObservationRow?): Boolean = second != null &&
        first.documentId == second.documentId && first.parentDocumentId == second.parentDocumentId &&
        first.mimeType == second.mimeType && first.displayName == second.displayName && first.sizeBytes == second.sizeBytes &&
        first.lastModifiedMillis == second.lastModifiedMillis && first.flags == second.flags

    private fun safeLocator(value: String): Boolean = !value.startsWith('/') && !value.contains('\\') &&
        value.split('/').all { it.isNotBlank() && it != "." && it != ".." }
    private fun digest(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
}
