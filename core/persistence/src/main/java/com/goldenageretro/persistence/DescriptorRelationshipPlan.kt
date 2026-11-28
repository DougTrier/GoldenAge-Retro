/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

/** Parser-supplied descriptor evidence. This bounded planner never opens the descriptor or member documents. */
internal data class DescriptorRelationshipDeclaration(
    val descriptorDocumentId: String,
    val descriptorEvidenceHash: String,
    val primaryMemberDocumentId: String,
    val members: List<DescriptorMemberDeclaration>,
    val tracks: List<DescriptorTrackDeclaration> = emptyList(),
)

/** An ordered member reference declared by one descriptor, retained without platform interpretation. */
internal data class DescriptorMemberDeclaration(
    val documentId: String,
    val relativeLocator: String,
    val evidenceHash: String,
)

/** Immutable CUE-like track evidence that references one declared member document. */
internal data class DescriptorTrackDeclaration(
    val memberDocumentId: String,
    val trackNumber: Int,
    val mode: String,
    val indexFrames: Long,
    val evidenceHash: String,
)

/** A deterministic, evidence-only relationship plan. No content rows or user-visible state are changed here. */
internal data class DescriptorRelationshipPlan(
    val receipt: ScanPublicationReceipt,
    val relationships: List<PlannedDescriptorRelationship>,
    val entryDescriptorDocumentId: String? = null,
)

internal data class PlannedDescriptorRelationship(
    val descriptorDocumentId: String,
    val descriptorEvidenceHash: String,
    val primaryMemberDocumentId: String,
    val members: List<PlannedDescriptorMember>,
    val tracks: List<PlannedDescriptorTrack> = emptyList(),
)

internal data class PlannedDescriptorMember(
    val ordinal: Int,
    val documentId: String,
    val relativeLocator: String,
    val evidenceHash: String,
)

internal data class PlannedDescriptorTrack(
    val ordinal: Int,
    val memberOrdinal: Int,
    val trackNumber: Int,
    val mode: String,
    val indexFrames: Long,
    val evidenceHash: String,
)

internal sealed interface DescriptorRelationshipPlanResult {
    data class Planned(val plan: DescriptorRelationshipPlan) : DescriptorRelationshipPlanResult
    data class Rejected(val reason: DescriptorRelationshipPlanRejection) : DescriptorRelationshipPlanResult
}

internal enum class DescriptorRelationshipPlanRejection {
    BoundedInputExceeded,
    InvalidReceipt,
    InvalidObservation,
    DuplicateObservation,
    InvalidDescriptor,
    DuplicateDescriptor,
    MissingMember,
    EscapingMemberLocator,
    AmbiguousMember,
    MissingPrimaryMember,
    IncompleteDescriptorClosure,
    DisconnectedDescriptorClosure,
    DescriptorCycle,
    ClosureDepthExceeded,
    ConflictingMemberEvidence,
}

/**
 * Validates parser-supplied relationship declarations against observations from one admitted generation.
 *
 * The caller must obtain [receipt] through [ScanPublicationReceipts]; this class intentionally has no store,
 * provider, parser, content-set, classification, count, or publication dependency.
 */
internal class DescriptorRelationshipPlanner(
    private val receipt: ScanPublicationReceipt,
    private val admittedObservations: List<ScanObservationRow>,
) {
    fun plan(declarations: List<DescriptorRelationshipDeclaration>): DescriptorRelationshipPlanResult {
        if (receipt.rootId.isBlank() || receipt.receiptRevision <= 0L ||
            receipt.rootAvailabilityRevision <= 0L) return rejected(DescriptorRelationshipPlanRejection.InvalidReceipt)
        if (declarations.size > MAX_DECLARATIONS || admittedObservations.size > MAX_OBSERVATIONS) {
            return rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded)
        }
        val observed = LinkedHashSet<String>(admittedObservations.size)
        for (observation in admittedObservations) {
            if (observation.generationId != receipt.generationId.toString() || observation.documentId.isBlank()) {
                return rejected(DescriptorRelationshipPlanRejection.InvalidObservation)
            }
            if (!observed.add(observation.documentId)) return rejected(DescriptorRelationshipPlanRejection.DuplicateObservation)
        }
        val claimed = HashSet<String>()
        val planned = ArrayList<PlannedDescriptorRelationship>(declarations.size)
        var totalTracks = 0
        for (declaration in declarations) {
            if (declaration.members.size !in 1..MAX_MEMBERS_PER_DECLARATION ||
                declaration.descriptorDocumentId.isBlank() || declaration.descriptorEvidenceHash.isBlank() ||
                declaration.primaryMemberDocumentId.isBlank() || !observed.contains(declaration.descriptorDocumentId)) {
                return rejected(DescriptorRelationshipPlanRejection.InvalidDescriptor)
            }
            if (!claimed.add(declaration.descriptorDocumentId)) return rejected(DescriptorRelationshipPlanRejection.DuplicateDescriptor)
            var primaryFound = false
            val members = ArrayList<PlannedDescriptorMember>(declaration.members.size)
            for ((ordinal, member) in declaration.members.withIndex()) {
                if (member.documentId.isBlank() || member.evidenceHash.isBlank() || !observed.contains(member.documentId)) {
                    return rejected(DescriptorRelationshipPlanRejection.MissingMember)
                }
                if (!isSafeRelativeLocator(member.relativeLocator)) {
                    return rejected(DescriptorRelationshipPlanRejection.EscapingMemberLocator)
                }
                if (!claimed.add(member.documentId)) return rejected(DescriptorRelationshipPlanRejection.AmbiguousMember)
                if (member.documentId == declaration.primaryMemberDocumentId) primaryFound = true
                members += PlannedDescriptorMember(ordinal, member.documentId, member.relativeLocator, member.evidenceHash)
            }
            if (!primaryFound) return rejected(DescriptorRelationshipPlanRejection.MissingPrimaryMember)
            if (declaration.tracks.size > MAX_TRACKS || totalTracks + declaration.tracks.size > MAX_TRACKS) {
                return rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded)
            }
            val memberOrdinals = members.associate { it.documentId to it.ordinal }
            val trackNumbers = HashSet<Int>(declaration.tracks.size)
            val tracks = ArrayList<PlannedDescriptorTrack>(declaration.tracks.size)
            for ((ordinal, track) in declaration.tracks.withIndex()) {
                val memberOrdinal = memberOrdinals[track.memberDocumentId]
                    ?: return rejected(DescriptorRelationshipPlanRejection.MissingMember)
                if (track.trackNumber <= 0 || !trackNumbers.add(track.trackNumber) || track.mode.isBlank() ||
                    track.mode.length > MAX_MODE_CHARS || track.indexFrames < 0 || track.evidenceHash.isBlank()) {
                    return rejected(DescriptorRelationshipPlanRejection.InvalidDescriptor)
                }
                tracks += PlannedDescriptorTrack(ordinal, memberOrdinal, track.trackNumber, track.mode, track.indexFrames, track.evidenceHash)
            }
            totalTracks += tracks.size
            planned += PlannedDescriptorRelationship(
                declaration.descriptorDocumentId,
                declaration.descriptorEvidenceHash,
                declaration.primaryMemberDocumentId,
                members,
                tracks,
            )
        }
        return DescriptorRelationshipPlanResult.Planned(
            DescriptorRelationshipPlan(receipt, planned.sortedBy { it.descriptorDocumentId }),
        )
    }

    private fun rejected(reason: DescriptorRelationshipPlanRejection) = DescriptorRelationshipPlanResult.Rejected(reason)

    private fun isSafeRelativeLocator(locator: String): Boolean = locator.isNotBlank() &&
        !locator.startsWith('/') && !locator.startsWith('\\') && !locator.contains('\\') &&
        locator.split('/').all { it.isNotBlank() && it != "." && it != ".." }

    private companion object {
        const val MAX_DECLARATIONS = 128
        const val MAX_MEMBERS_PER_DECLARATION = 64
        const val MAX_TRACKS = 4_096
        const val MAX_MODE_CHARS = 32
        const val MAX_OBSERVATIONS = MAX_DECLARATIONS * (MAX_MEMBERS_PER_DECLARATION + 1)
    }
}
