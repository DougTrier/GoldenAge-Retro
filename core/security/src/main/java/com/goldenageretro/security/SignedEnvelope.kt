/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp

/**
 * What a signed envelope is for (RELEASE-SECURITY.md "Catalog and metadata trust"). A key holds exactly one purpose, and
 * an envelope signed for one purpose is refused for every other, so "signed by us" never carries across (INV-126).
 */
enum class EnvelopePurpose(internal val code: Int) {
    /** A downloaded device catalog (IMP-02.02, DEVICE-CATALOG-UPDATES.md). */
    DEVICE_CATALOG(1),

    /** Release metadata, kept apart from catalogs; the APK itself is trusted only through Android's own signature. */
    RELEASE_METADATA(2),
}

/**
 * One trusted verification key. Keys arrive inside an already trusted app build, never from the download being checked
 * (DEVICE-CATALOG-UPDATES.md §2): a payload that supplies its own key proves only that it is self-consistent.
 * A [retired] key stays listed so an envelope it signed is refused by name rather than as unknown.
 */
class EnvelopeKey(val id: String, val purpose: EnvelopePurpose, val publicKey: PublicKey, val retired: Boolean = false) {
    override fun toString(): String = "EnvelopeKey($id, $purpose${if (retired) ", retired" else ""})"
}

/** The keys an app build trusts for envelopes. Built only by [of], which refuses an unsafe set as a whole. */
class EnvelopeKeyRing private constructor(private val keys: Map<String, EnvelopeKey>) {
    internal fun key(id: String): EnvelopeKey? = keys[id]

    override fun toString(): String = "EnvelopeKeyRing(${keys.size} keys)"

    companion object {
        /**
         * The ring, or null when any key is unusable: an id outside the grammar, two keys with one id, a key that is not
         * ECDSA P-256, or a key equal to one of [apkSigningKeys]. The APK signing key must never sign data (purpose
         * separation, RELEASE-SECURITY.md), so a ring that would trust it is refused outright.
         */
        fun of(keys: List<EnvelopeKey>, apkSigningKeys: List<PublicKey>): EnvelopeKeyRing? {
            if (keys.isEmpty() || keys.size > MAX_KEYS) return null
            val byId = LinkedHashMap<String, EnvelopeKey>()
            for (key in keys) {
                if (!SignedEnvelope.validId(key.id) || byId.containsKey(key.id) || !p256(key.publicKey)) return null
                val encoded = key.publicKey.encoded ?: return null
                if (apkSigningKeys.any { it.encoded?.contentEquals(encoded) == true }) return null
                byId[key.id] = key
            }
            return EnvelopeKeyRing(byId)
        }

        private const val MAX_KEYS = 16

        // NIST P-256 (FIPS 186-4 D.1.2.3; SEC 2 secp256r1). Compared, never computed with: the curve maths stays in the
        // platform provider (INV-214).
        private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
        private val A = BigInteger("ffffffff00000001000000000000000000000000fffffffffffffffffffffffc", 16)
        private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)
        private val GX = BigInteger("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296", 16)
        private val GY = BigInteger("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5", 16)
        private val N = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)

        private fun p256(key: PublicKey): Boolean {
            if (key !is ECPublicKey) return false
            val params = key.params ?: return false
            val field = params.curve.field as? ECFieldFp ?: return false
            return field.p == P && params.curve.a == A && params.curve.b == B && params.generator.affineX == GX &&
                params.generator.affineY == GY && params.order == N && params.cofactor == 1
        }
    }
}

/** Why an envelope was refused. Every refusal is final for that input; nothing is partly accepted. */
enum class EnvelopeRefusal {
    TOO_LARGE, TRUNCATED, TRAILING_BYTES, BAD_MAGIC, UNSUPPORTED_FORMAT, WRONG_PURPOSE, WRONG_SUBJECT, WRONG_SCHEMA,
    BAD_KEY_ID, UNKNOWN_KEY, CROSS_PURPOSE_KEY, RETIRED_KEY, BAD_EPOCH, NON_CANONICAL_SIGNATURE, BAD_SIGNATURE,
    OLDER_EPOCH, SAME_EPOCH,
}

/** What the caller expects before any byte is trusted: identity, type and schema are checked before the body is read. */
class EnvelopeExpectation(
    val purpose: EnvelopePurpose,
    val subject: String,
    val schema: Int,
    val maxPayload: Int,
    /** The newest epoch this device has accepted for [subject], or null before the first. */
    val lastEpoch: Long?,
)

/** The result of checking a signed envelope: its verified payload, or why it was refused. */
sealed interface EnvelopeResult {
    /** Signature, bounds and epoch all passed. [payload] is a copy; the caller still parses it completely. */
    class Verified(val keyId: String, val epoch: Long, payload: ByteArray) : EnvelopeResult {
        private val bytes = payload.copyOf()
        val payload: ByteArray get() = bytes.copyOf()
        override fun toString(): String = "Verified($keyId, epoch $epoch, ${bytes.size} bytes)"
    }

    data class Refused(val reason: EnvelopeRefusal) : EnvelopeResult
}

/**
 * The signed-envelope format for downloaded data (IMP-17.04, IMPLEMENTATION-BASELINE-495). Canonical bytes, big-endian:
 *
 * `"GRSG"` · format u8 (1) · purpose u8 · schema u16 · subject length u8 + ASCII · key id length u8 + ASCII ·
 * epoch u64 · payload length u32 · payload · signature length u8 · DER ECDSA signature
 *
 * The signature is SHA256withECDSA over every byte before the signature length, exactly as received: nothing is
 * re-serialized, so equal content has one encoding. Ed25519 is not used because Android's `Signature` lists it only
 * from API 33 and this app supports API 30. Trailing bytes, truncation, a non-minimal DER signature, an unknown,
 * retired or cross-purpose key and an epoch that does not move forward are all refused (INV-114, INV-126, INV-214).
 */
object SignedEnvelope {
    const val FORMAT = 1
    const val ALGORITHM = "SHA256withECDSA"

    /** DEVICE-CATALOG-UPDATES.md §3: the compressed envelope bound. A caller may only tighten it. */
    const val MAX_PAYLOAD = 8 * 1024 * 1024

    private const val MAGIC = 0x47525347 // GRSG
    private const val MAX_SUBJECT = 64
    private const val MAX_KEY_ID = 32
    private const val MAX_SIGNATURE = 72
    private const val MIN_SIGNATURE = 8
    private const val MAX_HEADER = 4 + 1 + 1 + 2 + 1 + MAX_SUBJECT + 1 + MAX_KEY_ID + 8 + 4
    private val SUBJECT = Regex("[a-z0-9](?:[a-z0-9.-]{0,62}[a-z0-9])?")
    private val KEY_ID = Regex("[a-z0-9](?:[a-z0-9-]{0,30}[a-z0-9])?")

    internal fun validId(id: String): Boolean = id.length <= MAX_KEY_ID && KEY_ID.matches(id)

    /** The exact bytes a signer signs, or null when a field is outside its grammar or bound. */
    fun unsigned(purpose: EnvelopePurpose, subject: String, schema: Int, keyId: String, epoch: Long, payload: ByteArray): ByteArray? {
        if (!SUBJECT.matches(subject) || !validId(keyId) || schema !in 0..0xffff || epoch < 0 || payload.size > MAX_PAYLOAD) return null
        val subjectBytes = subject.toByteArray(Charsets.US_ASCII)
        val idBytes = keyId.toByteArray(Charsets.US_ASCII)
        return ByteBuffer.allocate(4 + 1 + 1 + 2 + 1 + subjectBytes.size + 1 + idBytes.size + 8 + 4 + payload.size).apply {
            putInt(MAGIC)
            put(FORMAT.toByte())
            put(purpose.code.toByte())
            putShort(schema.toShort())
            put(subjectBytes.size.toByte()); put(subjectBytes)
            put(idBytes.size.toByte()); put(idBytes)
            putLong(epoch)
            putInt(payload.size)
            put(payload)
        }.array()
    }

    /** [unsigned] followed by its DER [signature], or null when the signature is not canonical DER. */
    fun seal(unsigned: ByteArray, signature: ByteArray): ByteArray? {
        if (!canonicalDer(signature)) return null
        return ByteBuffer.allocate(unsigned.size + 1 + signature.size).put(unsigned).put(signature.size.toByte()).put(signature).array()
    }

    /** Verifies [bytes] completely before returning any of the payload. */
    fun verify(bytes: ByteArray, expected: EnvelopeExpectation, ring: EnvelopeKeyRing): EnvelopeResult {
        val limit = minOf(expected.maxPayload, MAX_PAYLOAD)
        if (bytes.size > MAX_HEADER + limit + 1 + MAX_SIGNATURE) return refuse(EnvelopeRefusal.TOO_LARGE)
        val input = ByteBuffer.wrap(bytes)
        fun has(count: Int) = input.remaining() >= count
        if (!has(4)) return refuse(EnvelopeRefusal.TRUNCATED)
        if (input.int != MAGIC) return refuse(EnvelopeRefusal.BAD_MAGIC)
        if (!has(4)) return refuse(EnvelopeRefusal.TRUNCATED)
        if (input.get().toInt() != FORMAT) return refuse(EnvelopeRefusal.UNSUPPORTED_FORMAT)
        if (input.get().toInt() != expected.purpose.code) return refuse(EnvelopeRefusal.WRONG_PURPOSE)
        if ((input.short.toInt() and 0xffff) != expected.schema) return refuse(EnvelopeRefusal.WRONG_SCHEMA)
        if (!has(1)) return refuse(EnvelopeRefusal.TRUNCATED)
        val subjectSize = input.get().toInt() and 0xff
        if (subjectSize !in 1..MAX_SUBJECT) return refuse(EnvelopeRefusal.WRONG_SUBJECT)
        if (!has(subjectSize)) return refuse(EnvelopeRefusal.TRUNCATED)
        val subject = ascii(input, subjectSize)
        if (subject != expected.subject) return refuse(EnvelopeRefusal.WRONG_SUBJECT)
        if (!has(1)) return refuse(EnvelopeRefusal.TRUNCATED)
        val keyIdSize = input.get().toInt() and 0xff
        if (keyIdSize !in 1..MAX_KEY_ID) return refuse(EnvelopeRefusal.BAD_KEY_ID)
        if (!has(keyIdSize)) return refuse(EnvelopeRefusal.TRUNCATED)
        val keyId = ascii(input, keyIdSize)
        if (keyId == null || !validId(keyId)) return refuse(EnvelopeRefusal.BAD_KEY_ID)
        val key = ring.key(keyId) ?: return refuse(EnvelopeRefusal.UNKNOWN_KEY)
        if (key.purpose != expected.purpose) return refuse(EnvelopeRefusal.CROSS_PURPOSE_KEY)
        if (key.retired) return refuse(EnvelopeRefusal.RETIRED_KEY)
        if (!has(12)) return refuse(EnvelopeRefusal.TRUNCATED)
        val epoch = input.long
        if (epoch < 0) return refuse(EnvelopeRefusal.BAD_EPOCH)
        val size = input.int
        if (size < 0 || size > limit) return refuse(EnvelopeRefusal.TOO_LARGE)
        if (!has(size + 1)) return refuse(EnvelopeRefusal.TRUNCATED)
        val payloadStart = input.position()
        input.position(payloadStart + size)
        val signedEnd = input.position()
        val signatureSize = input.get().toInt() and 0xff
        if (signatureSize !in MIN_SIGNATURE..MAX_SIGNATURE) return refuse(EnvelopeRefusal.NON_CANONICAL_SIGNATURE)
        if (input.remaining() < signatureSize) return refuse(EnvelopeRefusal.TRUNCATED)
        if (input.remaining() > signatureSize) return refuse(EnvelopeRefusal.TRAILING_BYTES)
        val signature = ByteArray(signatureSize).also(input::get)
        if (!canonicalDer(signature)) return refuse(EnvelopeRefusal.NON_CANONICAL_SIGNATURE)
        val valid = try {
            Signature.getInstance(ALGORITHM).run {
                initVerify(key.publicKey)
                update(bytes, 0, signedEnd)
                verify(signature)
            }
        } catch (_: GeneralSecurityException) {
            false
        }
        if (!valid) return refuse(EnvelopeRefusal.BAD_SIGNATURE)
        // The epoch is judged only once it is authenticated: older or equal never replaces what was accepted (INV-114).
        expected.lastEpoch?.let { last ->
            if (epoch < last) return refuse(EnvelopeRefusal.OLDER_EPOCH)
            if (epoch == last) return refuse(EnvelopeRefusal.SAME_EPOCH)
        }
        return EnvelopeResult.Verified(keyId, epoch, bytes.copyOfRange(payloadStart, signedEnd))
    }

    private fun refuse(reason: EnvelopeRefusal) = EnvelopeResult.Refused(reason)

    /** The next [size] bytes (already bounded and present) as printable ASCII, or null when any byte is not. */
    private fun ascii(input: ByteBuffer, size: Int): String? {
        val raw = ByteArray(size).also(input::get)
        if (raw.any { it < 0x21 || it > 0x7e }) return null
        return String(raw, Charsets.US_ASCII)
    }

    /**
     * Strict DER for an ECDSA (r, s) pair: SEQUENCE of two positive, minimally encoded INTEGERs of at most 33 bytes,
     * nothing after them. A provider that tolerated BER would let one signature take several encodings.
     */
    internal fun canonicalDer(signature: ByteArray): Boolean {
        if (signature.size !in MIN_SIGNATURE..MAX_SIGNATURE) return false
        if (signature[0] != 0x30.toByte() || (signature[1].toInt() and 0xff) != signature.size - 2) return false
        var at = 2
        repeat(2) {
            if (at + 2 > signature.size || signature[at] != 0x02.toByte()) return false
            val length = signature[at + 1].toInt() and 0xff
            if (length !in 1..33 || at + 2 + length > signature.size) return false
            val first = signature[at + 2].toInt() and 0xff
            if (first >= 0x80) return false
            if (first == 0 && (length == 1 || (signature[at + 3].toInt() and 0xff) < 0x80)) return false
            at += 2 + length
        }
        return at == signature.size
    }
}
