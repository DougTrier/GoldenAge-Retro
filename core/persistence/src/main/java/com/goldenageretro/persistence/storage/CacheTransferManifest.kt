/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.util.Collections
import java.util.UUID

private val SHA256_HEX = Regex("[0-9a-f]{64}")

/** An exact SHA-256 value as 64 lowercase hex characters; supplied qualified identity, never inferred from a name. */
@JvmInline
value class CacheTransferSha256(val hex: String) {
    init { require(hex.matches(SHA256_HEX)) }
}

/** The storage source and the configuration/observation revisions the manifest was qualified under. */
data class CacheTransferSourceFence(
    val sourceId: UUID,
    val configurationRevision: Long,
    val observationRevision: Long,
) {
    init { require(configurationRevision > 0 && observationRevision > 0) }
}

/** The managed cache volume and the generation the staging outputs belong to. */
data class CacheTransferVolumeFence(val volumeId: UUID, val generation: Long) {
    init { require(generation > 0) }
}

/** One required member of the whole set. A zero-length sidecar is still required and still verified. */
data class CacheTransferMember(val memberId: UUID, val length: Long, val sha256: CacheTransferSha256) {
    init { require(length >= 0) }
}

/** A bounded admitted manifest, or the one reason it cannot be transferred. A refused capture opens no stream. */
sealed interface CacheTransferAdmission {
    /** Every member is unique and the checked total is representable. */
    data class Admitted(val manifest: CacheTransferManifest) : CacheTransferAdmission

    /** Nothing was admitted; there is no manifest to transfer. */
    data class Refused(val reason: Reason) : CacheTransferAdmission

    /** When several apply, the earliest declared reason is reported. */
    enum class Reason { NoMembers, TooManyMembers, DuplicateMember, TotalOverflow }
}

/**
 * The exact whole set to stage: operation identity, source and volume fences, the caller-qualified whole-set SHA-256,
 * and every member in order. There are no file names or paths here; the caller's stream factory owns scope. Members
 * are copied at capture, so later caller changes cannot alter a transfer.
 */
class CacheTransferManifest private constructor(
    val operationId: UUID,
    val source: CacheTransferSourceFence,
    val volume: CacheTransferVolumeFence,
    val contentSetSha256: CacheTransferSha256,
    members: List<CacheTransferMember>,
    val totalBytes: Long,
) {
    val members: List<CacheTransferMember> = Collections.unmodifiableList(members)

    /** The reviewed member bound and the only way to create a manifest. */
    companion object {
        /** Admission bound per manifest; an admission limit, not a benchmark. */
        const val MAX_MEMBERS = 1024

        /** The member count is checked before anything is copied; the total is a checked Long sum (sets > 4 GiB). */
        fun capture(
            operationId: UUID,
            source: CacheTransferSourceFence,
            volume: CacheTransferVolumeFence,
            contentSetSha256: CacheTransferSha256,
            members: List<CacheTransferMember>,
        ): CacheTransferAdmission {
            val owned = if (members.size in 1..MAX_MEMBERS) members.toList() else emptyList()
            val total = owned.fold(0L) { sum, member ->
                if (sum < 0 || member.length > Long.MAX_VALUE - sum) OVERFLOWED else sum + member.length
            }
            val reason = when {
                members.isEmpty() -> CacheTransferAdmission.Reason.NoMembers
                members.size > MAX_MEMBERS -> CacheTransferAdmission.Reason.TooManyMembers
                owned.map { it.memberId }.distinct().size != owned.size -> CacheTransferAdmission.Reason.DuplicateMember
                total == OVERFLOWED -> CacheTransferAdmission.Reason.TotalOverflow
                else -> null
            }
            return if (reason == null) {
                CacheTransferAdmission.Admitted(
                    CacheTransferManifest(operationId, source, volume, contentSetSha256, owned, total),
                )
            } else {
                CacheTransferAdmission.Refused(reason)
            }
        }

        /** Every real length is nonnegative, so a negative running total can only mean overflow. */
        private const val OVERFLOWED = -1L
    }
}
