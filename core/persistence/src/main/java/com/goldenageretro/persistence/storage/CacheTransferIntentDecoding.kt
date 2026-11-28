/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

/**
 * What [CacheTransferIntentCodec.decode] made of one record (baseline 241). A decoded intent is only the admitted
 * manifest it names: it proves no stream bytes, fsync, readback, source authority, recovery permission or launch
 * readiness, and its checksum authenticates nothing.
 */
sealed interface CacheTransferIntentDecoding {
    /** The record was canonical GARCACHE1 intent and its manifest was admitted by the unchanged capture. */
    data class DecodedIntent(val manifest: CacheTransferManifest) : CacheTransferIntentDecoding

    /** The record was refused for the first failing [reason]; nothing is repaired or guessed. */
    data class Refused(val reason: Reason) : CacheTransferIntentDecoding

    /** Reported in this checking order, so one record always yields the same reason. */
    enum class Reason {
        TooLarge, InvalidByte, Truncated, MalformedDigest, DigestMismatch, UnknownFormat, UnsupportedState,
        MalformedDecimal, DecimalOverflow, MemberCountOutOfRange, LineCountMismatch, MalformedUuid, NonPositiveFence,
        MalformedHex, MalformedMember, DuplicateMember, TotalOverflow, TotalMismatch,
    }
}
