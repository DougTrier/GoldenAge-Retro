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
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorProjectionShapeTest {
    private val receipt = ScanPublicationReceipt("root", UUID.randomUUID(), 1, 1)
    private val root = RootScopeObservation("root", 1, RootScopeDescriptor("personal", "fixture", "tree"))

    @Test fun multiDiscSetPreservesAllRelationshipsAndContainsEachCompleteDiscSubtree() {
        val parent = fixture("set", "set" to listOf("disc1", "disc2"), "disc1" to listOf("bin1"), "disc2" to listOf("bin2"))
        val shape = parent.ready()
        assertEquals(3, shape.descriptorCount)
        assertEquals(setOf("set", "disc1", "disc2", "bin1", "bin2"), shape.coveredDocumentIds())
        for (disc in listOf("disc1", "disc2")) {
            val child = parent.subtree(disc).ready()
            assertEquals(DescriptorProjectionRelation.Subordinate, shape.relationTo(child))
            assertEquals(DescriptorProjectionRelation.Independent, child.relationTo(shape))
        }
        assertEquals(DescriptorProjectionRelation.SameEntry, shape.relationTo(parent.ready()))
    }

    @Test fun nestedAndSharedChildrenRequireTheEntireExactSubtree() {
        val f = fixture("set", "set" to listOf("left", "right"), "left" to listOf("disc"), "right" to listOf("disc"), "disc" to listOf("bin"))
        val parent = f.ready(); val child = f.subtree("left")
        assertEquals(DescriptorProjectionRelation.Subordinate, parent.relationTo(child.ready()))
        val changed = child.copy(plan = child.plan.copy(relationships = child.plan.relationships.map {
            if (it.descriptorDocumentId == "disc") it.copy(descriptorEvidenceHash = hash("changed")) else it
        }))
        assertEquals(DescriptorProjectionRelation.Conflicting, parent.relationTo(changed.ready()))
        val truncated = child.copy(plan = child.plan.copy(relationships = child.plan.relationships.filter { it.descriptorDocumentId != "disc" }))
        assertEquals(DescriptorProjectionShapeResult.InvalidEvidence, truncated.build())
    }

    @Test fun unrelatedPlaylistsSharingFilesStayIndependentAndVariantsKeepDistinctKeys() {
        val shapes = listOf("USA", "Japan-Rev1", "Moemon-Hack").map { fixture(it, it to listOf("shared-bin")).ready() }
        for (a in shapes) for (b in shapes) if (a !== b) {
            assertNotEquals(a.key, b.key)
            assertEquals(DescriptorProjectionRelation.Independent, a.relationTo(b))
        }
    }

    @Test fun keyIgnoresScanReceiptRootChoiceAndLabelsButDoesNotConferCrossScopeOwnership() {
        val before = fixture("disc", "disc" to listOf("bin"))
        val renamed = before.copy(rows = before.rows.map { if (it.documentId == "disc") it.copy(displayName = "A renamed release.cue") else it })
        assertEquals(before.ready().key, renamed.ready().key)
        val nextReceipt = receipt.copy(generationId = UUID.randomUUID(), receiptRevision = 2)
        val next = fixture("disc", "disc" to listOf("bin"), scan = nextReceipt)
        assertEquals(before.ready().key, next.ready().key)
        assertNotEquals(candidate(before.plan), candidate(next.plan))
        assertEquals(DescriptorProjectionRelation.NeedsOwnership, before.ready().relationTo(next.ready()))
        val anotherRoot = next.copy(plan = next.plan.copy(receipt = nextReceipt.copy(rootId = "nested")), root = root.copy(rootId = "nested", descriptor = root.descriptor.copy(treeDocumentId = "nested-tree")))
        assertEquals(before.ready().key, anotherRoot.ready().key)
        assertEquals(DescriptorProjectionRelation.NeedsOwnership, before.ready().relationTo(anotherRoot.ready()))
        for (descriptor in listOf(root.descriptor.copy(androidProfile = "work"), root.descriptor.copy(providerAuthority = "other"))) {
            val changedNamespace = before.copy(root = root.copy(descriptor = descriptor))
            assertNotEquals(before.ready().key, changedNamespace.ready().key)
        }
    }

    @Test fun memberOrderingPrimaryChoiceTrackEvidenceAndSourceMetadataCannotBeIgnored() {
        val f = fixture("set", "set" to listOf("disc"), "disc" to listOf("a", "b"))
        val child = f.subtree("disc")
        val node = child.plan.relationships.single()
        val changedNodes = listOf(
            node.copy(primaryMemberDocumentId = "b"),
            node.copy(members = node.members.reversed().mapIndexed { index, member -> member.copy(ordinal = index) }),
            node.copy(tracks = listOf(PlannedDescriptorTrack(0, 0, 1, "AUDIO", 0, hash("track")))),
        )
        for (changed in changedNodes) assertEquals(DescriptorProjectionRelation.Conflicting,
            f.ready().relationTo(child.copy(plan = child.plan.copy(relationships = listOf(changed))).ready()))
        val metadata = child.copy(rows = child.rows.map { if (it.documentId == "disc") it.copy(lastModifiedMillis = 2) else it })
        assertEquals(DescriptorProjectionRelation.Conflicting, f.ready().relationTo(metadata.ready()))
    }

    @Test fun missingExtraDuplicateMixedGenerationAndForgedMemberEvidenceRefuse() {
        val f = fixture("disc", "disc" to listOf("bin"))
        val mutations = listOf(
            f.copy(rows = f.rows.dropLast(1)), f.copy(rows = f.rows + f.rows.last().copy(documentId = "extra")),
            f.copy(rows = f.rows + f.rows.last()), f.copy(rows = f.rows.map { it.copy(generationId = UUID.randomUUID().toString()) }),
            f.copy(rows = f.rows.map { if (it.documentId == "bin") it.copy(sizeBytes = 17) else it }),
            f.copy(root = root.copy(revision = 2)), f.copy(root = root.copy(descriptor = root.descriptor.copy(androidProfile = null))),
            f.copy(rows = f.rows.map { if (it.documentId == "disc") it.copy(displayName = "ordinary.txt") else it }),
        )
        for (invalid in mutations) assertEquals(DescriptorProjectionShapeResult.InvalidEvidence, invalid.build())
    }

    @Test fun undeclaredNestedDescriptorDisconnectedAndCyclicGraphsRefuse() {
        val f = fixture("disc", "disc" to listOf("bin"))
        val row = f.rows.single { it.documentId == "bin" }.copy(displayName = "nested.cue")
        val node = f.plan.relationships.single().let { it.copy(members = listOf(it.members.single().copy(evidenceHash = DescriptorMemberEvidence.hash(row)))) }
        assertEquals(DescriptorProjectionShapeResult.InvalidEvidence, f.copy(rows = f.rows.map { if (it.documentId == "bin") row else it },
            plan = f.plan.copy(relationships = listOf(node))).build())
        val nested = fixture("entry", "entry" to listOf("disc"), "disc" to listOf("bin"))
        assertEquals(DescriptorProjectionShapeResult.InvalidEvidence, nested.copy(plan = nested.plan.copy(entryDescriptorDocumentId = "disc")).build())
        assertEquals(DescriptorProjectionShapeResult.InvalidEvidence, nested.copy(plan = nested.plan.copy(relationships = nested.plan.relationships.map {
            if (it.descriptorDocumentId == "disc") it.copy(members = listOf(PlannedDescriptorMember(0, "entry", "entry.m3u", hash("cycle"))), primaryMemberDocumentId = "entry") else it
        })).build())
    }

    @Test fun shapeCopiesInputsAndReturnsDefensiveDocumentSet() {
        val f = fixture("disc", "disc" to listOf("bin"))
        val members = f.plan.relationships.single().members.toMutableList()
        val nodes = mutableListOf(f.plan.relationships.single().copy(members = members))
        val rows = f.rows.toMutableList()
        val shape = f.copy(plan = f.plan.copy(relationships = nodes), rows = rows).ready()
        members.clear(); nodes.clear(); rows.clear()
        (shape.coveredDocumentIds() as MutableSet<String>).clear()
        assertEquals(setOf("disc", "bin"), shape.coveredDocumentIds())
        assertEquals(DescriptorProjectionRelation.SameEntry, shape.relationTo(f.ready()))
    }

    @Test fun maximumNodeShapeIsAcceptedWhileOversizedHostileInputsRefuse() {
        val left = (0..62).map { "disc-$it" }; val right = (63..124).map { "disc-$it" }
        val edges = listOf("entry" to listOf("left", "right"), "left" to left, "right" to right) + (left + right).map { it to listOf("bin") }
        val f = fixture("entry", *edges.toTypedArray())
        assertEquals(128, f.ready().descriptorCount)
        assertEquals(DescriptorProjectionShapeResult.CapacityRefused, f.copy(plan = f.plan.copy(relationships = f.plan.relationships + f.plan.relationships.last())).build())
        assertEquals(DescriptorProjectionShapeResult.CapacityRefused, f.copy(rows = List(DescriptorClosurePlans.MAX_OBSERVATIONS + 1) { f.rows.first() }).build())
        val small = fixture("disc", "disc" to listOf("bin"))
        for (id in listOf("x".repeat(4097), "bad\u0000id", "bad\uD800id")) {
            val expected = if (id.length > 4096) DescriptorProjectionShapeResult.CapacityRefused else DescriptorProjectionShapeResult.InvalidEvidence
            assertEquals(expected, small.copy(root = root.copy(descriptor = root.descriptor.copy(treeDocumentId = id))).build())
        }
    }

    @Test fun crossGenerationSubtreeComparisonPreservesOwnershipBoundaryAndChecksEveryNode() {
        val parent=fixture("set","set" to listOf("disc"),"disc" to listOf("nested"),"nested" to listOf("bin"))
        val nextReceipt=receipt.copy(rootId="other-root",generationId=UUID.randomUUID())
        val child=fixture("disc","disc" to listOf("nested"),"nested" to listOf("bin"),scan=nextReceipt)
        assertEquals(DescriptorProjectionRelation.NeedsOwnership,parent.ready().relationTo(child.ready()))
        assertEquals(DescriptorProjectionRelation.Subordinate,parent.ready().structuralRelationTo(child.ready()))
        assertEquals(DescriptorProjectionRelation.Independent,child.ready().structuralRelationTo(parent.ready()))
        val changed=child.copy(plan=child.plan.copy(relationships=child.plan.relationships.map {
            if(it.descriptorDocumentId=="nested") it.copy(descriptorEvidenceHash=hash("changed")) else it
        }))
        assertEquals(DescriptorProjectionRelation.Conflicting,parent.ready().structuralRelationTo(changed.ready()))
        val metadata=child.copy(rows=child.rows.map { if(it.documentId=="disc") it.copy(lastModifiedMillis=7) else it })
        assertEquals(DescriptorProjectionRelation.Conflicting,parent.ready().structuralRelationTo(metadata.ready()))
        val namespace=child.copy(root=child.root.copy(descriptor=child.root.descriptor.copy(androidProfile="work")))
        assertEquals(DescriptorProjectionRelation.NeedsOwnership,parent.ready().structuralRelationTo(namespace.ready()))
    }

    private data class Fixture(val root: RootScopeObservation, val plan: DescriptorRelationshipPlan, val rows: List<ScanObservationRow>) {
        fun build() = DescriptorProjectionShape.build(root, plan, rows)
        fun ready(): DescriptorProjectionShape {
            val result = build(); assertTrue(result.toString(), result is DescriptorProjectionShapeResult.Ready)
            return (result as DescriptorProjectionShapeResult.Ready).shape
        }
        fun subtree(entry: String): Fixture {
            val byId = plan.relationships.associateBy { it.descriptorDocumentId }
            val kept = linkedSetOf<String>()
            fun visit(id: String) { if (!kept.add(id)) return; byId.getValue(id).members.filter { it.documentId in byId }.forEach { visit(it.documentId) } }
            visit(entry)
            val nodes = plan.relationships.filter { it.descriptorDocumentId in kept }
            val ids = kept + nodes.flatMap { it.members.map { member -> member.documentId } }
            return copy(plan = plan.copy(relationships = nodes, entryDescriptorDocumentId = entry.takeIf { nodes.size > 1 }), rows = rows.filter { it.documentId in ids })
        }
    }
    private fun fixture(entry: String, vararg edges: Pair<String, List<String>>, scan: ScanPublicationReceipt = receipt): Fixture {
        val descriptors = edges.map { it.first }.toSet()
        val ids = descriptors + edges.flatMap { it.second }
        val rows = ids.map { id -> ScanObservationRow(scan.generationId.toString(), id, "folder", "application/octet-stream",
            "$id.${if (id in descriptors) "cue" else "bin"}", 64, 1, 0) }
        val byId = rows.associateBy { it.documentId }
        val declarations = edges.map { (id, members) -> DescriptorRelationshipDeclaration(id, hash(id), members.first(), members.map {
            DescriptorMemberDeclaration(it, byId.getValue(it).displayName!!, DescriptorMemberEvidence.hash(byId.getValue(it)))
        }) }
        val planned = DescriptorClosurePlanner(scan, rows).plan(entry, declarations)
        assertTrue(planned.toString(), planned is DescriptorRelationshipPlanResult.Planned)
        return Fixture(root.copy(rootId = scan.rootId, revision = scan.rootAvailabilityRevision), (planned as DescriptorRelationshipPlanResult.Planned).plan, rows)
    }
    private fun candidate(plan: DescriptorRelationshipPlan) = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
    private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
}
