/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.util.Random
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceBirthCodecTest {
    @Test fun independentBigEndianGoldenPreservesEveryFieldAndDigest() {
        // Independently generated with Python struct >i/>q and hashlib, not the production encoder.
        val bytes = GOLDEN.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertEquals(209, bytes.size)
        assertArrayEquals(bytes, SourceBirthCodec.encode(fixture()))
        assertEquals(fixture(), SourceBirthCodec.decode(bytes))
        assertEquals("025509ba6ed65ab579833d6f5cb362e12c03e43582e3d36a2ba7f0f798a3e987", SourceBirthCodec.digest(bytes))
    }

    @Test fun everyTruncationUnknownVersionTrailingAndOversizedInputRefuse() {
        val bytes = encoded(fixture())
        for (size in 0 until bytes.size) assertNull("truncated $size", SourceBirthCodec.decode(bytes.copyOf(size)))
        assertNull(SourceBirthCodec.decode(bytes + 0.toByte()))
        assertNull(SourceBirthCodec.decode(ByteArray(LocalLibraryBindingGuards.MAX_ORIGIN_BYTES)))
        assertNull(SourceBirthCodec.decode(ByteArray(LocalLibraryBindingGuards.MAX_ORIGIN_BYTES + 1)))
        for ((offset, value) in listOf(0 to 0, 4 to 0, 4 to 2, 64 to -1, 64 to Int.MAX_VALUE,
            73 to -2, 101 to 1025, 106 to Int.MAX_VALUE, 114 to 0, 114 to 18, 114 to Int.MAX_VALUE,
            155 to -1, 170 to -2, 174 to -2, 205 to -1, 205 to 1, 205 to Int.MAX_VALUE)) {
            assertNull("integer at $offset=$value", SourceBirthCodec.decode(bytes.changedInt(offset, value)))
        }
        for (offset in listOf(186, 195, 196)) assertNull(SourceBirthCodec.decode(bytes.copyOf().also { it[offset] = 2 }))
    }

    @Test fun strictUtf8RejectsOverlongSurrogatesNulAndMalformedSequences() {
        // Display-name bytes occupy182..185 in the independent fixture, with their length at178.
        val sequences = listOf(byteArrayOf(0, 65, 65, 65), byteArrayOf(0x80.toByte(), 65, 65, 65),
            byteArrayOf(0xc0.toByte(), 0xaf.toByte(), 65, 65), byteArrayOf(0xed.toByte(), 0xa0.toByte(), 0x80.toByte(), 65),
            byteArrayOf(0xf4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()), byteArrayOf(65, 65, 65, 0xc2.toByte()))
        for (sequence in sequences) assertNull(SourceBirthCodec.decode(encoded(fixture()).also { sequence.copyInto(it, 182) }))
        for (value in listOf("\u0000", "\uD800", "\uDC00", "x\uD800x", "\uD800\uD800")) {
            assertNull(SourceBirthCodec.encode(fixture().rows { it.copy(displayName = value) }))
        }
    }

    @Test fun nullEmptyZeroAndLongMaxRemainDifferentAndIndependent() {
        for (parent in listOf(null, "parent")) for (mime in listOf(null, "", "application/octet-stream")) {
            for (name in listOf(null, "", "Game")) for (value in listOf(null, 0L, Long.MAX_VALUE)) {
                val birth = fixture().rows { it.copy(parentDocumentId = parent, mimeType = mime, displayName = name,
                    sizeBytes = value, lastModifiedMillis = value, flags = value) }
                assertEquals(birth, SourceBirthCodec.decode(encoded(birth)))
            }
        }
        for (row in listOf(fixture().row.copy(sizeBytes = -1), fixture().row.copy(lastModifiedMillis = -1),
            fixture().row.copy(flags = -1), fixture().row.copy(parentDocumentId = ""))) {
            assertNull(SourceBirthCodec.encode(fixture().rows { row }))
        }
        val distinct = listOf(null, 0L, Long.MAX_VALUE).map { value ->
            SourceBirthCodec.digest(encoded(fixture().rows { it.copy(sizeBytes = value) }))
        }
        assertEquals(3, distinct.toSet().size)
    }

    @Test fun canonicalRootAndProofOrderIsRequiredOnWireButInputMayBeUnsorted() {
        val birth = fixture(3)
        val reversed = birth.copy(evidence = birth.evidence.copy(discovery = birth.evidence.discovery.copy(
            entries = birth.evidence.discovery.entries.reversed()), proofs = birth.evidence.proofs.reversed()))
        val bytes = encoded(birth)
        assertArrayEquals(bytes, SourceBirthCodec.encode(reversed))
        assertEquals(birth, SourceBirthCodec.decode(bytes))
        // Fixed fixture: header118bytes, each root87bytes, proof count4bytes, each proof64bytes.
        assertEquals(511, bytes.size)
        assertNull(SourceBirthCodec.decode(bytes.swap(118, 205, 87)))
        assertNull(SourceBirthCodec.decode(bytes.swap(383, 447, 64)))
        assertNull(SourceBirthCodec.decode(bytes.copyOf().also { bytes.copyInto(it, 205, 118, 205) }))
        assertNull(SourceBirthCodec.decode(bytes.copyOf().also { bytes.copyInto(it, 447, 383, 447) }))
    }

    @Test fun maximumPeersAndUtf16FieldsRoundTripWithoutUnboundedAllocation() {
        val astral = "\uD83D\uDE00"
        val birth = fixture(17).let { original ->
            val scope = original.evidence.discovery
            val entries = scope.entries.map { entry -> entry.copy(root = entry.root.copy(descriptor = RootScopeDescriptor(
                astral.repeat(128), astral.repeat(128), astral.repeat(2048))), observation = entry.observation.copy(
                documentId = astral.repeat(2048), parentDocumentId = astral.repeat(2048), mimeType = astral.repeat(256),
                displayName = astral.repeat(2048))) }
            original.copy(evidence = original.evidence.copy(key = LocalLibrarySourceKey(astral.repeat(128), astral.repeat(128), astral.repeat(2048)),
                discovery = scope.copy(documentId = astral.repeat(2048), entries = entries,
                    stamp = scope.stamp.copy(action = scope.stamp.action.copy(afterRootId = astral.repeat(128))))))
        }
        val bytes = encoded(birth)
        assertTrue(bytes.size < LocalLibraryBindingGuards.MAX_ORIGIN_BYTES)
        assertEquals(birth, SourceBirthCodec.decode(bytes))
        assertNull(SourceBirthCodec.encode(fixture(18)))
        for (tooLong in listOf(fixture().rows { it.copy(displayName = "x".repeat(4097)) },
            fixture().rows { it.copy(mimeType = "x".repeat(513)) }, fixture().rows { it.copy(parentDocumentId = "x".repeat(4097)) })) {
            assertNull(SourceBirthCodec.encode(tooLong))
        }
    }

    @Test fun completedOwnershipWithinPartialActionRoundTripsAsHistoricalEvidence() {
        val original = fixture(2)
        val evidence = original.evidence
        val scope = evidence.discovery
        val partial = original.copy(evidence = evidence.copy(discovery = scope.copy(
            stamp = scope.stamp.copy(action = scope.stamp.action.copy(phase = "partial")))))
        assertEquals(partial, SourceBirthCodec.decode(encoded(partial)))
    }

    @Test fun malformedStampsKeysReceiptsNamespacesAndMetadataNeverEncode() {
        val birth = fixture(2); val evidence = birth.evidence; val scope = evidence.discovery; val action = scope.stamp.action
        val invalid = listOf(
            scope.copy(evidenceRevision = null), scope.copy(evidenceRevision = -1), scope.copy(evidenceRevision = Long.MAX_VALUE),
            scope.copy(stamp = scope.stamp.copy(nextScanSequence = 0)),
            scope.copy(stamp = scope.stamp.copy(action = action.copy(phase = "sealed"))),
            scope.copy(stamp = scope.stamp.copy(action = action.copy(registryRevision = -1))),
            scope.copy(stamp = scope.stamp.copy(action = action.copy(revision = 0))),
            scope.copy(stamp = scope.stamp.copy(action = action.copy(afterRootId = ""))),
            scope.copy(candidateReceipt = scope.candidateReceipt.copy(receiptRevision = 0)),
            scope.copy(entries = emptyList()), scope.copy(entries = listOf(scope.entries[0], scope.entries[0])),
            scope.copy(entries = scope.entries.map { it.copy(root = it.root.copy(revision = 0)) }),
            scope.copy(entries = scope.entries.map { it.copy(root = it.root.copy(descriptor = it.root.descriptor.copy(androidProfile = "other"))) }),
            scope.copy(entries = scope.entries.map { it.copy(root = it.root.copy(descriptor = it.root.descriptor.copy(treeDocumentId = null))) }),
            scope.copy(entries = scope.entries.map { it.copy(observation = it.observation.copy(generationId = "other")) }),
            scope.copy(entries = scope.entries.map { it.copy(receipt = it.receipt.copy(generationId = scope.candidateReceipt.generationId),
                observation = it.observation.copy(generationId = scope.candidateReceipt.generationId.toString())) }),
            scope.copy(entries = listOf(scope.entries[0], scope.entries[1].copy(observation = scope.entries[1].observation.copy(sizeBytes = null)))),
        )
        for ((index, wrong) in invalid.withIndex()) assertNull("invalid structure $index", SourceBirthCodec.encode(birth.copy(evidence = evidence.copy(discovery = wrong))))
        assertNull(SourceBirthCodec.encode(birth.copy(evidence = evidence.copy(key = evidence.key.copy(documentId = "other")))))
        assertNull(SourceBirthCodec.encode(birth.rows { it.copy(referenceNameKey = "hint") }))
        assertNull(SourceBirthCodec.encode(birth.rows { it.copy(referenceKeyVersion = "1") }))
        assertNull(SourceBirthCodec.encode(birth.rows { it.copy(mimeType = DocumentsContract.Document.MIME_TYPE_DIR) }))
    }

    @Test fun missingExtraDuplicateNonOwnerAndStaleProofsRefuse() {
        val birth = fixture(3); val evidence = birth.evidence; val proof = evidence.proofs[0]
        val invalid = listOf(emptyList(), evidence.proofs.take(1), evidence.proofs + proof, listOf(proof, proof)) +
            listOf(proof.copy(firstAvailabilityRevision = 0), proof.copy(secondAvailabilityRevision = 0),
                proof.copy(proof = proof.proof.copy(proofRevision = 0)), proof.copy(proof = proof.proof.copy(firstRootId = "z")),
                proof.copy(proof = proof.proof.copy(relation = RootScopeRelation.Disjoint)),
                proof.copy(proof = proof.proof.copy(relation = RootScopeRelation.FirstContainsSecond)),
                proof.copy(proof = proof.proof.copy(proofKind = RootScopeProofKind.CrossNamespace)))
                .map { listOf(it, evidence.proofs[1]) }
        for (proofs in invalid) assertNull(SourceBirthCodec.encode(birth.copy(evidence = evidence.copy(proofs = proofs))))
        val nested = birth.copy(evidence = evidence.copy(proofs = evidence.proofs.map {
            it.copy(proof = it.proof.copy(relation = RootScopeRelation.SecondContainsFirst))
        }))
        assertEquals(nested, SourceBirthCodec.decode(encoded(nested)))
    }

    @Test fun decodedStructuresReceiveTheSameSemanticChecksAsEncoding() {
        val bytes = encoded(fixture())
        for ((offset, value) in listOf(56 to -1L, 77 to 0L, 85 to 0L, 93 to -1L, 93 to Long.MAX_VALUE,
            139 to 0L, 147 to 0L, 187 to -1L, 197 to -1L)) {
            assertNull("long at $offset=$value", SourceBirthCodec.decode(bytes.copyOf().also { ByteBuffer.wrap(it).putLong(offset, value) }))
        }
        assertNull(SourceBirthCodec.decode(bytes.copyOf().also { it[105] = 'z'.code.toByte() }))
        assertNull(SourceBirthCodec.decode(bytes.copyOf().also { it[68] = 'x'.code.toByte() }))
        val pair = encoded(fixture(2))
        assertNull(SourceBirthCodec.decode(pair.copyOf().also { pair.copyInto(it, 210, 123, 139) }))
        // Two roots end at292; proof relation length begins306, kind length315 and proof revision336.
        assertNull(SourceBirthCodec.decode(pair.copyOf().also { it[310] = 'x'.code.toByte() }))
        assertNull(SourceBirthCodec.decode(pair.copyOf().also { ByteBuffer.wrap(it).putLong(336, 0) }))
    }

    @Test fun utf16RootOrderSignedUuidBitsAndCounterLimitsRemainExact() {
        val base = fixture(2)
        // UTF16 orders a supplementary character before E000, unlike Unicode code-point ordering.
        val ids = listOf("\uD800\uDC00".repeat(128), "\uE000".repeat(256))
        val entries = base.evidence.discovery.entries.mapIndexed { index, entry ->
            entry.copy(receipt = entry.receipt.copy(rootId = ids[index], rootAvailabilityRevision = Long.MAX_VALUE, receiptRevision = Long.MAX_VALUE),
                root = entry.root.copy(rootId = ids[index], revision = Long.MAX_VALUE))
        }
        val stamp = base.evidence.discovery.stamp
        val birth = base.copy(gameId = UUID(Long.MIN_VALUE, Long.MAX_VALUE), evidence = base.evidence.copy(
            discovery = base.evidence.discovery.copy(candidateReceipt = entries[0].receipt, entries = entries,
                stamp = stamp.copy(ownerGeneration = UUID(Long.MAX_VALUE, Long.MIN_VALUE), nextScanSequence = Long.MAX_VALUE,
                    action = stamp.action.copy(registryRevision = Long.MAX_VALUE, revision = Long.MAX_VALUE)), evidenceRevision = Long.MAX_VALUE - 1),
            proofs = listOf(RootScopeCurrentProof(RootScopeProof(ids[0], ids[1], RootScopeRelation.Equal,
                RootScopeProofKind.ProviderValidated, Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE))))
        assertEquals(birth, SourceBirthCodec.decode(encoded(birth)))
        assertArrayEquals(encoded(birth), encoded(birth.copy(evidence = birth.evidence.copy(discovery = birth.evidence.discovery.copy(entries = entries.reversed())))))
        val tooLong = entries[0].let { it.copy(receipt = it.receipt.copy(rootId = "x".repeat(257)), root = it.root.copy(rootId = "x".repeat(257))) }
        assertNull(SourceBirthCodec.encode(birth.copy(evidence = birth.evidence.copy(discovery = birth.evidence.discovery.copy(
            candidateReceipt = tooLong.receipt, entries = listOf(tooLong, entries[1]))))))
    }

    @Test fun boundedDeterministicMutationCorpusNeverThrowsOrNormalizesAcceptedBytes() {
        val source = encoded(fixture(3)); val random = Random(351)
        repeat(600) {
            val bytes = source.copyOf()
            repeat(1 + random.nextInt(8)) { bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
            SourceBirthCodec.decode(bytes)?.let { decoded -> assertArrayEquals(bytes, SourceBirthCodec.encode(decoded)) }
        }
    }

    private fun fixture(count: Int = 1): SourceBirth {
        val entries = (0 until count).map { index ->
            val id = ('a'.code + index).toChar().toString()
            val receipt = ScanPublicationReceipt(id, UUID(0, 4L + index), 9L + index, 10L + index)
            ActionDocumentEntry(receipt, RootScopeObservation(id, receipt.rootAvailabilityRevision, RootScopeDescriptor("p", "q", "t")),
                ScanObservationRow(receipt.generationId.toString(), "file", null, "", "Game", 0, null, 2))
        }
        val proofs = entries.drop(1).map { peer -> RootScopeCurrentProof(RootScopeProof("a", peer.receipt.rootId,
            RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, 11), 9, peer.receipt.rootAvailabilityRevision) }
        return SourceBirth(UUID(0, 1), SourceOwnershipEvidence(LocalLibrarySourceKey("p", "q", "file"), ActionDocumentCompetitors(
            ActionDiscoveryStamp(UUID(0, 2), ScanActionSnapshot(UUID(0, 3), 5, "ready", null, 6), 7),
            entries.first().receipt, "file", entries, 8), proofs))
    }
    private val SourceBirth.row get() = evidence.discovery.entries.first().observation
    private fun SourceBirth.rows(change: (ScanObservationRow) -> ScanObservationRow) = copy(evidence = evidence.copy(
        discovery = evidence.discovery.copy(entries = evidence.discovery.entries.map { it.copy(observation = change(it.observation)) })))
    private fun encoded(birth: SourceBirth) = requireNotNull(SourceBirthCodec.encode(birth))
    private fun ByteArray.changedInt(offset: Int, value: Int) = copyOf().also { ByteBuffer.wrap(it).putInt(offset, value) }
    private fun ByteArray.swap(first: Int, second: Int, length: Int) = copyOf().also {
        copyInto(it, first, second, second + length); copyInto(it, second, first, first + length)
    }
    companion object {
        private const val GOLDEN = "47415253000000010000000000000000000000000000000100000000000000000000000000000002000000000000000000000000000000030000000000000005000000057265616479ffffffff00000000000000060000000000000007000000000000000800000001610000000466696c65000000010000000161000000000000000000000000000000040000000000000009000000000000000a000000017000000001710000000174ffffffff000000000000000447616d650100000000000000000001000000000000000200000000"
    }
}
