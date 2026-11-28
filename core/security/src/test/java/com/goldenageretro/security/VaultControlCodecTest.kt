/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Random
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Independent R4c vectors and hostile wire shapes; no filesystem or ownership qualification. */
class VaultControlCodecTest {
    private val operation = id(3)
    private val current = root(16, 32)
    private val legacy = VaultRootIdentity(null, null)
    private fun selection() = VaultControlRecord.Selection(operation, current, listOf(legacy, root(1, 2)))
    private val namespace = VaultNamespaceObservation(
        VaultDirectoryIdentity(100, 101), VaultDirectoryIdentity(100, 102), VaultDirectoryIdentity(100, 103),
    )
    private fun sourceObservations() = listOf(
        VaultRootObservation(legacy, 7, 8, hash(0x11)),
        VaultRootObservation(root(1, 2), 9, 10, hash(0x33)),
    )
    private fun replacement(
        operation: UUID = this.operation,
        candidate: VaultRootIdentity = current,
        namespace: VaultNamespaceObservation = this.namespace,
        previousSelection: VaultControlObservation = VaultControlObservation(hash(0x44)),
        previousCompletion: VaultControlObservation = VaultControlObservation(null),
        sources: List<VaultRootObservation> = sourceObservations(),
    ) = VaultControlRecord.Replacement(operation, candidate, namespace, previousSelection, previousCompletion, sources)
    private fun completion() = VaultControlRecord.Completion(operation,
        VaultControlCodec.fingerprint(replacement()), VaultControlCodec.fingerprint(selection()))

    @Test fun independentSelectionVectorIsExact() = golden(selection(), SELECTION)
    @Test fun independentReplacementVectorIsExact() = golden(replacement(), REPLACEMENT)
    @Test fun independentCompletionVectorIsExact() = golden(completion(), COMPLETION)

    @Test fun decodedFieldsPreserveUnknownSourcesAndOpaqueFilesystemIdentity() {
        val result = VaultControlCodec.decode(bytes(REPLACEMENT)) as VaultControlRecord.Replacement
        assertEquals(operation, result.operation); assertEquals(current, result.candidate)
        assertEquals(namespace, result.namespace); assertEquals(hash(0x44), result.previousSelection.digest)
        assertNull(result.previousCompletion.digest); assertEquals(2, result.sources.size)
        assertEquals(VaultControlDigest(bytes(SOURCE_FINGERPRINT)), VaultControlCodec.observationFingerprint(result))
        assertEquals(legacy, result.sources[0].identity)
        assertEquals(7L, result.sources[0].device); assertEquals(8L, result.sources[0].inode)
        assertEquals(hash(0x11), result.sources[0].manifest)
        val opaque = replacement(sources =
            listOf(VaultRootObservation(legacy, Long.MIN_VALUE, -1, hash(2))))
        val decoded = VaultControlCodec.decode(VaultControlCodec.encode(opaque)) as VaultControlRecord.Replacement
        assertEquals(Long.MIN_VALUE, decoded.sources.single().device); assertEquals(-1L, decoded.sources.single().inode)
    }

    @Test fun zeroToThreeRetainedAndSourceRootsHaveExactBounds() {
        val roots = listOf(legacy, root(1, 2), root(4, 5))
        for (n in 0..3) {
            val selected = VaultControlRecord.Selection(operation, current, roots.take(n))
            assertEquals(100 + 32 * n, roundTrip(selected).size)
            val intent = replacement(sources =
                roots.take(n).mapIndexed { index, root -> VaultRootObservation(root, 0, index + 1L, hash(0)) })
            assertEquals(252 + 80 * n, roundTrip(intent).size)
        }
        assertEquals(492, VaultControlCodec.MAX_RECORD_BYTES)
        assertEquals(128, roundTrip(completion()).size)
    }

    @Test fun everyTruncatedPrefixAndTrailingByteIsRefused() {
        for (record in vectors()) {
            for (size in record.indices) assertNull("truncated size=$size", VaultControlCodec.decode(record.copyOf(size)))
            assertNull(VaultControlCodec.decode(record + 0))
            assertNull(VaultControlCodec.decode(record + record))
        }
        assertNull(VaultControlCodec.decode(ByteArray(493)))
        assertNull(VaultControlCodec.decode(ByteArray(100_000)))
    }

    @Test fun everySingleByteMutationWithoutNewChecksumIsRefused() {
        for (record in vectors()) for (index in record.indices) {
            val changed = record.copyOf(); changed[index] = (changed[index].toInt() xor 1).toByte()
            assertNull("index=$index", VaultControlCodec.decode(changed))
        }
    }

    @Test fun recomputedChecksumDoesNotPermitUnknownHeaderFields() {
        for (record in vectors()) for (index in listOf(0, 1, 2, 3, 4, 6, 7, 12, 13, 14, 15)) {
            reject(record) { it[index] = (it[index].toInt() xor 1).toByte() }
        }
        for (kind in listOf(0, 4, 127, 255)) reject(bytes(SELECTION)) { it[5] = kind.toByte() }
        for (version in listOf(0, 1, 3, 127, 255)) reject(bytes(SELECTION)) { it[4] = version.toByte() }
    }

    @Test fun declaredLengthsCannotOverflowOrConsumeChecksumAsPayload() {
        for (record in vectors()) for (length in listOf(Int.MIN_VALUE, -1, 0, 1, 372, Int.MAX_VALUE)) {
            reject(record) { ByteBuffer.wrap(it).putInt(8, length) }
        }
        for ((wire, kind) in listOf(SELECTION to 2, REPLACEMENT to 1, COMPLETION to 1, SELECTION to 3)) {
            reject(bytes(wire)) { it[5] = kind.toByte() }
        }
    }

    @Test fun countsMustMatchExactPayloadAndBoundBeforeAllocation() {
        for ((wire, offset) in listOf(SELECTION to 64, REPLACEMENT to 216)) {
            for (count in listOf(Int.MIN_VALUE, -1, 0, 1, 3, 4, Int.MAX_VALUE)) {
                reject(bytes(wire)) { ByteBuffer.wrap(it).putInt(offset, count) }
            }
        }
    }

    @Test fun requiredOperationCurrentAndCandidateIdsCannotBeZero() {
        for (record in vectors()) reject(record) { it.fill(0, 16, 32) }
        for (record in listOf(bytes(SELECTION), bytes(REPLACEMENT))) {
            reject(record) { it.fill(0, 32, 48) }; reject(record) { it.fill(0, 48, 64) }
        }
    }

    @Test fun duplicateLegacyRootsAndGenerationRootsAreRejected() {
        reject(bytes(SELECTION)) { it.copyInto(it, 100, 68, 100) }
        reject(bytes(REPLACEMENT)) { it.copyInto(it, 300, 220, 252) }
        val selected = VaultControlRecord.Selection(operation, current, listOf(root(1, 2), root(4, 5)))
        reject(VaultControlCodec.encode(selected)) { it.copyInto(it, 100, 68, 84) }
    }

    @Test fun duplicateKnownVaultsAndCurrentMembershipAreRejected() {
        reject(bytes(SELECTION)) { it.copyInto(it, 84, 116, 132) }
        reject(bytes(SELECTION)) { it.copyInto(it, 116, 48, 64) }
        reject(bytes(SELECTION)) { it.copyInto(it, 100, 32, 48) }
        reject(bytes(REPLACEMENT)) { it.copyInto(it, 316, 48, 64) }
        reject(bytes(REPLACEMENT)) { it.copyInto(it, 300, 32, 48) }
    }

    @Test fun rootOrderingIsCanonicalEvenWithValidChecksum() {
        reject(bytes(SELECTION)) { swap(it, 68, 100, 32) }
        reject(bytes(REPLACEMENT)) { swap(it, 220, 300, 80) }
        val positive = VaultRootIdentity(UUID(Long.MAX_VALUE, 0), id(2))
        val negative = VaultRootIdentity(UUID(Long.MIN_VALUE, 0), id(5))
        roundTrip(VaultControlRecord.Selection(operation, current, listOf(positive, negative)))
        assertThrows(IllegalArgumentException::class.java) {
            VaultControlRecord.Selection(operation, current, listOf(negative, positive))
        }
    }

    @Test fun unknownOldVaultIsPreservedButZeroInodeIsNotEvidence() {
        val unknown = VaultRootIdentity(id(1), null)
        roundTrip(VaultControlRecord.Selection(operation, current, listOf(legacy, unknown)))
        reject(bytes(REPLACEMENT)) { it.fill(0, 260, 268) }
        assertThrows(IllegalArgumentException::class.java) { VaultRootObservation(legacy, 0, 0, hash(0)) }
    }

    @Test fun constructorsCannotCreateAnInvalidEncoderInput() {
        assertThrows(IllegalArgumentException::class.java) { VaultRootIdentity(id(0), null) }
        assertThrows(IllegalArgumentException::class.java) { VaultRootIdentity(null, id(0)) }
        assertThrows(IllegalArgumentException::class.java) { VaultControlRecord.Selection(id(0), current, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { VaultControlRecord.Selection(operation, legacy, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) {
            VaultControlRecord.Selection(operation, current, listOf(legacy, root(1, 2), root(4, 5), root(6, 7)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            replacement(sources = sourceObservations() + sourceObservations())
        }
        for (size in listOf(0, 31, 33, 4096)) {
            assertThrows(IllegalArgumentException::class.java) { VaultControlDigest(ByteArray(size)) }
        }
    }

    @Test fun digestAndDecodedBuffersHaveIndependentOwnership() {
        val supplied = ByteArray(32) { 42 }; val digest = VaultControlDigest(supplied)
        supplied.fill(0); assertEquals(hash(42), digest)
        digest.copyBytes().fill(0); assertEquals(hash(42), digest)
        val wire = bytes(REPLACEMENT)
        val parsed = VaultControlCodec.decode(wire)!!
        wire.fill(0); assertArrayEquals(bytes(REPLACEMENT), VaultControlCodec.encode(parsed))
        val encoded = VaultControlCodec.encode(parsed); encoded.fill(0)
        assertArrayEquals(bytes(REPLACEMENT), VaultControlCodec.encode(parsed))
        assertEquals(hash(42).hashCode(), digest.hashCode()); assertNotEquals(hash(41), digest)
    }

    @Test fun preservedCollectionsCannotBeChangedAfterValidation() {
        val supplied = mutableListOf(legacy)
        val selected = VaultControlRecord.Selection(operation, current, supplied)
        supplied.clear(); assertEquals(listOf(legacy), selected.retained)
        assertThrows(UnsupportedOperationException::class.java) { (selected.retained as MutableList).clear() }
        val suppliedSources = mutableListOf(VaultRootObservation(legacy, 0, 1, hash(1)))
        val intent = replacement(sources = suppliedSources)
        suppliedSources.clear(); assertEquals(1, intent.sources.size)
        assertThrows(UnsupportedOperationException::class.java) { (intent.sources as MutableList).clear() }
    }

    @Test fun diagnosticsNeverRenderIdentitiesOrHashes() {
        assertEquals("VaultSelection", selection().toString())
        assertEquals("VaultReplacementIntent", replacement().toString())
        assertEquals("VaultReplacementCompletion", completion().toString())
        assertEquals("VaultRootIdentity", current.toString())
        assertEquals("VaultRootObservation", replacement().sources[0].toString())
        assertEquals("VaultControlDigest", hash(1).toString())
    }

    @Test fun fingerprintsBindWholeRecordButCannotAuthenticateItsAuthor() {
        val completion = completion()
        assertEquals(VaultControlCodec.fingerprint(replacement()), completion.intent)
        assertEquals(VaultControlCodec.fingerprint(selection()), completion.selection)
        assertNotEquals(completion.intent, completion.selection)
        val changed = bytes(SELECTION)
        changed[31] = 4
        val decoded = VaultControlCodec.decode(resign(changed))!!
        assertEquals(id(4), decoded.operation) // A checksum is intentionally not a MAC.
        assertNotEquals(completion.selection, VaultControlCodec.fingerprint(decoded))
    }

    @Test fun deterministicHostileBytesNeverEscapeTheDecoder() {
        val random = Random(0x47525643)
        repeat(10_000) {
            val input = ByteArray(random.nextInt(600)); random.nextBytes(input)
            VaultControlCodec.decode(input)?.let { decoded -> assertArrayEquals(input, VaultControlCodec.encode(decoded)) }
        }
    }

    @Test fun recomputedChecksumMutationsEitherRefuseOrRemainCanonical() {
        val random = Random(113)
        for (record in vectors()) repeat(2_000) {
            val changed = record.copyOf()
            changed[random.nextInt(changed.size - 32)] = random.nextInt(256).toByte()
            resign(changed)
            VaultControlCodec.decode(changed)?.let { assertArrayEquals(changed, VaultControlCodec.encode(it)) }
        }
    }

    @Test fun earlierIncompleteVersionIsNeverGivenInventedObservations() {
        assertNull(VaultControlCodec.decode(bytes(LEGACY_REPLACEMENT)))
        for (record in vectors()) reject(record) { it[4] = 1 }
    }

    @Test fun allMissingSourceRootsStillRequireExplicitNamespaceAndControlObservations() {
        val intent = replacement(sources = emptyList())
        val decoded = VaultControlCodec.decode(roundTrip(intent)) as VaultControlRecord.Replacement
        assertTrue(decoded.sources.isEmpty())
        assertEquals(namespace, decoded.namespace)
        assertEquals(VaultControlObservation(hash(0x44)), decoded.previousSelection)
        assertEquals(operation, decoded.operation)
        assertEquals(current, decoded.candidate)
        assertNotEquals(VaultControlCodec.observationFingerprint(replacement()),
            VaultControlCodec.observationFingerprint(decoded))
    }

    @Test fun absentAndPresentZeroControlObservationsAreDistinct() {
        val absent = replacement()
        val present = replacement(previousCompletion = VaultControlObservation(hash(0)))
        val decoded = VaultControlCodec.decode(roundTrip(present)) as VaultControlRecord.Replacement
        assertEquals(hash(0), decoded.previousCompletion.digest)
        assertNotEquals(VaultControlCodec.observationFingerprint(absent), VaultControlCodec.observationFingerprint(present))
        for (offset in listOf(112, 148)) {
            val wire = bytes(REPLACEMENT); wire[offset] = 2
            assertNull(VaultControlCodec.decode(resignObservation(wire)))
        }
        for (offset in listOf(113, 114, 115, 149, 150, 151, 152)) {
            val wire = bytes(REPLACEMENT); wire[offset] = 1
            assertNull(VaultControlCodec.decode(resignObservation(wire)))
        }
        val noncanonical = bytes(REPLACEMENT); noncanonical[112] = 0
        assertNull(VaultControlCodec.decode(resignObservation(noncanonical)))
    }

    @Test fun namespaceInodesMustBePresentAndAllDirectoryIdentitiesDistinct() {
        for (offset in listOf(72, 88, 104)) {
            val wire = bytes(REPLACEMENT); wire.fill(0, offset, offset + 8)
            assertNull(VaultControlCodec.decode(resignObservation(wire)))
        }
        for ((from, to) in listOf(64 to 80, 64 to 96, 64 to 252, 252 to 332)) {
            val wire = bytes(REPLACEMENT); wire.copyInto(wire, to, from, from + 16)
            assertNull(VaultControlCodec.decode(resignObservation(wire)))
        }
        assertThrows(IllegalArgumentException::class.java) { VaultDirectoryIdentity(0, 0) }
        assertThrows(IllegalArgumentException::class.java) { namespace.copy(parent = namespace.base) }
        val opaque = namespace.copy(base = VaultDirectoryIdentity(Long.MIN_VALUE, -1))
        val decoded = VaultControlCodec.decode(roundTrip(replacement(namespace = opaque))) as VaultControlRecord.Replacement
        assertEquals(opaque, decoded.namespace)
    }

    @Test fun outerChecksumCannotHideInconsistentObservationComponents() {
        for (offset in listOf(64, 120, 252, 268)) {
            val wire = bytes(REPLACEMENT); wire[offset] = (wire[offset].toInt() xor 1).toByte()
            assertNull(VaultControlCodec.decode(resign(wire)))
            // A fully rehashed valid observation is parseable, but carries a different comparison value.
            val decoded = VaultControlCodec.decode(resignObservation(wire)) as VaultControlRecord.Replacement
            assertNotEquals(VaultControlCodec.observationFingerprint(replacement()),
                VaultControlCodec.observationFingerprint(decoded))
        }
        val wire = bytes(REPLACEMENT); wire[184] = (wire[184].toInt() xor 1).toByte()
        assertNull(VaultControlCodec.decode(resign(wire)))
    }

    @Test fun everySourceComponentParticipatesInTheDerivedObservation() {
        val original = replacement()
        val changed = listOf(
            replacement(namespace = namespace.copy(base = VaultDirectoryIdentity(0, 999))),
            replacement(previousSelection = VaultControlObservation(hash(3))),
            replacement(previousCompletion = VaultControlObservation(hash(0))),
            replacement(sources = listOf(VaultRootObservation(legacy, 7, 18, hash(0x11)), sourceObservations()[1])),
            replacement(sources = listOf(VaultRootObservation(legacy, 7, 8, hash(0x12)), sourceObservations()[1])),
            replacement(sources = sourceObservations().take(1)),
        )
        for (record in changed) {
            roundTrip(record)
            assertNotEquals(VaultControlCodec.observationFingerprint(original),
                VaultControlCodec.observationFingerprint(record))
        }
    }

    @Test fun newOperationAndCandidateAreBoundSeparatelyFromTheSourceObservation() {
        val original = replacement()
        for (record in listOf(replacement(operation = id(4)), replacement(candidate = root(17, 33)))) {
            roundTrip(record)
            assertEquals(VaultControlCodec.observationFingerprint(original),
                VaultControlCodec.observationFingerprint(record))
            assertNotEquals(VaultControlCodec.fingerprint(original), VaultControlCodec.fingerprint(record))
        }
        assertEquals("VaultDirectoryIdentity", namespace.base.toString())
        assertEquals("VaultNamespaceObservation", namespace.toString())
        assertEquals("VaultControlObservation", original.previousSelection.toString())
    }

    @Test fun dualRehashedObservationMutationsRemainStrictlyCanonical() {
        val random = Random(116)
        repeat(4_000) {
            val wire = bytes(REPLACEMENT)
            wire[64 + random.nextInt(wire.size - 32 - 64)] = random.nextInt(256).toByte()
            resignObservation(wire)
            VaultControlCodec.decode(wire)?.let { assertArrayEquals(wire, VaultControlCodec.encode(it)) }
        }
    }

    private fun resignObservation(wire: ByteArray): ByteArray {
        val prefix = ByteBuffer.allocate(8).putInt(0x4752534f).put(2).put(0).putShort(0).array()
        val frame = prefix + wire.copyOfRange(64, 184) + wire.copyOfRange(216, wire.size - 32)
        MessageDigest.getInstance("SHA-256").digest(frame).copyInto(wire, 184)
        return resign(wire)
    }

    private fun golden(record: VaultControlRecord, hex: String) {
        assertArrayEquals(bytes(hex), VaultControlCodec.encode(record))
        assertArrayEquals(bytes(hex), VaultControlCodec.encode(VaultControlCodec.decode(bytes(hex))!!))
    }
    private fun roundTrip(record: VaultControlRecord): ByteArray = VaultControlCodec.encode(record).also {
        assertArrayEquals(it, VaultControlCodec.encode(VaultControlCodec.decode(it)!!))
    }
    private fun reject(wire: ByteArray, change: (ByteArray) -> Unit) {
        change(wire); assertNull(VaultControlCodec.decode(resign(wire)))
    }
    private fun resign(wire: ByteArray): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256").digest(wire.copyOf(wire.size - 32))
        hash.copyInto(wire, wire.size - 32); return wire
    }
    private fun swap(bytes: ByteArray, first: Int, second: Int, size: Int) {
        val old = bytes.copyOfRange(first, first + size)
        bytes.copyInto(bytes, first, second, second + size); old.copyInto(bytes, second)
    }
    private fun vectors() = listOf(bytes(SELECTION), bytes(REPLACEMENT), bytes(COMPLETION))
    private fun id(value: Long) = UUID(0, value)
    private fun root(root: Long, vault: Long) = VaultRootIdentity(id(root), id(vault))
    private fun hash(value: Int) = VaultControlDigest(ByteArray(32) { value.toByte() })
    private fun bytes(hex: String): ByteArray = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    companion object {
        private const val SOURCE_FINGERPRINT = "97a7728f51d2f92d61a6abbbcd19799396ede09b2d1579e735dca00815a59130"
        private const val LEGACY_REPLACEMENT = "4752564301020000000000f400000000000000000000000000000000000000030000000000000000000000000000001000000000000000000000000000000020222222222222222222222222222222222222222222222222222222222222222200000002000000000000000000000000000000000000000000000000000000000000000000000000000000070000000000000008111111111111111111111111111111111111111111111111111111111111111100000000000000000000000000000001000000000000000000000000000000020000000000000009000000000000000a33333333333333333333333333333333333333333333333333333333333333339c47c63325ee9e83c56e162618dca4c501da22518c2561fc2373b303ac6ed7f9"
        // Independent Python struct.pack + hashlib vectors, not produced by this Kotlin encoder.
        private const val SELECTION = "475256430201000000000074000000000000000000000000000000000000000300000000000000000000000000000010000000000000000000000000000000200000000200000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000100000000000000000000000000000002e683906be5697f4e3c76768470f4e8bf3bcbd53f44a36860bbbf9ddfb2bdde41"
        private const val REPLACEMENT = "47525643020200000000016c0000000000000000000000000000000000000003000000000000000000000000000000100000000000000000000000000000002000000000000000640000000000000065000000000000006400000000000000660000000000000064000000000000006701000000444444444444444444444444444444444444444444444444444444444444444400000000000000000000000000000000000000000000000000000000000000000000000097a7728f51d2f92d61a6abbbcd19799396ede09b2d1579e735dca00815a5913000000002000000000000000000000000000000000000000000000000000000000000000000000000000000070000000000000008111111111111111111111111111111111111111111111111111111111111111100000000000000000000000000000001000000000000000000000000000000020000000000000009000000000000000a333333333333333333333333333333333333333333333333333333333333333317e9440db4b90e88c4127326b9258e8cc48b14502e005a61e17907ccfe6193cd"
        private const val COMPLETION = "47525643020300000000005000000000000000000000000000000000000000036f9fdcdd44c35e2cb57f943a1b7532d29b51830078c06edf6798e2f6ed32d9135783c89b61a0ea5cfa681a830733ed83016c312a311587eb845ec1d658a9008e054d09ebf0954417efc329beeead391b63c48970a9da16f0d4e7ca2375914a84"
    }
}
