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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorClosurePlanTest {
    private val receipt = ScanPublicationReceipt("root", UUID.fromString("00000000-0000-0000-0000-000000000130"), 1, 1)

    @Test fun singletonRetainsCurrentLegacyGoldenIdentityAndLayout() {
        val nodes = listOf(node("entry", "bin"))
        val observed = observations(nodes)
        val legacy = (DescriptorRelationshipPlanner(receipt, observed).plan(nodes) as DescriptorRelationshipPlanResult.Planned).plan
        val closure = planned(nodes)
        assertEquals(legacy, closure)
        assertNull(closure.entryDescriptorDocumentId)
        val candidate = candidate(closure)
        assertEquals("350ba5f25aef14dd32439b29889e394c9ec73f6b74799e8e856e3aa7e64f2ab6", candidate.planDigest)
        assertEquals(UUID.fromString("5ac0bbc3-cf63-51e2-aeb7-eebf024b769e"), candidate.gameId)
        assertEquals(UnclassifiedContentLayout.layout(candidate, legacy, 1), UnclassifiedContentLayout.layout(candidate, closure, 1))
    }

    @Test fun playlistCueTracksAndChildRelationshipsRemainSeparateAndDeterministic() {
        val nodes = listOf(node("entry", "cue"), node("cue", "bin").copy(tracks = listOf(
            DescriptorTrackDeclaration("bin", 1, "MODE1/2352", 0, "track-one"),
            DescriptorTrackDeclaration("bin", 2, "AUDIO", 150, "track-two"),
        )))
        val plan = planned(nodes)
        assertEquals("entry", plan.entryDescriptorDocumentId)
        assertEquals(plan, planned(nodes.reversed(), observed = observations(nodes).reversed()))
        val candidate = candidate(plan)
        val layout = UnclassifiedContentLayout.layout(candidate, plan, 1) as UnclassifiedContentLayoutResult.Layout
        assertEquals(2, layout.sets.size)
        val cue = layout.sets.single { it.members.first().documentIdentity == "cue" }
        assertEquals(listOf("cue", "bin"), cue.members.map { it.documentIdentity })
        assertEquals(listOf(1, 1), cue.tracks.map { it.memberOrdinal })
        assertEquals(listOf(0L, 150L), cue.tracks.map { it.indexFrames })
        assertEquals(listOf("entry", "cue"), layout.sets.single { it.members.first().documentIdentity == "entry" }.members.map { it.documentIdentity })
        val changed = nodes.map { if (it.descriptorDocumentId == "cue") it.copy(tracks = it.tracks.map { track -> track.copy(indexFrames = track.indexFrames + 1) }) else it }
        assertNotEquals(candidate, candidate(planned(changed)))
        assertNotEquals(candidate, (UnclassifiedLocalGameIdentity.candidate(plan, 2) as UnclassifiedLocalGameIdentityResult.Candidate).value)
        assertEquals(UnclassifiedLocalGameIdentityResult.InvalidEvidence, UnclassifiedLocalGameIdentity.candidate(plan.copy(entryDescriptorDocumentId = "cue"), 1))
        assertEquals(UnclassifiedLocalGameIdentityResult.InvalidEvidence, UnclassifiedLocalGameIdentity.candidate(plan.copy(entryDescriptorDocumentId = null), 1))
    }

    @Test fun diamondAllowsExactSharedChildAndFileButPreservesMemberOrder() {
        val nodes = listOf(node("entry", "left", "right"), node("left", "child", "bin"), node("right", "child", "bin"), node("child", "bin"))
        val plan = planned(nodes)
        assertEquals(4, plan.relationships.size)
        val reordered = nodes.map { if (it.descriptorDocumentId == "entry") it.copy(members = it.members.reversed()) else it }
        assertNotEquals(candidate(plan), candidate(planned(reordered)))
        val conflicting = nodes.map { if (it.descriptorDocumentId == "right") it.copy(members = it.members.map { m -> if (m.documentId == "bin") m.copy(evidenceHash = "changed") else m }) else it }
        rejected(DescriptorRelationshipPlanRejection.ConflictingMemberEvidence, conflicting)
    }

    @Test fun missingChildDisconnectedNodeCyclesAndWithinNodeDuplicatesRefuse() {
        val nodes = listOf(node("entry", "cue"), node("cue", "bin"))
        rejected(DescriptorRelationshipPlanRejection.IncompleteDescriptorClosure, nodes.take(1), observations(nodes))
        rejected(DescriptorRelationshipPlanRejection.DisconnectedDescriptorClosure, nodes + node("other", "other-bin"))
        rejected(DescriptorRelationshipPlanRejection.DescriptorCycle, listOf(node("entry", "cue"), node("cue", "entry")))
        rejected(DescriptorRelationshipPlanRejection.AmbiguousMember, listOf(node("entry", "cue", "cue"), node("cue", "bin")))
        rejected(DescriptorRelationshipPlanRejection.DuplicateDescriptor, nodes + nodes.last())
        rejected(DescriptorRelationshipPlanRejection.IncompleteDescriptorClosure, nodes, entry = "missing")
    }

    @Test fun depthEightPassesAndNineRefusesIncludingCachedSharedChildHeight() {
        assertEquals(8, planned(chain(8)).relationships.size)
        rejected(DescriptorRelationshipPlanRejection.ClosureDepthExceeded, chain(9))
        // Visit shared and its tail first, then reach that cached subtree through a much longer branch.
        val nodes = listOf(node("entry", "shared", "branch1"), node("shared", "tail"), node("tail", "bin")) +
            (1..6).map { node("branch$it", if (it == 6) "shared" else "branch${it + 1}") }
        rejected(DescriptorRelationshipPlanRejection.ClosureDepthExceeded, nodes)
    }

    @Test fun staleDuplicateMissingDirectoryAndUnsupportedDescriptorObservationsRefuse() {
        val nodes = listOf(node("entry", "cue"), node("cue", "bin"))
        val observed = observations(nodes)
        rejected(DescriptorRelationshipPlanRejection.InvalidObservation, nodes, observed.map { it.copy(generationId = UUID.randomUUID().toString()) })
        rejected(DescriptorRelationshipPlanRejection.DuplicateObservation, nodes, observed + observed.last())
        rejected(DescriptorRelationshipPlanRejection.MissingMember, nodes, observed.filter { it.documentId != "bin" })
        rejected(DescriptorRelationshipPlanRejection.InvalidObservation, nodes, observed.map { if (it.documentId == "bin") it.copy(mimeType = "vnd.android.document/directory") else it })
        for (name in listOf("cue.txt", " cue.cue", "cue.cue ", "cue/child.cue")) {
            rejected(DescriptorRelationshipPlanRejection.InvalidDescriptor, nodes, observed.map { if (it.documentId == "cue") it.copy(displayName = name) else it })
        }
        rejected(DescriptorRelationshipPlanRejection.InvalidDescriptor, nodes, observed.map { if (it.documentId == "cue") it.copy(sizeBytes = 1_048_577) else it })
    }

    @Test fun maximumNodesMembersTracksAndObservationsHaveExplicitBoundaries() {
        val children = (1..127).map { "child$it" }
        val nodes = listOf(node("entry", *children.take(64).toTypedArray())) + children.mapIndexed { index, id ->
            when (index) {
                0 -> node(id, *children.drop(64).toTypedArray())
                else -> node(id, "bin")
            }
        }
        assertEquals(128, planned(nodes).relationships.size)
        rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded, nodes + node("extra", "bin"))
        rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded, listOf(node("entry", *(1..65).map { "bin$it" }.toTypedArray())))
        val tracked = listOf(node("entry", "cue"), node("cue", "bin").copy(tracks = (1..4096).map { DescriptorTrackDeclaration("bin", it, "AUDIO", it.toLong(), "hash-$it") }))
        assertEquals(4096, planned(tracked).relationships.single { it.descriptorDocumentId == "cue" }.tracks.size)
        rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded, tracked.map { if (it.tracks.isEmpty()) it.copy(tracks = listOf(DescriptorTrackDeclaration("cue", 1, "AUDIO", 0, "one"))) else it })
        val minimal = listOf(node("entry", "bin"))
        val observed = observations(minimal) + (1..8318).map { observation("unused$it", "file.dat") }
        assertEquals(1, planned(minimal, observed = observed).relationships.size)
        rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded, minimal, observed + observation("overflow", "file.dat"))
    }

    @Test fun unicodeAndLogicalEvidenceBoundsRefuseBeforeCanonicalExpansion() {
        for (id in listOf("x\u0000y", "x\uD800", "x\uDC00")) {
            val result = DescriptorClosurePlanner(receipt, observations(listOf(node("entry", id)))).plan("entry", listOf(node("entry", id)))
            assertTrue(result is DescriptorRelationshipPlanResult.Rejected)
        }
        val exact = "x".repeat(4096)
        assertEquals(exact, planned(listOf(node("entry", exact).copy(members = listOf(DescriptorMemberDeclaration(exact, "file.bin", "hash"))))).relationships.single().primaryMemberDocumentId)
        val unicode = "盤🎮"
        assertEquals(unicode, planned(listOf(node("entry", unicode))).relationships.single().primaryMemberDocumentId)
        val budget = DescriptorClosurePlans.StringBudget()
        repeat(682) { assertTrue(budget.text("x".repeat(4096))) }
        assertTrue(budget.text("x".repeat(2730)))
        assertFalse(budget.text("x")) // floor(8MiB / 3) UTF16 units, plus one.
        val huge = (1..800).map { observation("$it" + "x".repeat(4000), "file.dat") }
        rejected(DescriptorRelationshipPlanRejection.InvalidObservation, listOf(node("entry", "bin")), observations(listOf(node("entry", "bin"))) + huge)
        rejected(DescriptorRelationshipPlanRejection.BoundedInputExceeded, listOf(node("entry", "bin").copy(descriptorEvidenceHash = "h".repeat(257))))
    }

    @Test fun forgedStructureFailsIdentityAndLayoutAndEveryExistingProvenanceScopeRefusesNested() {
        val plan = planned(listOf(node("entry", "cue"), node("cue", "bin")))
        val candidate = candidate(plan)
        val cue = plan.relationships.single { it.descriptorDocumentId == "cue" }
        val mutations = listOf(
            plan.copy(entryDescriptorDocumentId = "missing"),
            plan.copy(relationships = listOf(cue)),
            plan.copy(relationships = plan.relationships + cue),
            plan.copy(relationships = plan.relationships.map { if (it == cue) it.copy(members = listOf(it.members.single().copy(ordinal = 8))) else it }),
            plan.copy(relationships = plan.relationships.map { if (it == cue) it.copy(members = listOf(it.members.single().copy(relativeLocator = "../bin"))) else it }),
            plan.copy(relationships = plan.relationships.map { if (it == cue) it.copy(tracks = listOf(PlannedDescriptorTrack(0, 2, 1, "AUDIO", 0, "hash"))) else it }),
        )
        for (invalid in mutations) {
            assertEquals(UnclassifiedLocalGameIdentityResult.InvalidEvidence, UnclassifiedLocalGameIdentity.candidate(invalid, 1))
            assertEquals(UnclassifiedContentLayoutResult.InvalidEvidence, UnclassifiedContentLayout.layout(candidate, invalid, 1))
        }
        for (scope in listOf(null, "entry", "cue")) {
            assertFalse(RootReconciliationProvenance(receipt.rootId, receipt.generationId, 1, 1, candidate.planDigest, 1, scope).matchesPlanScope(plan))
        }
    }

    private fun node(id: String, vararg members: String) = DescriptorRelationshipDeclaration(id, "content-$id", members.first(),
        members.map { DescriptorMemberDeclaration(it, "$it.dat", "metadata-$it") })
    private fun chain(size: Int) = (0 until size).map { index -> node(if (index == 0) "entry" else "child$index", if (index == size - 1) "bin" else "child${index + 1}") }
    private fun observation(id: String, name: String) = ScanObservationRow(receipt.generationId.toString(), id, null, "application/octet-stream", name, 64, 1, 0)
    private fun observations(nodes: List<DescriptorRelationshipDeclaration>): List<ScanObservationRow> {
        val ids = nodes.map { it.descriptorDocumentId }.toSet()
        return (ids + nodes.flatMap { it.members.map { member -> member.documentId } }).map { observation(it, if (it in ids) "$it.cue" else "file.bin") }
    }
    private fun planned(nodes: List<DescriptorRelationshipDeclaration>, entry: String = "entry", observed: List<ScanObservationRow> = observations(nodes)): DescriptorRelationshipPlan =
        (DescriptorClosurePlanner(receipt, observed).plan(entry, nodes) as DescriptorRelationshipPlanResult.Planned).plan
    private fun candidate(plan: DescriptorRelationshipPlan) = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
    private fun rejected(reason: DescriptorRelationshipPlanRejection, nodes: List<DescriptorRelationshipDeclaration>, observed: List<ScanObservationRow> = observations(nodes), entry: String = "entry") {
        assertEquals(DescriptorRelationshipPlanResult.Rejected(reason), DescriptorClosurePlanner(receipt, observed).plan(entry, nodes))
    }
}
