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
class ObservedRelationshipComparisonTest {
    private val first = evidence("a-root", "00000000-0000-0000-0000-000000000132")
    private val second = evidence("b-root", "00000000-0000-0000-0000-000000000133")

    @Test fun actualCueReaderOutputComparesAcrossGenerationsWithoutRewritingEitherHash() {
        val before = first.relationship to second.relationship
        assertEquals("f73a170836ee0bc3cf5459c3bff2b4588fda462a7b00e5828c3b11d40f68f6c0", first.relationship.members.single().evidenceHash)
        assertNotEquals(first.relationship.members.single().evidenceHash, second.relationship.members.single().evidenceHash)
        assertNotEquals(RelationshipCompetitorAggregation.fingerprint(first.relationship), RelationshipCompetitorAggregation.fingerprint(second.relationship))
        compare(ObservedRelationshipComparisonResult.Equivalent)
        assertEquals(ObservedRelationshipComparisonResult.Equivalent, ObservedRelationshipComparison.compare(second, first))
        assertEquals(before, first.relationship to second.relationship)
        compare(ObservedRelationshipComparisonResult.Equivalent, second.copy(observations = second.observations.reversed().map {
            it.copy(referenceNameKey = "different-derived-index", referenceKeyVersion = "different-codec")
        }))
    }

    @Test fun receiptRootGenerationAndNamespaceContradictionsRefuse() {
        val invalid = listOf(
            second.copy(receipt = second.receipt.copy(rootId = "different")),
            second.copy(receipt = second.receipt.copy(rootAvailabilityRevision = 2)),
            second.copy(receipt = second.receipt.copy(receiptRevision = 0)),
            second.copy(receipt = second.receipt.copy(generationId = first.receipt.generationId)),
            second.copy(root = second.root.copy(rootId = first.root.rootId)),
            second.copy(root = second.root.copy(descriptor = second.root.descriptor.copy(androidProfile = "another-user"))),
            second.copy(root = second.root.copy(descriptor = second.root.descriptor.copy(providerAuthority = "another-provider"))),
            second.copy(root = second.root.copy(descriptor = second.root.descriptor.copy(androidProfile = null))),
            second.copy(root = second.root.copy(descriptor = second.root.descriptor.copy(treeDocumentId = null))),
            second.copy(observations = second.observations.map { it.copy(generationId = first.receipt.generationId.toString()) }),
        )
        invalid.forEach { compare(ObservedRelationshipComparisonResult.EvidenceIneligible, it) }
        assertEquals(ObservedRelationshipComparisonResult.EvidenceIneligible, ObservedRelationshipComparison.compare(first, first))
    }

    @Test fun missingExtraDuplicateOrForgedOwnMemberEvidenceRefuses() {
        compare(ObservedRelationshipComparisonResult.EvidenceIneligible, second.copy(observations = second.observations.dropLast(1)))
        compare(ObservedRelationshipComparisonResult.EvidenceIneligible, second.copy(observations = second.observations + second.observations.last()))
        compare(ObservedRelationshipComparisonResult.EvidenceIneligible, second.copy(observations = second.observations + second.observations.last().copy(documentId = "extra")))
        compare(ObservedRelationshipComparisonResult.EvidenceIneligible, second.copy(relationship = second.relationship.copy(members = first.relationship.members)))
        compare(ObservedRelationshipComparisonResult.EvidenceIneligible, second.copy(observations = second.observations.map { if (it.documentId == "bin") it.copy(sizeBytes = 8192) else it }))
    }

    @Test fun everySourceFactChangeRemainsDifferentAfterItsOwnHashIsReverified() {
        val bin = second.observations.single { it.documentId == "bin" }
        val changes = listOf(bin.copy(parentDocumentId = "another-parent"), bin.copy(parentDocumentId = null),
            bin.copy(displayName = "other.bin"), bin.copy(displayName = null), bin.copy(mimeType = "another/mime"),
            bin.copy(mimeType = null), bin.copy(sizeBytes = 8192), bin.copy(sizeBytes = null),
            bin.copy(lastModifiedMillis = 10), bin.copy(lastModifiedMillis = null), bin.copy(flags = 1), bin.copy(flags = null))
        for (changed in changes) {
            val observations = second.observations.map { if (it.documentId == "bin") changed else it }
            val relationship = second.relationship.copy(members = second.relationship.members.map { it.copy(evidenceHash = DescriptorMemberEvidence.hash(changed)) })
            compare(ObservedRelationshipComparisonResult.DifferentSourceEvidence, second.copy(relationship = relationship, observations = observations))
        }
        val descriptor = second.observations.first()
        compare(ObservedRelationshipComparisonResult.DifferentSourceEvidence, second.copy(observations = listOf(descriptor.copy(lastModifiedMillis = 123), bin)))
    }

    @Test fun completeDescriptorMemberAndTrackSemanticsAreCompared() {
        val relation = second.relationship
        val member = relation.members.single()
        val track = relation.tracks.single()
        val changes = listOf(
            relation.copy(descriptorEvidenceHash = "a".repeat(64)),
            relation.copy(members = listOf(member.copy(relativeLocator = "sub/game.bin"))),
            relation.copy(tracks = emptyList()), relation.copy(tracks = listOf(track.copy(mode = "MODE1/2352"))),
            relation.copy(tracks = listOf(track.copy(indexFrames = 150))), relation.copy(tracks = listOf(track.copy(trackNumber = 2))),
            relation.copy(tracks = listOf(track.copy(evidenceHash = "b".repeat(64)))),
        )
        changes.forEach { compare(ObservedRelationshipComparisonResult.DifferentSourceEvidence, second.copy(relationship = it)) }
        val malformed = listOf(
            relation.copy(primaryMemberDocumentId = "missing"), relation.copy(descriptorEvidenceHash = "bogus"),
            relation.copy(members = listOf(member.copy(ordinal = 1))), relation.copy(members = listOf(member.copy(relativeLocator = "../game.bin"))),
            relation.copy(tracks = listOf(track.copy(ordinal = 1))), relation.copy(tracks = listOf(track.copy(memberOrdinal = 2))),
            relation.copy(tracks = listOf(track.copy(indexFrames = -1))), relation.copy(tracks = listOf(track.copy(trackNumber = 0))),
            relation.copy(tracks = listOf(track, track.copy(ordinal = 1))), relation.copy(tracks = listOf(track.copy(evidenceHash = "bogus"))),
        )
        malformed.forEach { compare(ObservedRelationshipComparisonResult.EvidenceIneligible, second.copy(relationship = it)) }
    }

    @Test fun orderedPlaylistMembersAndPrimaryRemainMeaningful() {
        val left = playlist(first, 2)
        val right = playlist(second, 2)
        assertEquals(ObservedRelationshipComparisonResult.Equivalent, ObservedRelationshipComparison.compare(left, right))
        val reordered = right.copy(relationship = right.relationship.copy(members = right.relationship.members.reversed().mapIndexed { i, m -> m.copy(ordinal = i) }))
        assertEquals(ObservedRelationshipComparisonResult.DifferentSourceEvidence, ObservedRelationshipComparison.compare(left, reordered))
        assertEquals(ObservedRelationshipComparisonResult.DifferentSourceEvidence, ObservedRelationshipComparison.compare(left,
            right.copy(relationship = right.relationship.copy(primaryMemberDocumentId = right.relationship.members.last().documentId))))
    }

    @Test fun directoryIneligibleDescriptorAndNegativeMetadataRefuse() {
        val bin = second.observations.last()
        for (invalid in listOf(bin.copy(mimeType = "vnd.android.document/directory"), bin.copy(sizeBytes = -1),
            bin.copy(lastModifiedMillis = -1), bin.copy(flags = -1))) {
            val relationship = second.relationship.copy(members = second.relationship.members.map { it.copy(evidenceHash = DescriptorMemberEvidence.hash(invalid)) })
            compare(ObservedRelationshipComparisonResult.EvidenceIneligible, second.copy(relationship = relationship, observations = listOf(second.observations.first(), invalid)))
        }
        val descriptor = second.observations.first()
        for (invalid in listOf(descriptor.copy(displayName = "game.txt"), descriptor.copy(displayName = null),
            descriptor.copy(sizeBytes = 1_048_577), descriptor.copy(mimeType = "vnd.android.document/directory"))) {
            compare(ObservedRelationshipComparisonResult.EvidenceIneligible, second.copy(observations = listOf(invalid, bin)))
        }
    }

    @Test fun countsAndFieldLimitsAreCheckedBeforeExpandedWork() {
        val left = playlist(first, 64)
        val right = playlist(second, 64)
        assertEquals(ObservedRelationshipComparisonResult.Equivalent, ObservedRelationshipComparison.compare(left, right))
        assertEquals(ObservedRelationshipComparisonResult.CapacityRefused, ObservedRelationshipComparison.compare(left,
            right.copy(observations = right.observations + right.observations.last())))
        compare(ObservedRelationshipComparisonResult.CapacityRefused, second.copy(relationship = second.relationship.copy(members = List(65) { second.relationship.members.single() })))
        val tracks = (1..4096).map { second.relationship.tracks.single().copy(ordinal = it - 1, trackNumber = it) }
        val trackedFirst = first.copy(relationship = first.relationship.copy(tracks = tracks))
        val trackedSecond = second.copy(relationship = second.relationship.copy(tracks = tracks))
        assertEquals(ObservedRelationshipComparisonResult.Equivalent, ObservedRelationshipComparison.compare(trackedFirst, trackedSecond))
        compare(ObservedRelationshipComparisonResult.CapacityRefused, trackedSecond.copy(relationship = trackedSecond.relationship.copy(tracks = tracks + tracks.last())))
        compare(ObservedRelationshipComparisonResult.CapacityRefused, second.copy(root = second.root.copy(descriptor = second.root.descriptor.copy(treeDocumentId = "x".repeat(4097)))))
        compare(ObservedRelationshipComparisonResult.CapacityRefused, second.copy(observations = second.observations.map { it.copy(displayName = "x".repeat(256)) }))
        compare(ObservedRelationshipComparisonResult.CapacityRefused, second.copy(relationship = second.relationship.copy(tracks = listOf(second.relationship.tracks.single().copy(mode = "x".repeat(33))))))
    }

    @Test fun malformedUnicodeAndAmbiguousDelimiterEvidenceRefuse() {
        for (invalid in listOf("a\u0000b", "a\uD800", "a\uDC00", " ")) {
            compare(ObservedRelationshipComparisonResult.EvidenceIneligible, second.copy(root = second.root.copy(descriptor = second.root.descriptor.copy(androidProfile = invalid))))
            compare(ObservedRelationshipComparisonResult.EvidenceIneligible, second.copy(observations = second.observations.map { it.copy(parentDocumentId = invalid) }))
        }
        val unicode = "盤🎮"
        val left = first.copy(root = first.root.copy(descriptor = first.root.descriptor.copy(androidProfile = unicode)))
        val right = second.copy(root = second.root.copy(descriptor = second.root.descriptor.copy(androidProfile = unicode)))
        assertEquals(ObservedRelationshipComparisonResult.Equivalent, ObservedRelationshipComparison.compare(left, right))
    }

    private fun compare(expected: ObservedRelationshipComparisonResult, peer: ObservedRelationshipEvidence = second) {
        assertEquals(expected, ObservedRelationshipComparison.compare(first, peer))
    }
    private fun evidence(rootId: String, generation: String): ObservedRelationshipEvidence {
        val receipt = ScanPublicationReceipt(rootId, UUID.fromString(generation), 1, 1)
        val bytes = "FILE \"game.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\n".toByteArray()
        val observations = listOf(
            ScanObservationRow(generation, "cue", "folder", "application/octet-stream", "game.cue", bytes.size.toLong(), 7, 0),
            ScanObservationRow(generation, "bin", "folder", "application/octet-stream", "game.bin", 4096, 9, 0),
        )
        return parsed(receipt, observations, bytes)
    }
    private fun playlist(base: ObservedRelationshipEvidence, members: Int): ObservedRelationshipEvidence {
        val bytes = (1..members).joinToString("\n", postfix = "\n") { "disc$it.chd" }.toByteArray()
        val observations = listOf(base.observations.first().copy(displayName = "game.m3u", sizeBytes = bytes.size.toLong())) +
            (1..members).map { base.observations.last().copy(documentId = "disc$it", displayName = "disc$it.chd") }
        return parsed(base.receipt, observations, bytes)
    }
    private fun parsed(receipt: ScanPublicationReceipt, observations: List<ScanObservationRow>, bytes: ByteArray): ObservedRelationshipEvidence {
        val declaration = (DescriptorRelationshipReader.read(DescriptorReadRequest(receipt, "cue", bytes, observations)) as DescriptorRelationshipReadResult.Parsed).declaration
        val plan = (DescriptorRelationshipPlanner(receipt, observations).plan(listOf(declaration)) as DescriptorRelationshipPlanResult.Planned).plan
        return ObservedRelationshipEvidence(receipt, RootScopeObservation(receipt.rootId, 1, RootScopeDescriptor("0", "fixture.provider", "tree-${receipt.rootId}")), plan.relationships.single(), observations)
    }
}
