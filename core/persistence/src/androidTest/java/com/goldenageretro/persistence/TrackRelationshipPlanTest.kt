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
class TrackRelationshipPlanTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000126")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)

    @Test fun tracksPreserveRepeatedFileReferencesAndChangeCandidateIdentity() {
        val tracked = plan(listOf(
            DescriptorTrackDeclaration("bin", 1, "MODE1/2352", 0, "track-one-hash"),
            DescriptorTrackDeclaration("bin", 2, "AUDIO", 150, "track-two-hash"),
        ))
        val untracked = plan(emptyList())

        assertEquals(
            DescriptorRelationshipPlanResult.Planned(DescriptorRelationshipPlan(receipt, listOf(
                PlannedDescriptorRelationship("cue", "cue-hash", "bin", listOf(
                    PlannedDescriptorMember(0, "bin", "discs/game.bin", "bin-hash"),
                ), listOf(
                    PlannedDescriptorTrack(0, 0, 1, "MODE1/2352", 0, "track-one-hash"),
                    PlannedDescriptorTrack(1, 0, 2, "AUDIO", 150, "track-two-hash"),
                )),
            ))),
            tracked,
        )
        val trackedPlan = (tracked as DescriptorRelationshipPlanResult.Planned).plan
        val untrackedPlan = (untracked as DescriptorRelationshipPlanResult.Planned).plan
        val trackedCandidate = (UnclassifiedLocalGameIdentity.candidate(trackedPlan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val untrackedCandidate = (UnclassifiedLocalGameIdentity.candidate(untrackedPlan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
        assertNotEquals(untrackedCandidate, trackedCandidate)
        assertEquals(
            UnclassifiedContentLayoutResult.Layout(listOf(UnclassifiedContentSetLayout(
                UnclassifiedLocalGameIdentity.contentSetId(trackedCandidate, trackedPlan.relationships.single()), trackedCandidate.gameId,
                listOf(
                    UnclassifiedContentMemberLayout(0, "descriptor", "cue", null, "cue-hash"),
                    UnclassifiedContentMemberLayout(1, "primary_member", "bin", "discs/game.bin", "bin-hash"),
                ),
                listOf(
                    UnclassifiedContentTrackLayout(0, 1, 1, "MODE1/2352", 0, "track-one-hash"),
                    UnclassifiedContentTrackLayout(1, 1, 2, "AUDIO", 150, "track-two-hash"),
                ),
            ))),
            UnclassifiedContentLayout.layout(trackedCandidate, trackedPlan, 1),
        )
    }

    @Test fun malformedAndOverCapacityTrackEvidenceIsRefusedBeforeAnyPlan() {
        assertEquals(
            DescriptorRelationshipPlanResult.Rejected(DescriptorRelationshipPlanRejection.InvalidDescriptor),
            plan(listOf(
                DescriptorTrackDeclaration("bin", 1, "AUDIO", 0, "one"),
                DescriptorTrackDeclaration("bin", 1, "AUDIO", 150, "two"),
            )),
        )
        assertEquals(
            DescriptorRelationshipPlanResult.Rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded),
            plan((1..4_097).map { DescriptorTrackDeclaration("bin", it, "AUDIO", 0, "hash-$it") }),
        )
    }

    private fun plan(tracks: List<DescriptorTrackDeclaration>) = DescriptorRelationshipPlanner(receipt, listOf(
        ScanObservationRow(generation.toString(), "cue", null, null, null, null, null, null),
        ScanObservationRow(generation.toString(), "bin", null, null, null, null, null, null),
    )).plan(listOf(DescriptorRelationshipDeclaration(
        "cue", "cue-hash", "bin", listOf(DescriptorMemberDeclaration("bin", "discs/game.bin", "bin-hash")), tracks,
    )))
}
