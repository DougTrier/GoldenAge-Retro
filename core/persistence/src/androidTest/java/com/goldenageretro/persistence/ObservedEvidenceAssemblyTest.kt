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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ObservedEvidenceAssemblyTest {
    private val stamp = ActionDiscoveryStamp(UUID(0, 10), ScanActionSnapshot(UUID(0, 11), 1, "ready", "z", 3), 3)
    private val candidate = evidence("a", 1)
    private val peer = evidence("b", 2)
    private val proof = RootScopeCurrentProof(RootScopeProof("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, 1), 1, 1)

    @Test fun actualParserGenerationsRemainDistinctWhileNormalizedEvidenceAgrees() {
        val scope = scope(candidate, peer)
        val before = candidate to peer
        assertEquals("e1d2faf8ca0767bcffc4452209e932989e143b2ceaeec406a602071565528743", ObservedEvidenceDigests.relationship(candidate))
        val output = accepted(plan(candidate), listOf(scope), listOf(proof))
        assertEquals("72bc6c7d7dd485217bab29382a00946c8acbad9f78736e2d58a3df5147b18042", output.fingerprint)
        assertEquals(2, output.roots.size)
        assertEquals(2, output.descriptors.size)
        assertEquals(1, output.proofs.size)
        assertEquals(output.descriptors[0].relationshipFingerprint, output.descriptors[1].relationshipFingerprint)
        assertNotEquals(candidate.relationship.members[0].evidenceHash, peer.relationship.members[0].evidenceHash)
        assertEquals(before, candidate to peer)
        assertEquals(output, accepted(plan(candidate), listOf(scope.copy(discovery = scope.discovery.copy(entries = scope.discovery.entries.reversed()),
            evidence = scope.evidence.reversed().map { it.copy(observations = it.observations.reversed()) })), listOf(proof)))
    }

    @Test fun soloCandidateNeedsNoFabricatedPeerOrProof() {
        val value = accepted(plan(candidate), listOf(scope(candidate)), emptyList())
        assertEquals(1, value.roots.size)
        assertTrue(value.proofs.isEmpty())
        assertEquals(ObservedEvidenceAssemblyResult.OwnershipIneligible, assemble(listOf(scope(candidate)), listOf(proof)))
    }

    @Test fun genericSourceCoverageCannotBeReencodedAsLegacyDescriptorAuthority() {
        val original=scope(candidate)
        val generic=original.copy(discovery=original.discovery.copy(evidenceRevision=0))
        assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible,assemble(listOf(generic),emptyList()))
        assertTrue(assemble(listOf(original),emptyList()) is ObservedEvidenceAssemblyResult.Accepted)
    }

    @Test fun completeNestedGraphReusesOneProofAcrossRelationships() {
        val (nestedPlan, scopes) = nested()
        val value = accepted(nestedPlan, scopes, listOf(proof))
        assertEquals(4, value.descriptors.size)
        assertEquals(1, value.proofs.size)
        assertEquals("playlist", value.entryDocumentId)
        assertTrue(value.explicitEntry)
        assertEquals(value, accepted(nestedPlan.copy(relationships = nestedPlan.relationships.reversed()), scopes.reversed(), listOf(proof)))
    }

    @Test fun entryOwnerCanRetainEquivalentChildRelationshipsOwnedThroughAnotherRoot() {
        val (nestedPlan, original) = nested()
        val scopes = original.map { if(it.discovery.documentId=="playlist") scope(it.evidence.first()) else it }
        val innerOwner = proof.copy(proof=proof.proof.copy(relation=RootScopeRelation.FirstContainsSecond))
        val actual = accepted(nestedPlan,scopes,listOf(innerOwner))
        assertEquals("a",actual.candidateRootId); assertEquals(3,actual.descriptors.size); assertEquals(listOf(innerOwner),actual.proofs)
        assertEquals(actual,accepted(nestedPlan.copy(relationships=nestedPlan.relationships.reversed()),scopes.reversed(),listOf(innerOwner)))
        // Once the entry itself competes, the outer candidate is still ineligible.
        assertEquals(ObservedEvidenceAssemblyResult.OwnershipIneligible,ObservedEvidenceAssemblies.assemble(nestedPlan,original,listOf(innerOwner)))
        for(bad in listOf(emptyList(),listOf(innerOwner.copy(firstAvailabilityRevision=2)),
            listOf(innerOwner.copy(proof=innerOwner.proof.copy(relation=RootScopeRelation.Disjoint))),
            listOf(innerOwner.copy(proof=innerOwner.proof.copy(proofKind=RootScopeProofKind.Unsupported))))) {
            assertEquals(ObservedEvidenceAssemblyResult.OwnershipIneligible,ObservedEvidenceAssemblies.assemble(nestedPlan,scopes,bad))
        }
    }

    @Test fun childOnlyProofCannotSubstituteAPeerToPeerEdgeForTheCandidateStar() {
        val (nestedPlan, original) = nested()
        val third=evidence("c",3)
        val scopes=original.map { if(it.discovery.documentId=="playlist") scope(it.evidence.first()) else scope(candidate,peer,third) }
        val ab=proof.copy(proof=proof.proof.copy(relation=RootScopeRelation.FirstContainsSecond))
        val ac=RootScopeCurrentProof(RootScopeProof("a","c",RootScopeRelation.FirstContainsSecond,RootScopeProofKind.ProviderValidated,1),1,1)
        val bc=ac.copy(proof=ac.proof.copy(firstRootId="b"))
        accepted(nestedPlan,scopes,listOf(ab,ac))
        assertEquals(ObservedEvidenceAssemblyResult.OwnershipIneligible,ObservedEvidenceAssemblies.assemble(nestedPlan,scopes,listOf(ab,bc)))
        assertEquals(ObservedEvidenceAssemblyResult.OwnershipIneligible,ObservedEvidenceAssemblies.assemble(nestedPlan,scopes,listOf(ab,ac,bc)))
    }

    @Test fun missingExtraDuplicateDiscoveryAndEvidenceCannotBecomeComplete() {
        val good = scope(candidate, peer)
        val malformed = listOf(
            good.copy(evidence = listOf(candidate)), good.copy(evidence = listOf(candidate, candidate)),
            good.copy(evidence = listOf(peer, peer)), good.copy(discovery = good.discovery.copy(entries = listOf(good.discovery.entries[0], good.discovery.entries[0]))),
            good.copy(discovery = good.discovery.copy(documentId = "other")),
            good.copy(discovery = good.discovery.copy(candidateReceipt = peer.receipt)),
            good.copy(discovery = good.discovery.copy(entries = emptyList()), evidence = emptyList()),
            good.copy(evidence = listOf(candidate, peer.copy(observations = peer.observations.dropLast(1)))),
        )
        malformed.forEach { assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, assemble(listOf(it))) }
        assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, assemble(listOf(good, good)))
    }

    @Test fun changedDescriptorDiscoveryCannotUseOldReaderEvidence() {
        val good = scope(candidate, peer)
        val changed = good.discovery.entries.last().let { it.copy(observation = it.observation.copy(lastModifiedMillis = 20)) }
        assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible,
            assemble(listOf(good.copy(discovery = good.discovery.copy(entries = listOf(good.discovery.entries.first(), changed))))))
    }

    @Test fun sourceMemberAndEveryTrackFactAffectNewFingerprint() {
        val fingerprint = ObservedEvidenceDigests.relationship(candidate)
        val relation = candidate.relationship
        val track = relation.tracks.single()
        val variants = listOf(relation.copy(descriptorEvidenceHash = "a".repeat(64)), relation.copy(tracks = emptyList()),
            relation.copy(tracks = listOf(track.copy(mode = "MODE1/2352"))), relation.copy(tracks = listOf(track.copy(indexFrames = 1))),
            relation.copy(tracks = listOf(track.copy(trackNumber = 2))), relation.copy(tracks = listOf(track.copy(evidenceHash = "b".repeat(64)))),
            relation.copy(members = listOf(relation.members.single().copy(relativeLocator = "sub/game.bin"))))
        variants.forEach {
            assertNotEquals(fingerprint, ObservedEvidenceDigests.relationship(candidate.copy(relationship = it)))
            val altered = peer.copy(relationship = it.copy(members = it.members.mapIndexed { i, m -> m.copy(evidenceHash = peer.relationship.members[i].evidenceHash) }))
            assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, assemble(listOf(scope(candidate, altered))))
        }
        val alteredRows = candidate.observations.map { if (it.documentId == "bin") it.copy(lastModifiedMillis = 99) else it }
        assertNotEquals(fingerprint, ObservedEvidenceDigests.relationship(candidate.copy(observations = alteredRows)))
        assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, assemble(listOf(scope(candidate,
            peer.copy(relationship = peer.relationship.copy(members = candidate.relationship.members))))))
    }

    @Test fun proofMissingExtraRepeatedUnknownStaleWrongOwnerAndWrongKindRefuse() {
        val invalid = listOf(emptyList(), listOf(proof, proof), listOf(proof.copy(firstAvailabilityRevision = 2)),
            listOf(proof.copy(proof = proof.proof.copy(proofRevision = 0))),
            listOf(proof.copy(proof = proof.proof.copy(firstRootId = "b", secondRootId = "a"))),
            listOf(proof.copy(proof = proof.proof.copy(relation = RootScopeRelation.FirstContainsSecond))),
            listOf(proof.copy(proof = proof.proof.copy(relation = RootScopeRelation.Disjoint))),
            listOf(proof.copy(proof = proof.proof.copy(relation = RootScopeRelation.Unknown))),
            listOf(proof.copy(proof = proof.proof.copy(proofKind = RootScopeProofKind.Unsupported))))
        invalid.forEach { assertEquals(ObservedEvidenceAssemblyResult.OwnershipIneligible, assemble(proofs = it)) }
        accepted(plan(candidate), listOf(scope(candidate, peer)), listOf(proof.copy(proof = proof.proof.copy(relation = RootScopeRelation.SecondContainsFirst))))
    }

    @Test fun namespacesAndDuplicateGenerationCannotGrantOwnership() {
        for (descriptor in listOf(peer.root.descriptor.copy(androidProfile = "another"), peer.root.descriptor.copy(providerAuthority = "another"))) {
            assertEquals(ObservedEvidenceAssemblyResult.OwnershipIneligible, assemble(listOf(scope(candidate, peer.copy(root = peer.root.copy(descriptor = descriptor))))))
        }
        val sameGeneration = evidence("b", 1)
        assertEquals(ObservedEvidenceAssemblyResult.OwnershipIneligible, assemble(listOf(scope(candidate, sameGeneration))))
    }

    @Test fun inconsistentStampsAndRootSnapshotsAcrossNodesRefuse() {
        val (nestedPlan, scopes) = nested()
        val last = scopes.last()
        val stamps = listOf(stamp.copy(ownerGeneration = UUID(0, 99)), stamp.copy(nextScanSequence = 4),
            stamp.copy(action = stamp.action.copy(revision = 4)), stamp.copy(action = stamp.action.copy(registryRevision = 2)))
        for (changed in stamps) {
            assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, ObservedEvidenceAssemblies.assemble(nestedPlan,
                listOf(scopes.first(), last.copy(discovery = last.discovery.copy(stamp = changed))), listOf(proof)))
        }
        val changedPeer = last.evidence.last().let { it.copy(root = it.root.copy(descriptor = it.root.descriptor.copy(treeDocumentId = "different"))) }
        assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, ObservedEvidenceAssemblies.assemble(nestedPlan,
            listOf(scopes.first(), scope(last.evidence.first(), changedPeer)), listOf(proof)))
    }

    @Test fun missingNestedPeerChildAndConflictingSharedMetadataRefuse() {
        val (nestedPlan, scopes) = nested()
        val cueScope = scopes.single { it.discovery.documentId == "cue" }
        val playlistScope = scopes.single { it.discovery.documentId == "playlist" }
        assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, ObservedEvidenceAssemblies.assemble(nestedPlan,
            listOf(scope(cueScope.evidence.first()), playlistScope), listOf(proof)))
        val wrongCue = cueScope.evidence.last().let { side -> side.copy(observations = side.observations.map {
            if (it.documentId == "cue") it.copy(lastModifiedMillis = 90) else it
        }) }
        assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, ObservedEvidenceAssemblies.assemble(nestedPlan,
            listOf(scope(cueScope.evidence.first(), wrongCue), playlistScope), listOf(proof)))
        assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, ObservedEvidenceAssemblies.assemble(nestedPlan.copy(entryDescriptorDocumentId = null), scopes, listOf(proof)))
    }

    @Test fun globalStringBudgetIsSharedAcrossOtherwiseValidPeers() {
        val tracks = (1..4096).map { candidate.relationship.tracks.single().copy(ordinal = it - 1, trackNumber = it, mode = "x".repeat(32)) }
        val left = candidate.copy(relationship = candidate.relationship.copy(tracks = tracks))
        val sides = (1..16).map { index -> evidence("peer$index", 100L + index).let { it.copy(relationship = it.relationship.copy(tracks = tracks)) } }
        val proofs = sides.map { RootScopeCurrentProof(proof.proof.copy(secondRootId = it.receipt.rootId), 1, 1) }
        assertEquals(ObservedEvidenceAssemblyResult.CapacityRefused,
            ObservedEvidenceAssemblies.assemble(plan(left), listOf(scope(left, *sides.toTypedArray())), proofs))
    }

    @Test fun perRelationshipPeerLimitHasExactBoundary() {
        val sides = (1..16).map { evidence("peer$it", 100L + it) }
        val proofs = sides.map { RootScopeCurrentProof(proof.proof.copy(secondRootId = it.receipt.rootId), 1, 1) }
        assertEquals(17, accepted(plan(candidate), listOf(scope(candidate, *sides.toTypedArray())), proofs).roots.size)
        assertEquals(ObservedEvidenceAssemblyResult.CapacityRefused, ObservedEvidenceAssemblies.assemble(plan(candidate),
            listOf(scope(candidate, *(sides + evidence("extra", 999)).toTypedArray())), proofs))
        assertEquals(ObservedEvidenceAssemblyResult.CapacityRefused, ObservedEvidenceAssemblies.assemble(plan(candidate), List(129) { scope(candidate) }, emptyList()))
        assertEquals(ObservedEvidenceAssemblyResult.CapacityRefused, assemble(proofs = List(129) { proof }))
    }

    @Test fun assemblyDigestBindsScopeRootReceiptAndProofRevision() {
        val good = accepted(plan(candidate), listOf(scope(candidate, peer)), listOf(proof))
        assertNotEquals(good.fingerprint, accepted(plan(candidate), listOf(scope(candidate, peer)), listOf(proof.copy(proof = proof.proof.copy(proofRevision = 2)))).fingerprint)
        val changes = listOf(good.copy(stamp = stamp.copy(nextScanSequence = 4)), good.copy(entryDocumentId = "other"),
            good.copy(roots = good.roots.map { it.copy(receipt = it.receipt.copy(receiptRevision = 2)) }),
            good.copy(descriptors = good.descriptors.dropLast(1)), good.copy(proofs = emptyList()))
        changes.forEach { assertNotEquals(good.fingerprint, ObservedEvidenceDigests.assembly(it)) }
    }

    @Test fun completedOwnershipCanBeAssembledInsidePartialActionWithoutChangingReadyEvidence() {
        val original = scope(candidate, peer)
        val partial = original.copy(discovery = original.discovery.copy(
            stamp = stamp.copy(action = stamp.action.copy(phase = "partial"))))
        val result = accepted(plan(candidate), listOf(partial), listOf(proof))
        assertEquals("partial", result.stamp.action.phase)
        assertEquals(2, result.roots.size)
        assertEquals("ready", original.discovery.stamp.action.phase)
    }

    @Test fun malformedStringsAndNonterminalScopesRefuse() {
        for (value in listOf("bad\u0000name", "bad\uD800", " ")) {
            val bad = candidate.copy(root = candidate.root.copy(descriptor = candidate.root.descriptor.copy(treeDocumentId = value)))
            assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, ObservedEvidenceAssemblies.assemble(plan(bad), listOf(scope(bad)), emptyList()))
        }
        val good = scope(candidate, peer)
        for (invalid in listOf(stamp.copy(nextScanSequence = 0), stamp.copy(action = stamp.action.copy(phase = "sealed")),
            stamp.copy(action = stamp.action.copy(registryRevision = 0)), stamp.copy(action = stamp.action.copy(revision = 0)))) {
            assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, assemble(listOf(good.copy(discovery = good.discovery.copy(stamp = invalid)))))
        }
    }

    @Test fun exactMaximumGraphAndDescriptorDependenciesRemainBoundedAndComplete() {
        val sides = listOf(wide("a", 1, 128)) + (1..16).map { wide("peer$it", 100L + it, 128) }
        val candidatePlan = DescriptorRelationshipPlan(candidate.receipt, sides.first().map { it.relationship }, "d0")
        val scopes = sides.first().indices.map { index -> scope(sides.first()[index], *sides.drop(1).map { it[index] }.toTypedArray()) }
        val proofs = sides.drop(1).map { RootScopeCurrentProof(proof.proof.copy(secondRootId = it.first().receipt.rootId), 1, 1) }
        val output = accepted(candidatePlan, scopes, proofs)
        assertEquals(2176, output.descriptors.size)
        assertEquals(17, output.roots.size)
        assertEquals(ObservedEvidenceAssemblyResult.CapacityRefused, ObservedEvidenceAssemblies.assemble(
            candidatePlan.copy(relationships = candidatePlan.relationships + candidatePlan.relationships.last()), scopes, proofs))
    }

    @Test fun exactMaximumDistinctRootsAndProofsRefuseOneMoreRoot() {
        fun run(children: Int): ObservedEvidenceAssemblyResult {
            val left = wide("a", 1, children + 1)
            val candidatePlan = DescriptorRelationshipPlan(candidate.receipt, left.map { it.relationship }, "d0")
            val proofs = ArrayList<RootScopeCurrentProof>()
            val scopes = left.mapIndexed { index, side ->
                if (index == 0) scope(side) else {
                    val peers = (1..16).map { offset ->
                        val root = "peer${index * 16 + offset}"
                        proofs += RootScopeCurrentProof(proof.proof.copy(secondRootId = root), 1, 1)
                        wide(root, (index * 16 + offset).toLong(), children + 1)[index]
                    }
                    scope(side, *peers.toTypedArray())
                }
            }
            return ObservedEvidenceAssemblies.assemble(candidatePlan, scopes, proofs.take(128))
        }
        val maximum = (run(8) as ObservedEvidenceAssemblyResult.Accepted).value
        assertEquals(129, maximum.roots.size)
        assertEquals(128, maximum.proofs.size)
        assertEquals(ObservedEvidenceAssemblyResult.CapacityRefused, run(9))
    }

    @Test fun conflictingSharedChildMetadataRefusesEvenWhenEveryPeerAgrees() {
        val (candidatePlan, scopes) = nested()
        val changed = scopes.map { scope ->
            if (scope.discovery.documentId != "cue") scope else {
                val sides = scope.evidence.map { side -> side.copy(observations = side.observations.map {
                    if (it.documentId == "cue") it.copy(lastModifiedMillis = 123) else it
                }) }
                scope(sides.first(), sides.last())
            }
        }
        assertEquals(ObservedEvidenceAssemblyResult.EvidenceIneligible, ObservedEvidenceAssemblies.assemble(candidatePlan, changed, listOf(proof)))
    }

    private fun wide(root: String, generation: Long, nodes: Int): List<ObservedRelationshipEvidence> {
        val receipt = ScanPublicationReceipt(root, UUID(0, generation), 1, 1)
        val rootScope = RootScopeObservation(root, 1, RootScopeDescriptor("0", "fixture.provider", "tree-$root"))
        fun members(index: Int): List<String> = when {
            index == 0 -> (1..minOf(nodes - 1, 64)).map { "d$it" }
            index == 1 && nodes > 65 -> (65 until nodes).map { "d$it" }
            else -> listOf("file")
        }
        fun name(id: String) = if (id == "file") "game.chd" else "$id.m3u"
        val bytes = (0 until nodes).map { index -> members(index).joinToString("\n", postfix = "\n") { name(it) }.toByteArray() }
        val rows = (0 until nodes).map { index -> ScanObservationRow(receipt.generationId.toString(), "d$index", "folder",
            "application/octet-stream", name("d$index"), bytes[index].size.toLong(), 7, 0) } +
            ScanObservationRow(receipt.generationId.toString(), "file", "folder", "application/octet-stream", "game.chd", 4096, 9, 0)
        val byId = rows.associateBy { it.documentId }
        return (0 until nodes).map { index ->
            parsed(receipt, rootScope, "d$index", listOf(byId.getValue("d$index")) + members(index).map { byId.getValue(it) }, bytes[index])
        }
    }

    private fun assemble(scopes: List<ObservedDescriptorScope> = listOf(scope(candidate, peer)), proofs: List<RootScopeCurrentProof> = listOf(proof)) =
        ObservedEvidenceAssemblies.assemble(plan(candidate), scopes, proofs)
    private fun accepted(plan: DescriptorRelationshipPlan, scopes: List<ObservedDescriptorScope>, proofs: List<RootScopeCurrentProof>): ObservedEvidenceAssembly =
        (ObservedEvidenceAssemblies.assemble(plan, scopes, proofs) as ObservedEvidenceAssemblyResult.Accepted).value
    private fun plan(side: ObservedRelationshipEvidence) = DescriptorRelationshipPlan(side.receipt, listOf(side.relationship))
    private fun scope(first: ObservedRelationshipEvidence, vararg peers: ObservedRelationshipEvidence): ObservedDescriptorScope {
        val sides = listOf(first) + peers
        return ObservedDescriptorScope(ActionDocumentCompetitors(stamp, candidate.receipt, first.relationship.descriptorDocumentId,
            sides.map { side -> ActionDocumentEntry(side.receipt, side.root, side.observations.single { it.documentId == side.relationship.descriptorDocumentId }) }), sides)
    }
    private fun nested(): Pair<DescriptorRelationshipPlan, List<ObservedDescriptorScope>> {
        fun playlist(side: ObservedRelationshipEvidence): ObservedRelationshipEvidence {
            val bytes = "game.cue\n".toByteArray()
            val rows = listOf(side.observations.first().copy(documentId = "playlist", displayName = "game.m3u", sizeBytes = bytes.size.toLong()), side.observations.first())
            return parsed(side.receipt, side.root, "playlist", rows, bytes)
        }
        val left = playlist(candidate)
        val right = playlist(peer)
        val plan = DescriptorRelationshipPlan(candidate.receipt, listOf(candidate.relationship, left.relationship), "playlist")
        return plan to listOf(scope(candidate, peer), scope(left, right))
    }
    private fun evidence(root: String, generation: Long): ObservedRelationshipEvidence {
        val receipt = ScanPublicationReceipt(root, UUID(0, generation), 1, 1)
        val bytes = "FILE \"game.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\n".toByteArray()
        val rows = listOf(ScanObservationRow(receipt.generationId.toString(), "cue", "folder", "application/octet-stream", "game.cue", bytes.size.toLong(), 7, 0),
            ScanObservationRow(receipt.generationId.toString(), "bin", "folder", "application/octet-stream", "game.bin", 4096, 9, 0))
        return parsed(receipt, RootScopeObservation(root, 1, RootScopeDescriptor("0", "fixture.provider", "tree-$root")), "cue", rows, bytes)
    }
    private fun parsed(receipt: ScanPublicationReceipt, root: RootScopeObservation, id: String, rows: List<ScanObservationRow>, bytes: ByteArray): ObservedRelationshipEvidence {
        val declaration = (DescriptorRelationshipReader.read(DescriptorReadRequest(receipt, id, bytes, rows)) as DescriptorRelationshipReadResult.Parsed).declaration
        val plan = (DescriptorRelationshipPlanner(receipt, rows).plan(listOf(declaration)) as DescriptorRelationshipPlanResult.Planned).plan
        return ObservedRelationshipEvidence(receipt, root, plan.relationships.single(), rows)
    }
}
