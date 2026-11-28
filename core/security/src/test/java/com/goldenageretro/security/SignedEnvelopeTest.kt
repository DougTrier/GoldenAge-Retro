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
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Test

/**
 * IMPLEMENTATION-BASELINE-495: hostile envelopes against keys generated here for the test only. No key in this file is,
 * or may become, a real catalog or release key (key custody is Doug's decision).
 */
class SignedEnvelopeTest {
    private val catalogKey = generate("secp256r1")
    private val rotatedKey = generate("secp256r1")
    private val releaseKey = generate("secp256r1")
    private val apkKey = generate("secp256r1")
    private val payload = "{\"devices\":[\"Retroid Pocket Flip 2\"]}".toByteArray()

    private fun generate(curve: String): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()

    private fun ring(vararg keys: EnvelopeKey) = EnvelopeKeyRing.of(keys.toList(), listOf(apkKey.public))!!

    private val standard by lazy {
        ring(EnvelopeKey("catalog-2026", EnvelopePurpose.DEVICE_CATALOG, catalogKey.public),
            EnvelopeKey("release-2026", EnvelopePurpose.RELEASE_METADATA, releaseKey.public))
    }

    private fun expect(lastEpoch: Long? = null, purpose: EnvelopePurpose = EnvelopePurpose.DEVICE_CATALOG,
        subject: String = "device-catalog", schema: Int = 1, maxPayload: Int = SignedEnvelope.MAX_PAYLOAD) =
        EnvelopeExpectation(purpose, subject, schema, maxPayload, lastEpoch)

    private fun envelope(signer: KeyPair = catalogKey, keyId: String = "catalog-2026", epoch: Long = 7,
        purpose: EnvelopePurpose = EnvelopePurpose.DEVICE_CATALOG, subject: String = "device-catalog", schema: Int = 1,
        body: ByteArray = payload): ByteArray {
        val unsigned = SignedEnvelope.unsigned(purpose, subject, schema, keyId, epoch, body)!!
        val signature = Signature.getInstance(SignedEnvelope.ALGORITHM).run { initSign(signer.private); update(unsigned); sign() }
        return SignedEnvelope.seal(unsigned, signature)!!
    }

    private fun refusal(bytes: ByteArray, expected: EnvelopeExpectation = expect(), keys: EnvelopeKeyRing = standard) =
        (SignedEnvelope.verify(bytes, expected, keys) as? EnvelopeResult.Refused)?.reason

    @Test fun genuineEnvelopeVerifiesAndReturnsItsExactPayload() {
        val result = SignedEnvelope.verify(envelope(), expect(lastEpoch = 6), standard) as EnvelopeResult.Verified
        assertEquals("catalog-2026", result.keyId)
        assertEquals(7L, result.epoch)
        assertArrayEquals(payload, result.payload)
        // The first accepted envelope has no earlier epoch to beat.
        assertTrue(SignedEnvelope.verify(envelope(epoch = 0), expect(), standard) is EnvelopeResult.Verified)
    }

    @Test fun everyTruncationIsRefused() {
        val bytes = envelope()
        for (length in 0 until bytes.size) {
            val reason = refusal(bytes.copyOf(length))
            assertNotNull("length=$length", reason)
            assertTrue("length=$length $reason", reason == EnvelopeRefusal.TRUNCATED || reason == EnvelopeRefusal.NON_CANONICAL_SIGNATURE ||
                reason == EnvelopeRefusal.BAD_MAGIC)
        }
    }

    @Test fun trailingBytesAreRefused() {
        assertEquals(EnvelopeRefusal.TRAILING_BYTES, refusal(envelope() + 0))
        assertEquals(EnvelopeRefusal.TRAILING_BYTES, refusal(envelope() + envelope()))
    }

    @Test fun oneFlippedBitAnywhereIsRefused() {
        val bytes = envelope()
        for (index in bytes.indices) {
            val changed = bytes.copyOf()
            changed[index] = (changed[index].toInt() xor 0x01).toByte()
            assertTrue("index=$index", SignedEnvelope.verify(changed, expect(), standard) is EnvelopeResult.Refused)
        }
    }

    @Test fun purposeSubjectAndSchemaAreCheckedBeforeTheBody() {
        assertEquals(EnvelopeRefusal.WRONG_PURPOSE, refusal(envelope(), expect(purpose = EnvelopePurpose.RELEASE_METADATA)))
        assertEquals(EnvelopeRefusal.WRONG_SUBJECT, refusal(envelope(), expect(subject = "theme-catalog")))
        assertEquals(EnvelopeRefusal.WRONG_SCHEMA, refusal(envelope(), expect(schema = 2)))
        val badMagic = envelope().also { it[0] = 'X'.code.toByte() }
        assertEquals(EnvelopeRefusal.BAD_MAGIC, refusal(badMagic))
        val futureFormat = envelope().also { it[4] = 2 }
        assertEquals(EnvelopeRefusal.UNSUPPORTED_FORMAT, refusal(futureFormat))
    }

    @Test fun unknownWrongAndCrossPurposeKeysAreRefused() {
        assertEquals(EnvelopeRefusal.UNKNOWN_KEY, refusal(envelope(keyId = "catalog-2027")))
        // The right key id, signed by someone else's key.
        assertEquals(EnvelopeRefusal.BAD_SIGNATURE, refusal(envelope(signer = rotatedKey)))
        // A release-metadata key signing a catalog is refused even though its own signature is genuine.
        assertEquals(EnvelopeRefusal.CROSS_PURPOSE_KEY, refusal(envelope(signer = releaseKey, keyId = "release-2026")))
    }

    @Test fun rotationAcceptsTheNewKeyAndRefusesTheRetiredOne() {
        val rotated = ring(EnvelopeKey("catalog-2026", EnvelopePurpose.DEVICE_CATALOG, catalogKey.public, retired = true),
            EnvelopeKey("catalog-2027", EnvelopePurpose.DEVICE_CATALOG, rotatedKey.public))
        val fresh = SignedEnvelope.verify(envelope(signer = rotatedKey, keyId = "catalog-2027", epoch = 9), expect(lastEpoch = 7), rotated)
        assertTrue(fresh is EnvelopeResult.Verified)
        // The retired key is refused even with a newer epoch and a valid signature.
        assertEquals(EnvelopeRefusal.RETIRED_KEY, refusal(envelope(epoch = 10), expect(lastEpoch = 9), rotated))
    }

    @Test fun epochNeverMovesBackwardOrRepeats() {
        assertEquals(EnvelopeRefusal.OLDER_EPOCH, refusal(envelope(epoch = 6), expect(lastEpoch = 7)))
        assertEquals(EnvelopeRefusal.SAME_EPOCH, refusal(envelope(epoch = 7), expect(lastEpoch = 7)))
        val negative = envelope().also { ByteBuffer.wrap(it).putLong(epochOffset(), -1L) }
        assertEquals(EnvelopeRefusal.BAD_EPOCH, refusal(negative))
    }

    @Test fun oversizedPayloadIsRefusedBeforeItIsRead() {
        assertEquals(EnvelopeRefusal.TOO_LARGE, refusal(envelope(), expect(maxPayload = payload.size - 1)))
        assertEquals(EnvelopeRefusal.TOO_LARGE, refusal(ByteArray(SignedEnvelope.MAX_PAYLOAD + 1024)))
        val inflated = envelope().also { ByteBuffer.wrap(it).putInt(epochOffset() + 8, Int.MAX_VALUE) }
        assertEquals(EnvelopeRefusal.TOO_LARGE, refusal(inflated))
        assertNull(SignedEnvelope.unsigned(EnvelopePurpose.DEVICE_CATALOG, "device-catalog", 1, "catalog-2026", 1,
            ByteArray(SignedEnvelope.MAX_PAYLOAD + 1)))
    }

    @Test fun nonCanonicalSignatureEncodingsAreRefused() {
        val unsigned = SignedEnvelope.unsigned(EnvelopePurpose.DEVICE_CATALOG, "device-catalog", 1, "catalog-2026", 7, payload)!!
        val der = Signature.getInstance(SignedEnvelope.ALGORITHM).run { initSign(catalogKey.private); update(unsigned); sign() }
        assertTrue(SignedEnvelope.canonicalDer(der))
        // The same r and s with a redundant leading zero on r: equal value, different bytes.
        val rLength = der[3].toInt()
        val padded = byteArrayOf(0x30, (der[1] + 1).toByte(), 0x02, (rLength + 1).toByte(), 0) + der.copyOfRange(4, der.size)
        assertFalse(SignedEnvelope.canonicalDer(padded))
        assertNull(SignedEnvelope.seal(unsigned, padded))
        val forced = unsigned + byteArrayOf(padded.size.toByte()) + padded
        assertEquals(EnvelopeRefusal.NON_CANONICAL_SIGNATURE, refusal(forced))
        // Long-form length, a negative integer and a zero integer.
        assertFalse(SignedEnvelope.canonicalDer(byteArrayOf(0x30, 0x81.toByte(), 6, 2, 1, 1, 2, 1, 1)))
        assertFalse(SignedEnvelope.canonicalDer(byteArrayOf(0x30, 6, 2, 1, 0x80.toByte(), 2, 1, 1)))
        assertFalse(SignedEnvelope.canonicalDer(byteArrayOf(0x30, 6, 2, 1, 0, 2, 1, 1)))
        assertTrue(SignedEnvelope.canonicalDer(byteArrayOf(0x30, 6, 2, 1, 1, 2, 1, 1)))
    }

    @Test fun unsafeKeyRingsAreRefusedWhole() {
        val good = EnvelopeKey("catalog-2026", EnvelopePurpose.DEVICE_CATALOG, catalogKey.public)
        assertNotNull(EnvelopeKeyRing.of(listOf(good), emptyList()))
        // Two keys under one id.
        assertNull(EnvelopeKeyRing.of(listOf(good, EnvelopeKey("catalog-2026", EnvelopePurpose.DEVICE_CATALOG, rotatedKey.public)), emptyList()))
        // Not P-256.
        assertNull(EnvelopeKeyRing.of(listOf(EnvelopeKey("catalog-p384", EnvelopePurpose.DEVICE_CATALOG, generate("secp384r1").public)), emptyList()))
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertNull(EnvelopeKeyRing.of(listOf(EnvelopeKey("catalog-rsa", EnvelopePurpose.DEVICE_CATALOG, rsa.public)), emptyList()))
        // The APK signing key must never verify data.
        assertNull(EnvelopeKeyRing.of(listOf(EnvelopeKey("catalog-apk", EnvelopePurpose.DEVICE_CATALOG, apkKey.public)), listOf(apkKey.public)))
        // Ids outside the grammar, and no keys at all.
        for (id in listOf("", "Catalog", "catalog_2026", "-catalog", "catalog-", "a".repeat(33))) {
            assertNull(id, EnvelopeKeyRing.of(listOf(EnvelopeKey(id, EnvelopePurpose.DEVICE_CATALOG, catalogKey.public)), emptyList()))
        }
        assertNull(EnvelopeKeyRing.of(emptyList(), emptyList()))
    }

    @Test fun malformedHeaderFieldsAreRefused() {
        val bytes = envelope()
        // Subject length zero and key id length beyond its bound.
        assertEquals(EnvelopeRefusal.WRONG_SUBJECT, refusal(bytes.copyOf().also { it[8] = 0 }))
        val keyIdLengthAt = 9 + "device-catalog".length
        assertEquals(EnvelopeRefusal.BAD_KEY_ID, refusal(bytes.copyOf().also { it[keyIdLengthAt] = 40 }))
        // A control character inside the key id.
        assertEquals(EnvelopeRefusal.BAD_KEY_ID, refusal(bytes.copyOf().also { it[keyIdLengthAt + 1] = 0x09 }))
        assertNull(SignedEnvelope.unsigned(EnvelopePurpose.DEVICE_CATALOG, "Device Catalog", 1, "catalog-2026", 1, payload))
        assertNull(SignedEnvelope.unsigned(EnvelopePurpose.DEVICE_CATALOG, "device-catalog", 70_000, "catalog-2026", 1, payload))
        assertNull(SignedEnvelope.unsigned(EnvelopePurpose.DEVICE_CATALOG, "device-catalog", 1, "catalog-2026", -1, payload))
    }

    /** magic 4 · format 1 · purpose 1 · schema 2 · subject 1+14 · key id 1+12. */
    private fun epochOffset() = 4 + 1 + 1 + 2 + 1 + "device-catalog".length + 1 + "catalog-2026".length
}
