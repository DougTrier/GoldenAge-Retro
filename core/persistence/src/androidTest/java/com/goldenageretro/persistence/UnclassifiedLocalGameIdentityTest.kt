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
class UnclassifiedLocalGameIdentityTest {
    @Test fun exactEvidenceProducesStableUuidV5IndependentOfRelationshipDeclarationOrder() {
        val first = UnclassifiedLocalGameIdentity.candidate(plan(), 4)
        val reordered = UnclassifiedLocalGameIdentity.candidate(plan().copy(relationships = plan().relationships.reversed()), 4)

        assertEquals(first, reordered)
        val candidate = (first as UnclassifiedLocalGameIdentityResult.Candidate).value
        assertEquals(5, candidate.gameId.version())
        assertEquals(2, candidate.gameId.variant())
    }

    @Test fun changedEvidenceOrProvenanceCreatesANewOpaqueCandidate() {
        val exact = (UnclassifiedLocalGameIdentity.candidate(plan(), 4) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val changedEvidence = (UnclassifiedLocalGameIdentity.candidate(plan("new-track-hash"), 4) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val changedProvenance = (UnclassifiedLocalGameIdentity.candidate(plan(), 5) as UnclassifiedLocalGameIdentityResult.Candidate).value

        assertNotEquals(exact, changedEvidence)
        assertNotEquals(exact, changedProvenance)
    }

    @Test fun emptyOrMalformedEvidenceIsRefusedWithoutAnyAdmissionAttempt() {
        assertEquals(
            UnclassifiedLocalGameIdentityResult.InvalidEvidence,
            UnclassifiedLocalGameIdentity.candidate(plan().copy(relationships = emptyList()), 4),
        )
        assertEquals(
            UnclassifiedLocalGameIdentityResult.InvalidEvidence,
            UnclassifiedLocalGameIdentity.candidate(plan(), 0),
        )
    }

    private fun plan(trackHash: String = "track-hash"): DescriptorRelationshipPlan = DescriptorRelationshipPlan(
        ScanPublicationReceipt("root", UUID.fromString("00000000-0000-0000-0000-000000000117"), 4, 1),
        listOf(
            PlannedDescriptorRelationship("playlist", "playlist-hash", "disc-two", listOf(
                PlannedDescriptorMember(0, "disc-two", "disc-2.chd", "disc-two-hash"),
            )),
            PlannedDescriptorRelationship("cue", "cue-hash", "track", listOf(
                PlannedDescriptorMember(0, "track", "tracks/one.bin", trackHash),
            )),
        ),
    )
}
