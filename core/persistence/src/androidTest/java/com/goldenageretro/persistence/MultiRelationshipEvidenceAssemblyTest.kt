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
class MultiRelationshipEvidenceAssemblyTest {
    @Test fun completeCanonicalGroupsPreserveSelectedOwner() {
        val plan = plan()
        val sets = sets(plan, competitorForCue = true)

        assertEquals(
            MultiRelationshipEvidenceAssemblyResult.Accepted(sets),
            MultiRelationshipEvidenceAssembly.assemble(plan, sets),
        )
    }

    @Test fun missingExtraneousDuplicateAndCapacityGroupsRefuse() {
        val plan = plan()
        val complete = sets(plan, competitorForCue = true)
        val duplicatePair = complete.map { set ->
            set.copy(competitors = listOf(competitor(set.descriptorDocumentId, set.relationshipFingerprint)))
        }
        val capacity = complete.mapIndexed { index, set ->
            if (index == 0) set.copy(competitors = List(17) { competitor(set.descriptorDocumentId, set.relationshipFingerprint, "root-$it") }) else set
        }

        assertEquals(MultiRelationshipEvidenceAssemblyResult.EvidenceIneligible,
            MultiRelationshipEvidenceAssembly.assemble(plan, complete.drop(1)))
        assertEquals(MultiRelationshipEvidenceAssemblyResult.EvidenceIneligible,
            MultiRelationshipEvidenceAssembly.assemble(plan, complete + complete.first()))
        assertEquals(MultiRelationshipEvidenceAssemblyResult.EvidenceIneligible,
            MultiRelationshipEvidenceAssembly.assemble(plan, duplicatePair))
        assertEquals(MultiRelationshipEvidenceAssemblyResult.CapacityRefused,
            MultiRelationshipEvidenceAssembly.assemble(plan, capacity))
    }

    private fun sets(plan: DescriptorRelationshipPlan, competitorForCue: Boolean): List<RelationshipCompetitorSet> =
        plan.relationships.map { relationship ->
            val fingerprint = RelationshipCompetitorAggregation.fingerprint(relationship)
            RelationshipCompetitorSet(
                plan.receipt,
                relationship.descriptorDocumentId,
                fingerprint,
                true,
                if (competitorForCue && relationship.descriptorDocumentId == "cue") {
                    listOf(competitor(relationship.descriptorDocumentId, fingerprint))
                } else emptyList(),
            )
        }

    private fun competitor(descriptor: String, fingerprint: String, rootId: String = "parent") = RelationshipCompetitor(
        ScanPublicationReceipt(rootId, UUID.fromString("00000000-0000-0000-0000-000000000142"), 5, 1),
        descriptor,
        fingerprint,
        RootScopeCurrentProof(
            RootScopeProof("child", rootId, RootScopeRelation.SecondContainsFirst, RootScopeProofKind.ProviderValidated, 1),
            4,
            5,
        ),
    )

    private fun plan() = DescriptorRelationshipPlan(
        ScanPublicationReceipt("child", UUID.fromString("00000000-0000-0000-0000-000000000141"), 4, 1),
        listOf(
            PlannedDescriptorRelationship("cue", "cue-hash", "track", listOf(PlannedDescriptorMember(0, "track", "track.bin", "track-hash"))),
            PlannedDescriptorRelationship("playlist", "playlist-hash", "disc", listOf(PlannedDescriptorMember(0, "disc", "disc.chd", "disc-hash"))),
        ),
    )
}
