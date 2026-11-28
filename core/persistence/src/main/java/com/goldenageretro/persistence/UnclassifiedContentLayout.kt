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

/** In-memory representation of the exact descriptor relationships a later writer must retain. */
internal data class UnclassifiedContentSetLayout(
    val setId: UUID,
    val gameId: UUID,
    val members: List<UnclassifiedContentMemberLayout>,
    val tracks: List<UnclassifiedContentTrackLayout> = emptyList(),
)

internal data class UnclassifiedContentMemberLayout(
    val ordinal: Int,
    val role: String,
    val documentIdentity: String,
    val relativeLocator: String?,
    val evidenceHash: String,
)

internal data class UnclassifiedContentTrackLayout(
    val ordinal: Int, val memberOrdinal: Int, val trackNumber: Int, val mode: String,
    val indexFrames: Long, val evidenceHash: String,
)

internal sealed interface UnclassifiedContentLayoutResult {
    data class Layout(val sets: List<UnclassifiedContentSetLayout>) : UnclassifiedContentLayoutResult
    data object InvalidEvidence : UnclassifiedContentLayoutResult
}

/**
 * Expands immutable candidate evidence into deterministic relationship-preserving rows without writing them.
 */
internal object UnclassifiedContentLayout {
    fun layout(
        candidate: UnclassifiedLocalGameCandidate,
        plan: DescriptorRelationshipPlan,
        reconciliationProvenanceRevision: Long,
    ): UnclassifiedContentLayoutResult {
        val recomputed = UnclassifiedLocalGameIdentity.candidate(plan, reconciliationProvenanceRevision)
        if (recomputed !is UnclassifiedLocalGameIdentityResult.Candidate || recomputed.value != candidate) {
            return UnclassifiedContentLayoutResult.InvalidEvidence
        }
        val sets = plan.relationships.sortedBy { it.descriptorDocumentId }.map { relationship ->
            UnclassifiedContentSetLayout(
                UnclassifiedLocalGameIdentity.contentSetId(candidate, relationship),
                candidate.gameId,
                listOf(
                    UnclassifiedContentMemberLayout(
                        ordinal = 0,
                        role = DESCRIPTOR,
                        documentIdentity = relationship.descriptorDocumentId,
                        relativeLocator = null,
                        evidenceHash = relationship.descriptorEvidenceHash,
                    ),
                ) + relationship.members.map { member ->
                    UnclassifiedContentMemberLayout(
                        ordinal = member.ordinal + 1,
                        role = if (member.documentId == relationship.primaryMemberDocumentId) PRIMARY_MEMBER else MEMBER,
                        documentIdentity = member.documentId,
                        relativeLocator = member.relativeLocator,
                        evidenceHash = member.evidenceHash,
                    )
                },
                relationship.tracks.map { track -> UnclassifiedContentTrackLayout(
                    track.ordinal, track.memberOrdinal + 1, track.trackNumber, track.mode, track.indexFrames, track.evidenceHash,
                ) },
            )
        }
        return UnclassifiedContentLayoutResult.Layout(sets)
    }

    private const val DESCRIPTOR = "descriptor"
    private const val PRIMARY_MEMBER = "primary_member"
    private const val MEMBER = "member"
}
