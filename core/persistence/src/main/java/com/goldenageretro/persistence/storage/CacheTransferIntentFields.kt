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
import java.util.UUID

/** Unwinds one decode as [CacheTransferIntentDecoding.Refused]; never escapes the codec. */
internal class CacheTransferIntentRefused(val reason: Reason) : RuntimeException()

internal fun refuseIntentIf(condition: Boolean, reason: Reason) {
    if (condition) throw CacheTransferIntentRefused(reason)
}

/**
 * Strict canonical field spellings of a GARCACHE1 record (baseline 241; research: CWE-20, and the Java UUID contract,
 * whose parser accepts aliases such as uppercase or shortened groups). Nothing is trimmed, normalized or repaired, and
 * every value is range-checked before an unchanged model constructor sees it.
 */
internal object CacheTransferIntentFields {
    private const val MEMBER_FIELDS = 3
    private val UUID_SHAPE = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val DECIMAL = Regex("0|[1-9][0-9]*")
    private val HEX64 = Regex("[0-9a-f]{64}")

    /** Exactly the lowercase 36-character spelling that parses and prints back unchanged. */
    fun uuid(text: String): UUID {
        refuseIntentIf(!text.matches(UUID_SHAPE), Reason.MalformedUuid)
        val parsed = parsedUuid(text)
        refuseIntentIf(parsed == null || parsed.toString() != text, Reason.MalformedUuid)
        return requireNotNull(parsed)
    }

    private fun parsedUuid(text: String): UUID? = try {
        UUID.fromString(text)
    } catch (_: IllegalArgumentException) {
        null
    }

    /** `0`, or a nonzero digit then digits: no sign, leading zero, space or non-ASCII digit; a checked Long. */
    fun decimal(text: String): Long {
        refuseIntentIf(!text.matches(DECIMAL), Reason.MalformedDecimal)
        val value = text.toLongOrNull()
        refuseIntentIf(value == null, Reason.DecimalOverflow)
        return requireNotNull(value)
    }

    /** A canonical decimal that is at least 1 (fence revisions and the volume generation). */
    fun positive(text: String): Long = decimal(text).also { refuseIntentIf(it <= 0, Reason.NonPositiveFence) }

    /** Exactly 64 lowercase hex characters. */
    fun sha256(text: String): CacheTransferSha256 {
        refuseIntentIf(!text.matches(HEX64), Reason.MalformedHex)
        return CacheTransferSha256(text)
    }

    /** One `memberUUID|length|sha256` line; any other field count is refused. */
    fun member(line: String): CacheTransferMember {
        val parts = line.split('|')
        refuseIntentIf(parts.size != MEMBER_FIELDS, Reason.MalformedMember)
        return CacheTransferMember(uuid(parts[0]), decimal(parts[1]), sha256(parts[2]))
    }
}
