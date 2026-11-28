/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Caller-provided, already-scoped stream factories. Each call must open a FRESH read-only source for exactly [member]
 * and a NEW, empty, launcher-owned staging output for it: never append, never an existing file, never an original.
 * This API cannot prove containment, exclusivity, source freshness or ownership; those are the adapter's and the
 * durable journal's gates. Every stream returned is owned and closed by the engine, exactly once.
 */
interface CacheTransferStreams {
    /** Opens the member's source for reading. */
    fun openSource(manifest: CacheTransferManifest, member: CacheTransferMember): InputStream

    /** Opens the member's new staging output. Called only after its source opened. */
    fun openStaging(manifest: CacheTransferManifest, member: CacheTransferMember): OutputStream
}

/**
 * Cooperative cancellation, read at every copy boundary. True makes the engine throw
 * [java.util.concurrent.CancellationException]; an exception thrown by the callback itself propagates unchanged.
 * A blocked stream call cannot be interrupted from here; a protocol adapter must bound it and close on cancel.
 */
fun interface CacheTransferCancellation {
    /** Whether the transfer's owner has cancelled it; the engine never clears it. */
    fun isCancelled(): Boolean
}

/** One member as observed: exactly [bytesCopied] bytes were written and hashed to [sha256], then EOF was seen. */
data class CacheTransferStagedMember(val memberId: UUID, val bytesCopied: Long, val sha256: CacheTransferSha256)

/**
 * Every member's bytes were copied, matched its exact length, ended at EOF and hashed to its expected SHA-256, and
 * every staging output was flushed and both streams closed without error. The fences and whole-set SHA-256 are echoed
 * from the manifest, not re-proved. This is observed stream-copy verification only: not fsync, readback, durable
 * publication, a receipt, resumability, current source identity or launch readiness (INV-08/90/102/128).
 */
data class CacheTransferVerifiedStaging(
    val operationId: UUID,
    val source: CacheTransferSourceFence,
    val volume: CacheTransferVolumeFence,
    val contentSetSha256: CacheTransferSha256,
    val members: List<CacheTransferStagedMember>,
    val totalBytes: Long,
)

/**
 * A member's observed content did not match its manifest. Its partial staging output is left in place for the later
 * durable journal owner; nothing is deleted or retried here. Close failures during unwinding are suppressed onto it.
 */
class CacheTransferRejection(val memberId: UUID, val reason: Reason) :
    Exception("Cache transfer member $memberId rejected: $reason") {

    /** Why the observed stream disagreed with the manifest. */
    enum class Reason { PrematureEndOfStream, TrailingData, InvalidReadCount, DigestMismatch }
}
