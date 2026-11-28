/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UnclassifiedContentLayoutTest {
    @Test fun preservesEveryDescriptorAndOrderedPrimaryMemberRelationship() {
        val plan = plan()
        val candidate = candidate(plan)

        val result = UnclassifiedContentLayout.layout(candidate, plan, 4)

        assertEquals(
            UnclassifiedContentLayoutResult.Layout(listOf(
                UnclassifiedContentSetLayout(
                    UnclassifiedLocalGameIdentity.contentSetId(candidate, plan.relationships[1]), candidate.gameId, listOf(
                        UnclassifiedContentMemberLayout(0, "descriptor", "cue", null, "cue-hash"),
                        UnclassifiedContentMemberLayout(1, "primary_member", "track-one", "tracks/one.bin", "one-hash"),
                        UnclassifiedContentMemberLayout(2, "member", "track-two", "tracks/two.bin", "two-hash"),
                    ),
                ),
                UnclassifiedContentSetLayout(
                    UnclassifiedLocalGameIdentity.contentSetId(candidate, plan.relationships[0]), candidate.gameId, listOf(
                        UnclassifiedContentMemberLayout(0, "descriptor", "playlist", null, "playlist-hash"),
                        UnclassifiedContentMemberLayout(1, "primary_member", "disc-two", "disc-2.chd", "disc-two-hash"),
                    ),
                ),
            )),
            result,
        )
    }

    @Test fun deterministicSetIdsAndOrderingDoNotFollowDeclarationOrder() {
        val original = plan()
        val reordered = original.copy(relationships = original.relationships.reversed())
        val originalLayout = UnclassifiedContentLayout.layout(candidate(original), original, 4)
        val reorderedLayout = UnclassifiedContentLayout.layout(candidate(reordered), reordered, 4)

        assertEquals(originalLayout, reorderedLayout)
    }

    @Test fun candidateOrEvidenceMismatchIsRefusedWithoutDurableAdmission() {
        val exact = plan()
        val candidate = candidate(exact)
        val changed = exact.copy(relationships = exact.relationships.map { relationship ->
            if (relationship.descriptorDocumentId == "cue") relationship.copy(descriptorEvidenceHash = "changed") else relationship
        })

        assertEquals(UnclassifiedContentLayoutResult.InvalidEvidence, UnclassifiedContentLayout.layout(candidate, changed, 4))
        assertNotEquals(candidate(exact), candidate(changed))
    }

    private fun candidate(plan: DescriptorRelationshipPlan): UnclassifiedLocalGameCandidate =
        (UnclassifiedLocalGameIdentity.candidate(plan, 4) as UnclassifiedLocalGameIdentityResult.Candidate).value

    private fun plan(): DescriptorRelationshipPlan = DescriptorRelationshipPlan(
        ScanPublicationReceipt("root", UUID.fromString("00000000-0000-0000-0000-000000000117"), 4, 1),
        listOf(
            PlannedDescriptorRelationship("playlist", "playlist-hash", "disc-two", listOf(
                PlannedDescriptorMember(0, "disc-two", "disc-2.chd", "disc-two-hash"),
            )),
            PlannedDescriptorRelationship("cue", "cue-hash", "track-one", listOf(
                PlannedDescriptorMember(0, "track-one", "tracks/one.bin", "one-hash"),
                PlannedDescriptorMember(1, "track-two", "tracks/two.bin", "two-hash"),
            )),
        ),
    )
}
