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
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorRelationshipPlanTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000117")
    private val receipt = ScanPublicationReceipt("root", generation, 4, 1)

    @Test fun admittedDeclarationsPreserveOrderedMemberEvidenceAndSortRelationshipsDeterministically() {
        val planner = DescriptorRelationshipPlanner(receipt, observations("playlist", "disc-two", "cue", "track-one", "track-two"))
        val result = planner.plan(listOf(
            declaration("playlist", "disc-two", member("disc-two", "disc-2.chd", "disc-two-hash")),
            declaration("cue", "track-one", member("track-one", "tracks/one.bin", "one-hash"), member("track-two", "tracks/two.bin", "two-hash")),
        ))

        assertEquals(DescriptorRelationshipPlanResult.Planned(DescriptorRelationshipPlan(receipt, listOf(
            PlannedDescriptorRelationship("cue", "cue-hash", "track-one", listOf(
                PlannedDescriptorMember(0, "track-one", "tracks/one.bin", "one-hash"),
                PlannedDescriptorMember(1, "track-two", "tracks/two.bin", "two-hash"),
            )),
            PlannedDescriptorRelationship("playlist", "playlist-hash", "disc-two", listOf(
                PlannedDescriptorMember(0, "disc-two", "disc-2.chd", "disc-two-hash"),
            )),
        ))), result)
    }

    @Test fun missingEscapingOrSharedMembersAreRejectedBeforeAnyRelationshipPlan() {
        assertEquals(
            DescriptorRelationshipPlanResult.Rejected(DescriptorRelationshipPlanRejection.MissingMember),
            DescriptorRelationshipPlanner(receipt, observations("cue")).plan(listOf(declaration("cue", "missing", member("missing", "track.bin", "hash")))),
        )
        assertEquals(
            DescriptorRelationshipPlanResult.Rejected(DescriptorRelationshipPlanRejection.EscapingMemberLocator),
            DescriptorRelationshipPlanner(receipt, observations("cue", "track")).plan(listOf(declaration("cue", "track", member("track", "../track.bin", "hash")))),
        )
        assertEquals(
            DescriptorRelationshipPlanResult.Rejected(DescriptorRelationshipPlanRejection.AmbiguousMember),
            DescriptorRelationshipPlanner(receipt, observations("cue-one", "cue-two", "track")).plan(listOf(
                declaration("cue-one", "track", member("track", "track.bin", "hash-one")),
                declaration("cue-two", "track", member("track", "track.bin", "hash-two")),
            )),
        )
    }

    @Test fun observationsFromAnotherGenerationOrWithoutAPrimaryMemberAreRejected() {
        assertEquals(
            DescriptorRelationshipPlanResult.Rejected(DescriptorRelationshipPlanRejection.InvalidObservation),
            DescriptorRelationshipPlanner(receipt, listOf(ScanObservationRow("other-generation", "cue", null, null, null, null, null, null))).plan(emptyList()),
        )
        assertEquals(
            DescriptorRelationshipPlanResult.Rejected(DescriptorRelationshipPlanRejection.MissingPrimaryMember),
            DescriptorRelationshipPlanner(receipt, observations("cue", "track")).plan(listOf(declaration("cue", "other", member("track", "track.bin", "hash")))),
        )
    }

    private fun observations(vararg documentIds: String) = documentIds.map {
        ScanObservationRow(generation.toString(), it, null, null, null, null, null, null)
    }

    private fun declaration(descriptor: String, primary: String, vararg members: DescriptorMemberDeclaration) =
        DescriptorRelationshipDeclaration(descriptor, "$descriptor-hash", primary, members.toList())

    private fun member(documentId: String, locator: String, hash: String) = DescriptorMemberDeclaration(documentId, locator, hash)
}
