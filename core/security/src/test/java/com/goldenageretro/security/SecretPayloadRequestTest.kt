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
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Independent canonical vectors, hostile framing and buffer-lifetime boundaries. */
class SecretPayloadRequestTest {
    @Test fun payloadMatchesWireVectorAndScope() {
        val payload = SecretPayload.create(byteArrayOf(0xaa.toByte(), 0xbb.toByte()), byteArrayOf(0xcc.toByte(), 0xdd.toByte()))!!
        val encoded = payload.encode()!!
        assertEquals("0100000002aabb00000002ccdd", hex(encoded))
        val parsed = SecretPayload.decode(encoded)!!
        assertNull(parsed.copySecretForScope(byteArrayOf(0xaa.toByte())))
        assertArrayEquals(byteArrayOf(0xcc.toByte(), 0xdd.toByte()), parsed.copySecretForScope(byteArrayOf(0xaa.toByte(), 0xbb.toByte())))
        payload.close()
        parsed.close()
        encoded.fill(0)
    }

    @Test fun payloadOwnsInputsAndExplicitlyCloses() {
        val scope = byteArrayOf(1)
        val secret = byteArrayOf(2)
        val payload = SecretPayload.create(scope, secret)!!
        scope[0] = 9
        secret[0] = 9
        val encoded = payload.encode()!!
        val parsed = SecretPayload.decode(encoded)!!
        encoded.fill(0)
        val copy = parsed.copySecretForScope(byteArrayOf(1))!!
        copy[0] = 8
        assertArrayEquals(byteArrayOf(2), parsed.copySecretForScope(byteArrayOf(1)))
        payload.close()
        payload.close()
        parsed.close()
        assertNull(payload.encode())
        assertNull(payload.copySecretForScope(byteArrayOf(1)))
        assertNull(parsed.copySecretForScope(byteArrayOf(1)))
        assertEquals("SecretPayload", payload.toString())
    }

    @Test fun payloadMaximumAndEmptySecret() {
        for (size in listOf(0, 57_319)) {
            SecretPayload.create(ByteArray(8_192) { 1 }, ByteArray(size) { 2 })!!.use { payload ->
                val encoded = payload.encode()!!
                assertEquals(8_201 + size, encoded.size)
                SecretPayload.decode(encoded)!!.use { parsed ->
                    assertEquals(size, parsed.copySecretForScope(ByteArray(8_192) { 1 })!!.size)
                }
                encoded.fill(0)
            }
        }
        assertNull(SecretPayload.create(ByteArray(0), byteArrayOf(1)))
        assertNull(SecretPayload.create(ByteArray(8_193), byteArrayOf(1)))
        assertNull(SecretPayload.create(byteArrayOf(1), ByteArray(57_320)))
    }

    @Test fun payloadRejectsAllTruncationsTrailingAndUnknownVersion() {
        val payload = SecretPayload.create(byteArrayOf(1, 2), byteArrayOf(3, 4, 5))!!
        val encoded = payload.encode()!!
        for (size in 0 until encoded.size) assertNull(SecretPayload.decode(encoded.copyOf(size)))
        assertNull(SecretPayload.decode(encoded + 0))
        assertNull(SecretPayload.decode(encoded.copyOf().also { it[0] = 2 }))
        assertNull(SecretPayload.decode(ByteArray(65_521)))
        payload.close()
    }

    @Test fun payloadRejectsHostileLengthsBeforeCopies() {
        val encoded = SecretPayload.create(byteArrayOf(1), byteArrayOf(2))!!.use { it.encode()!! }
        for (size in listOf(-1, Int.MIN_VALUE, Int.MAX_VALUE, 0, 8_193)) {
            assertNull(SecretPayload.decode(encoded.copyOf().also { ByteBuffer.wrap(it).putInt(1, size) }))
        }
        for (size in listOf(-1, Int.MIN_VALUE, Int.MAX_VALUE, 0, 2, 57_320)) {
            assertNull(SecretPayload.decode(encoded.copyOf().also { ByteBuffer.wrap(it).putInt(6, size) }))
        }
    }

    @Test fun requestMatchesIndependentWireVector() {
        val identity = identity(bindingRevision = 5, secretRevision = 6)
        SecretRequest.create(identity, byteArrayOf(0xaa.toByte(), 0xbb.toByte()), byteArrayOf(0xcc.toByte(), 0xdd.toByte()))!!.use {
            val expected = "47524f500101" +
                "00000000000000000000000000000001" + "00000000000000000000000000000002" +
                "00000000000000000000000000000003" + "00000000000000000000000000000004" +
                "000000000000000500000000000000060100000002aabb00000002ccdd"
            val canonical = it.copyCanonical()!!
            assertEquals(expected, hex(canonical))
            assertEquals(99, canonical.size)
            canonical.fill(0)
        }
    }

    @Test fun requestCopiesInputsAndClosesWithoutRenderingSecrets() {
        val scope = byteArrayOf(7)
        val secret = "synthetic-request-canary".toByteArray()
        val request = SecretRequest.create(identity(), scope, secret)!!
        val before = request.copyCanonical()!!
        scope.fill(0)
        secret.fill(0)
        assertArrayEquals(before, request.copyCanonical())
        before.fill(0)
        assertFalse(before.contentEquals(request.copyCanonical()))
        assertEquals("SecretRequest", request.toString())
        assertEquals("SecretRequestIdentity", request.identity.toString())
        request.close()
        request.close()
        assertNull(request.copyCanonical())
    }

    @Test fun requestRejectsImpossibleRevisions() {
        for (pair in listOf(-1L to 0L, 0L to -1L, 0L to 1L, Long.MIN_VALUE to Long.MAX_VALUE)) {
            assertNull(SecretRequest.create(identity(bindingRevision = pair.first, secretRevision = pair.second), byteArrayOf(1), byteArrayOf(2)))
        }
        SecretRequest.create(identity(bindingRevision = 0, secretRevision = 0), byteArrayOf(1), ByteArray(0))!!.close()
        SecretRequest.create(identity(bindingRevision = Long.MAX_VALUE, secretRevision = Long.MAX_VALUE), byteArrayOf(1), ByteArray(0))!!.close()
    }

    @Test fun admittedCopySurvivesCallerCloseAndHasIndependentPayload() {
        val request = SecretRequest.create(identity(), byteArrayOf(7), byteArrayOf(8, 9))!!
        val admitted = request.frozenCopy()!!
        request.close()
        assertNull(request.frozenCopy())
        assertNull(request.copyPayload())
        admitted.use {
            val payload = it.copyPayload()!!
            assertEquals("010000000107000000020809", hex(payload))
            payload.fill(0)
            SecretPayload.decode(it.copyPayload()!!)!!.use { decoded ->
                assertArrayEquals(byteArrayOf(8, 9), decoded.copySecretForScope(byteArrayOf(7)))
            }
        }
        assertNull(admitted.copyPayload())
        assertNull(admitted.frozenCopy())
    }

    @Test fun maximumAdmittedPayloadRetainsCanonicalBounds() {
        val scope = ByteArray(8_192) { 6 }
        val secret = ByteArray(57_319) { 7 }
        SecretRequest.create(identity(), scope, secret)!!.use { request ->
            val encoded = request.copyPayload()!!
            assertEquals(65_520, encoded.size)
            SecretPayload.decode(encoded)!!.use { decoded ->
                assertArrayEquals(secret, decoded.copySecretForScope(scope))
            }
            encoded.fill(0)
        }
    }

    @Test fun requestKindAndPurposeAreNotInterchangeable() {
        assertNull(SecretRequest.create(identity(purpose = SecretPurpose.SecretDraft), byteArrayOf(1), ByteArray(0)))
        assertNull(SecretRequest.create(identity(kind = SecretOperationKind.Draft), byteArrayOf(1), ByteArray(0)))
        SecretRequest.create(identity(kind = SecretOperationKind.Draft, purpose = SecretPurpose.SecretDraft), byteArrayOf(1), ByteArray(0))!!.close()
        assertNull(SecretRequest.create(identity(kind = SecretOperationKind.Forget), byteArrayOf(1), byteArrayOf(9)))
        assertNull(SecretRequest.create(identity(kind = SecretOperationKind.Forget, bindingRevision = 0, secretRevision = 0), byteArrayOf(1), ByteArray(0)))
        for (purpose in SecretPurpose.entries) {
            SecretRequest.create(identity(kind = SecretOperationKind.Forget, purpose = purpose), byteArrayOf(1), ByteArray(0))!!.close()
        }
    }

    @Test fun requestBoundsAreIndependentOfInputAllocation() {
        SecretRequest.create(identity(), ByteArray(8_192), ByteArray(57_319))!!.use {
            assertEquals(65_606, it.copyCanonical()!!.size)
            assertEquals(SecretRequest.MAX_ENCODED, it.copyCanonical()!!.size)
        }
        assertNull(SecretRequest.create(identity(), ByteArray(0), ByteArray(0)))
        assertNull(SecretRequest.create(identity(), ByteArray(8_193), ByteArray(0)))
        assertNull(SecretRequest.create(identity(), byteArrayOf(1), ByteArray(57_320)))
    }

    private fun identity(
        bindingRevision: Long = 1,
        secretRevision: Long = 1,
        purpose: SecretPurpose = SecretPurpose.ProviderCredential,
        kind: SecretOperationKind = SecretOperationKind.Put,
    ) = SecretRequestIdentity(UUID(0, 1), UUID(0, 2), UUID(0, 3), UUID(0, 4), bindingRevision, secretRevision, purpose, kind)

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
