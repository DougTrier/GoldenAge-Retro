/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertTrue

/**
 * The independently authored GARCACHE1 literal (baseline 241): its lines and its body digest were computed outside the
 * codec (analysis/scripts/literal241.py with Python hashlib) and are written here as constants, so a decode or encode
 * is checked against known bytes, not against itself. [reseal] recomputes a digest with MessageDigest so a deliberately
 * bad body reaches the field guards behind the digest; it never calls the codec.
 */
internal object CacheTransferIntentFixtures {
    const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    const val LITERAL_BODY_SHA256 = "41564561a3f785cf98c34e574ba471e6f23bb1bf3da964489ea5093735519483"
    const val LITERAL_RECORD_BYTES = 599
    const val OVER_FOUR_GIB = 4294967296L
    const val MEMBER_COUNT = 9
    const val STATE = 10
    const val FIRST_MEMBER = 11

    val LITERAL_LINES = listOf(
        "GARCACHE1",
        "00000000-0000-4241-8000-000000000001",
        "00000000-0000-4241-8000-000000000002",
        "7",
        "19",
        "00000000-0000-4241-8000-000000000003",
        "3",
        "5".repeat(64),
        "4294967301",
        "3",
        "intent",
        "00000000-0000-4241-8000-0000000000a1|4294967296|" + "a".repeat(64),
        "00000000-0000-4241-8000-0000000000a2|0|$EMPTY_SHA256",
        "00000000-0000-4241-8000-0000000000a3|5|" + "b".repeat(64),
    )

    fun uuid(text: String): UUID = UUID.fromString(text)

    fun body(lines: List<String>): ByteArray = lines.joinToString("") { "$it\n" }.toByteArray(Charsets.US_ASCII)

    /** The literal record: its lines, then the constant digest computed outside the codec. */
    fun literal(): ByteArray = body(LITERAL_LINES) + "$LITERAL_BODY_SHA256\n".toByteArray(Charsets.US_ASCII)

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and BYTE_MASK) }

    /** [lines] with a correct digest of their exact bytes, so only the deliberate change can be refused. */
    fun reseal(lines: List<String>): ByteArray = body(lines) + "${sha256(body(lines))}\n".toByteArray(Charsets.US_ASCII)

    /** [body] bytes resealed with their own digest. */
    fun resealBytes(body: ByteArray): ByteArray = body + "${sha256(body)}\n".toByteArray(Charsets.US_ASCII)

    /** The literal with line [index] replaced, resealed. */
    fun edited(index: Int, value: String): ByteArray =
        reseal(LITERAL_LINES.toMutableList().also { it[index] = value })

    fun decode(bytes: ByteArray) = CacheTransferIntentCodec.decode(bytes)

    /** The refusal reason, or null when the record decoded. */
    fun reason(bytes: ByteArray): CacheTransferIntentDecoding.Reason? =
        (decode(bytes) as? CacheTransferIntentDecoding.Refused)?.reason

    fun decoded(bytes: ByteArray): CacheTransferManifest? =
        (decode(bytes) as? CacheTransferIntentDecoding.DecodedIntent)?.manifest

    /** Every field of [manifest], in record order, for exact comparison (the manifest itself has no equality). */
    fun fields(manifest: CacheTransferManifest?): List<Any>? = manifest?.let {
        listOf(it.operationId, it.source, it.volume, it.contentSetSha256, it.totalBytes, it.members)
    }

    fun member(id: Long, length: Long, hex: String = "c".repeat(64)) =
        CacheTransferMember(UUID(0x241, id), length, CacheTransferSha256(hex))

    /** An admitted manifest; the prerequisite is that the unchanged capture admits it. */
    fun manifest(
        members: List<CacheTransferMember>,
        operation: UUID = UUID(0x241, 1),
        source: CacheTransferSourceFence = CacheTransferSourceFence(UUID(0x241, 2), 7, 19),
        volume: CacheTransferVolumeFence = CacheTransferVolumeFence(UUID(0x241, 3), 3),
        set: CacheTransferSha256 = CacheTransferSha256("5".repeat(64)),
    ): CacheTransferManifest {
        val admission = CacheTransferManifest.capture(operation, source, volume, set, members)
        assertTrue("prerequisite: the unchanged capture admits the fixture manifest: $admission",
            admission is CacheTransferAdmission.Admitted)
        return (admission as CacheTransferAdmission.Admitted).manifest
    }

    /** The literal's manifest, built from its known values without the codec. */
    fun literalManifest(): CacheTransferManifest = manifest(
        listOf(
            CacheTransferMember(uuid("00000000-0000-4241-8000-0000000000a1"), OVER_FOUR_GIB,
                CacheTransferSha256("a".repeat(64))),
            CacheTransferMember(uuid("00000000-0000-4241-8000-0000000000a2"), 0, CacheTransferSha256(EMPTY_SHA256)),
            CacheTransferMember(uuid("00000000-0000-4241-8000-0000000000a3"), 5, CacheTransferSha256("b".repeat(64))),
        ),
        operation = uuid("00000000-0000-4241-8000-000000000001"),
        source = CacheTransferSourceFence(uuid("00000000-0000-4241-8000-000000000002"), 7, 19),
        volume = CacheTransferVolumeFence(uuid("00000000-0000-4241-8000-000000000003"), 3),
    )

    private const val BYTE_MASK = 0xFF
}
