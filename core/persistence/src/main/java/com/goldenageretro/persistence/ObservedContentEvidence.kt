/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.invalid
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text
import java.util.UUID

/** Reconstructs the originally retained candidate format; it creates no new admission authority. */
internal object ObservedContentEvidence {
    suspend fun plan(rows: ObservedOutcomeRows, outcome: DurableReconciliationOutcome, entry: String,
        count: Int): Pair<DescriptorRelationshipPlan, UnclassifiedContentLayoutResult.Layout> {
        val sets = rows.read("content_set", listOf(text("setId", 36), text("rootId"), number("relationshipVersion")),
            "gameId=?", listOf(outcome.candidateGameId.toString()), 128)
        if (sets.size != count) invalid()
        var tracksRemaining = 4_096
        val relations = ArrayList<PlannedDescriptorRelationship>()
        val actualSets = ArrayList<UnclassifiedContentSetLayout>()
        for (set in sets) {
            if (UUID.fromString(set.text(0)).toString() != set.text(0) || set.text(1) != outcome.rootId) invalid()
            val members = rows.read("content_member", listOf(number("ordinal"), text("role", 32), text("documentIdentity"),
                text("relativeLocator", nullable = true), text("evidenceHash", 64)), "setId=?", listOf(set.text(0)), 65, "ordinal")
            if (members.size !in 2..65 || members.withIndex().any { it.value.int(0) != it.index }) invalid()
            val descriptor = members.first()
            if (descriptor.text(1) != "descriptor" || descriptor.optionalText(3) != null) invalid()
            val primary = members.drop(1).singleOrNull { it.text(1) == "primary_member" } ?: invalid()
            if (members.drop(1).any { it.text(1) !in listOf("primary_member", "member") || it.optionalText(3) == null }) invalid()
            val tracks = rows.read("content_track", listOf(number("ordinal"), number("memberOrdinal"), number("trackNumber"),
                text("mode", 32), number("indexFrames"), text("evidenceHash", 64)), "setId=?", listOf(set.text(0)), maxOf(1, tracksRemaining), "ordinal")
            tracksRemaining -= tracks.size
            if (tracksRemaining < 0 || set.number(2) != (if (tracks.isEmpty()) 1L else 2L)) invalid()
            relations += PlannedDescriptorRelationship(descriptor.text(2), descriptor.text(4), primary.text(2),
                members.drop(1).map { PlannedDescriptorMember(it.int(0) - 1, it.text(2), it.text(3), it.text(4)) },
                tracks.map { PlannedDescriptorTrack(it.int(0), it.int(1) - 1, it.int(2), it.text(3), it.number(4), it.text(5)) })
            actualSets += UnclassifiedContentSetLayout(UUID.fromString(set.text(0)), outcome.candidateGameId,
                members.map { UnclassifiedContentMemberLayout(it.int(0), it.text(1), it.text(2), it.optionalText(3), it.text(4)) },
                tracks.map { UnclassifiedContentTrackLayout(it.int(0), it.int(1), it.int(2), it.text(3), it.number(4), it.text(5)) })
        }
        val receipt = ScanPublicationReceipt(outcome.rootId, outcome.generationId, outcome.rootAvailabilityRevision, outcome.receiptRevision)
        val plan = DescriptorRelationshipPlan(receipt, relations.sortedBy { it.descriptorDocumentId }, if (count == 1) null else entry)
        val candidate = UnclassifiedLocalGameCandidate(outcome.candidateGameId, outcome.planDigest)
        if (UnclassifiedLocalGameIdentity.candidate(plan, outcome.provenanceRevision) != UnclassifiedLocalGameIdentityResult.Candidate(candidate)) invalid()
        val layout = UnclassifiedContentLayout.layout(candidate, plan, outcome.provenanceRevision) as? UnclassifiedContentLayoutResult.Layout ?: invalid()
        if (layout.sets.sortedBy { it.setId } != actualSets.sortedBy { it.setId }) invalid()
        return plan to layout
    }

    suspend fun side(rows: ObservedOutcomeRows, dependency: ObservedRootDependency,
        template: PlannedDescriptorRelationship): ObservedRelationshipEvidence {
        val ids = listOf(template.descriptorDocumentId) + template.members.map { it.documentId }
        val placeholders = ids.joinToString(",") { "?" }
        val observations = rows.read("scan_observation", listOf(text("generationId", 36), text("documentId"),
            text("parentDocumentId", nullable = true), text("mimeType", 256, true), text("displayName", 255, true),
            number("sizeBytes", true), number("lastModifiedMillis", true), number("flags", true)),
            "generationId=? AND documentId IN ($placeholders)", listOf(dependency.receipt.generationId.toString()) + ids, 65).map {
            ScanObservationRow(it.text(0), it.text(1), it.optionalText(2), it.optionalText(3), it.optionalText(4),
                it.optionalNumber(5), it.optionalNumber(6), it.optionalNumber(7))
        }
        if (observations.size != ids.size) invalid()
        val byId = observations.associateBy { it.documentId }
        val members = template.members.map { it.copy(evidenceHash = DescriptorMemberEvidence.hash(byId[it.documentId] ?: invalid())) }
        return ObservedRelationshipEvidence(dependency.receipt, dependency.root, template.copy(members = members), observations)
    }
}
