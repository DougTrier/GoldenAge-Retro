/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import com.goldenageretro.persistence.storage.CacheTransferIntentDecoding.Reason
import java.security.MessageDigest

/**
 * The GARCACHE1 byte codec of a cache transfer's INTENT (baseline 241; research: CWE-20 input validation, CWE-400
 * unbounded input). Pure: no I/O, path, clock, thread or state; the 229 manifest model is reused unchanged.
 *
 * Wire format, US-ASCII, every line ending in LF and nothing else: [MAGIC]; operation UUID; source UUID; source
 * configuration revision; source observation revision; volume UUID; volume generation; whole-set SHA-256; totalBytes;
 * memberCount; [INTENT]; then memberCount lines `memberUUID|length|sha256` in manifest order; then the lowercase
 * SHA-256 of every preceding byte (each LF included). UUIDs are the lowercase 36-character spelling, decimals are `0`
 * or start with a nonzero digit, hashes are 64 lowercase hex. No optional field, extension, CR, BOM, space, control,
 * empty or trailing line exists, and nothing is trimmed or repaired.
 *
 * Ownership: [decode] refuses input over [MAX_RECORD_BYTES] before copying, converting or hashing it, copies the rest
 * once and never retains the caller's array; [encode] returns a fresh array each call. The checksum detects accidental
 * corruption only: it authenticates no writer and proves nothing about content, source, volume or files.
 */
object CacheTransferIntentCodec {
    /** The record's first line; any other value, including a later version, is refused. */
    const val MAGIC = "GARCACHE1"

    /** The only record state; staged, ready, complete, applied or unknown states are refused. */
    const val INTENT = "intent"

    /** 128 KiB; every admitted manifest (at most 1024 members) encodes well below it. */
    const val MAX_RECORD_BYTES = 131072

    private const val HEADER_LINES = 11
    private const val OPERATION_LINE = 1
    private const val SOURCE_LINE = 2
    private const val CONFIGURATION_LINE = 3
    private const val OBSERVATION_LINE = 4
    private const val VOLUME_LINE = 5
    private const val GENERATION_LINE = 6
    private const val SET_LINE = 7
    private const val TOTAL_LINE = 8
    private const val COUNT_LINE = 9
    private const val STATE_LINE = 10
    private const val LF = '\n'
    private const val LF_BYTE: Byte = 0x0A
    private const val FIRST_VISIBLE: Byte = 0x21
    private const val LAST_VISIBLE: Byte = 0x7E
    private const val BYTE_MASK = 0xFF

    /** The canonical bytes of [manifest]'s intent, freshly allocated. */
    fun encode(manifest: CacheTransferManifest): ByteArray {
        val lines = listOf(MAGIC, "${manifest.operationId}", "${manifest.source.sourceId}",
            "${manifest.source.configurationRevision}", "${manifest.source.observationRevision}",
            "${manifest.volume.volumeId}", "${manifest.volume.generation}", manifest.contentSetSha256.hex,
            "${manifest.totalBytes}", "${manifest.members.size}", INTENT) +
            manifest.members.map { "${it.memberId}|${it.length}|${it.sha256.hex}" }
        val body = lines.joinToString("") { "$it$LF" }.toByteArray(Charsets.US_ASCII)
        return body + "${sha256(body, body.size)}$LF".toByteArray(Charsets.US_ASCII)
    }

    /** The intent [record] holds, or the first reason it is refused; invalid input never throws. */
    fun decode(record: ByteArray): CacheTransferIntentDecoding =
        if (record.size > MAX_RECORD_BYTES) {
            CacheTransferIntentDecoding.Refused(Reason.TooLarge)
        } else {
            try {
                CacheTransferIntentDecoding.DecodedIntent(parse(record.copyOf()))
            } catch (refused: CacheTransferIntentRefused) {
                CacheTransferIntentDecoding.Refused(refused.reason)
            }
        }

    /** Byte gate, then the digest over every byte before the digest line, then the fields. */
    private fun parse(owned: ByteArray): CacheTransferManifest {
        refuseIntentIf(owned.any { it != LF_BYTE && it !in FIRST_VISIBLE..LAST_VISIBLE }, Reason.InvalidByte)
        val text = String(owned, Charsets.US_ASCII)
        refuseIntentIf(!text.endsWith(LF), Reason.Truncated)
        val digestStart = text.lastIndexOf(LF, text.length - 2) + 1
        refuseIntentIf(digestStart == 0, Reason.Truncated)
        val digest = text.substring(digestStart, text.length - 1)
        refuseIntentIf(!digest.matches(DIGEST), Reason.MalformedDigest)
        refuseIntentIf(sha256(owned, digestStart) != digest, Reason.DigestMismatch)
        return fields(text.substring(0, digestStart))
    }

    /** The header is bounded and checked before any member line is split or parsed. */
    private fun fields(body: String): CacheTransferManifest {
        val lines = body.count { it == LF }
        refuseIntentIf(lines < HEADER_LINES, Reason.Truncated)
        val header = body.split(LF, limit = HEADER_LINES + 1)
        refuseIntentIf(header[0] != MAGIC, Reason.UnknownFormat)
        refuseIntentIf(header[STATE_LINE] != INTENT, Reason.UnsupportedState)
        val count = CacheTransferIntentFields.decimal(header[COUNT_LINE])
        refuseIntentIf(count !in 1..CacheTransferManifest.MAX_MEMBERS, Reason.MemberCountOutOfRange)
        refuseIntentIf(lines.toLong() != HEADER_LINES + count, Reason.LineCountMismatch)
        return manifest(header, header[HEADER_LINES].split(LF).dropLast(1))
    }

    private fun manifest(header: List<String>, memberLines: List<String>): CacheTransferManifest {
        val operation = CacheTransferIntentFields.uuid(header[OPERATION_LINE])
        val source = CacheTransferSourceFence(CacheTransferIntentFields.uuid(header[SOURCE_LINE]),
            CacheTransferIntentFields.positive(header[CONFIGURATION_LINE]),
            CacheTransferIntentFields.positive(header[OBSERVATION_LINE]))
        val volume = CacheTransferVolumeFence(CacheTransferIntentFields.uuid(header[VOLUME_LINE]),
            CacheTransferIntentFields.positive(header[GENERATION_LINE]))
        val set = CacheTransferIntentFields.sha256(header[SET_LINE])
        val total = CacheTransferIntentFields.decimal(header[TOTAL_LINE])
        val members = memberLines.map(CacheTransferIntentFields::member)
        val manifest = when (val admission = CacheTransferManifest.capture(operation, source, volume, set, members)) {
            is CacheTransferAdmission.Admitted -> admission.manifest
            is CacheTransferAdmission.Refused -> throw CacheTransferIntentRefused(refusal(admission.reason))
        }
        refuseIntentIf(manifest.totalBytes != total, Reason.TotalMismatch)
        return manifest
    }

    /** The unchanged capture's reasons; the count reasons cannot occur after the header's range check. */
    private fun refusal(reason: CacheTransferAdmission.Reason): Reason = when (reason) {
        CacheTransferAdmission.Reason.DuplicateMember -> Reason.DuplicateMember
        CacheTransferAdmission.Reason.TotalOverflow -> Reason.TotalOverflow
        CacheTransferAdmission.Reason.NoMembers, CacheTransferAdmission.Reason.TooManyMembers ->
            Reason.MemberCountOutOfRange
    }

    private val DIGEST = Regex("[0-9a-f]{64}")

    private fun sha256(bytes: ByteArray, length: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes, 0, length)
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and BYTE_MASK) }
    }
}
