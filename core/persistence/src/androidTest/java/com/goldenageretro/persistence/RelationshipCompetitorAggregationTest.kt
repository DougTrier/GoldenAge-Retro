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
class RelationshipCompetitorAggregationTest {
    @Test fun completeEmptyCoverageDirectlySelectsTheExactReceiptRoot() {
        val plan = plan()
        val result = RelationshipCompetitorAggregation.aggregate(plan, sets(plan) { relationship, fingerprint ->
            RelationshipCompetitorSet(plan.receipt, relationship.descriptorDocumentId, fingerprint, true, emptyList())
        })

        assertEquals(
            RelationshipCompetitorAggregationResult.Accepted(mapOf("cue" to "child", "playlist" to "child")),
            result,
        )
    }

    @Test fun currentProviderProofSelectingCandidateAllowsACompetitor() {
        val plan = plan()
        val competitorReceipt = ScanPublicationReceipt("parent", UUID.fromString("00000000-0000-0000-0000-000000000118"), 5, 2)
        val result = RelationshipCompetitorAggregation.aggregate(plan, sets(plan) { relationship, fingerprint ->
            val competitor = if (relationship.descriptorDocumentId == "cue") RelationshipCompetitor(
                competitorReceipt,
                "cue",
                fingerprint,
                RootScopeCurrentProof(
                    RootScopeProof("child", "parent", RootScopeRelation.SecondContainsFirst, RootScopeProofKind.ProviderValidated, 3),
                    4,
                    5,
                ),
            ) else null
            RelationshipCompetitorSet(plan.receipt, relationship.descriptorDocumentId, fingerprint, true, listOfNotNull(competitor))
        })

        assertEquals(
            RelationshipCompetitorAggregationResult.Accepted(mapOf("cue" to "child", "playlist" to "child")),
            result,
        )
    }

    @Test fun incompleteWrongDuplicateMissingAndCapacityCompetitorEvidenceIsRefused() {
        val plan = plan()
        val incomplete = RelationshipCompetitorAggregation.aggregate(plan, sets(plan) { relationship, fingerprint ->
            RelationshipCompetitorSet(plan.receipt, relationship.descriptorDocumentId, fingerprint, relationship.descriptorDocumentId != "cue", emptyList())
        })
        val wrongOwner = RelationshipCompetitorAggregation.aggregate(plan, sets(plan) { relationship, fingerprint ->
            val competitor = if (relationship.descriptorDocumentId == "cue") RelationshipCompetitor(
                ScanPublicationReceipt("parent", UUID.fromString("00000000-0000-0000-0000-000000000118"), 5, 2), "cue", fingerprint,
                RootScopeCurrentProof(RootScopeProof("child", "parent", RootScopeRelation.FirstContainsSecond, RootScopeProofKind.ProviderValidated, 3), 4, 5),
            ) else null
            RelationshipCompetitorSet(plan.receipt, relationship.descriptorDocumentId, fingerprint, true, listOfNotNull(competitor))
        })
        val duplicate = RelationshipCompetitorAggregation.aggregate(plan, sets(plan) { relationship, fingerprint ->
            val competitor = competitor(fingerprint)
            RelationshipCompetitorSet(plan.receipt, relationship.descriptorDocumentId, fingerprint, true,
                if (relationship.descriptorDocumentId == "cue") listOf(competitor, competitor) else emptyList())
        })
        val missing = RelationshipCompetitorAggregation.aggregate(plan, sets(plan) { relationship, fingerprint ->
            RelationshipCompetitorSet(plan.receipt, relationship.descriptorDocumentId, fingerprint, true, emptyList())
        }.drop(1))
        val capacity = RelationshipCompetitorAggregation.aggregate(plan, sets(plan) { relationship, fingerprint ->
            RelationshipCompetitorSet(plan.receipt, relationship.descriptorDocumentId, fingerprint, true,
                if (relationship.descriptorDocumentId == "cue") List(17) { competitor(fingerprint) } else emptyList())
        })

        assertEquals(RelationshipCompetitorAggregationResult.EvidenceIneligible, incomplete)
        assertEquals(RelationshipCompetitorAggregationResult.OwnershipIneligible, wrongOwner)
        assertEquals(RelationshipCompetitorAggregationResult.OwnershipIneligible, duplicate)
        assertEquals(RelationshipCompetitorAggregationResult.EvidenceIneligible, missing)
        assertEquals(RelationshipCompetitorAggregationResult.CapacityRefused, capacity)
    }

    private fun competitor(fingerprint: String) = RelationshipCompetitor(
        ScanPublicationReceipt("parent", UUID.fromString("00000000-0000-0000-0000-000000000118"), 5, 2), "cue", fingerprint,
        RootScopeCurrentProof(RootScopeProof("child", "parent", RootScopeRelation.SecondContainsFirst, RootScopeProofKind.ProviderValidated, 3), 4, 5),
    )

    private fun sets(plan: DescriptorRelationshipPlan, build: (PlannedDescriptorRelationship, String) -> RelationshipCompetitorSet): List<RelationshipCompetitorSet> =
        plan.relationships.map { build(it, RelationshipCompetitorAggregation.fingerprint(it)) }

    private fun plan(): DescriptorRelationshipPlan = DescriptorRelationshipPlan(
        ScanPublicationReceipt("child", UUID.fromString("00000000-0000-0000-0000-000000000117"), 4, 1),
        listOf(
            PlannedDescriptorRelationship("cue", "cue-hash", "track", listOf(
                PlannedDescriptorMember(0, "track", "tracks/one.bin", "track-hash"),
            )),
            PlannedDescriptorRelationship("playlist", "playlist-hash", "disc", listOf(
                PlannedDescriptorMember(0, "disc", "disc.chd", "disc-hash"),
            )),
        ),
    )
}
