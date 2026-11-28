/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.nio.ByteBuffer
import java.util.UUID

/** Stable stored outcome codes; Pending never means a provider request may resume itself. */
enum class ScrapeRunDisposition(val wire: Int) {
    PENDING(0), SAVED(1), NOT_FOUND(ScrapeItemWire.NOT_FOUND),
    SKIPPED(ScrapeItemWire.SKIPPED), FAILED(ScrapeItemWire.FAILED),
}

/** One immutable per-target receipt, within the already reserved128 logical bytes. */
data class ScrapeRunItem(val pending: ScrapeRunPending, val identityLinkRevision: Long,
    val claimRevision: Long, val disposition: ScrapeRunDisposition, val requests: Long,
    val finishOperationId: UUID?) {
    init {
        require(pending.ordinal >= 0 && identityLinkRevision > 0 && claimRevision > 0 && requests >= 0)
        require((disposition == ScrapeRunDisposition.PENDING) == (finishOperationId == null))
        require(finishOperationId != pending.attemptId)
        if (disposition == ScrapeRunDisposition.PENDING || disposition == ScrapeRunDisposition.SKIPPED)
            require(requests == 0L)
    }
}

/** Acknowledges a known local outcome only; this command cannot perform or authorize provider I/O. */
data class ScrapeRunCompletion(val operationId: UUID, val identity: ScrapeRunIdentity,
    val pending: ScrapeRunPending, val disposition: ScrapeRunDisposition, val requests: Long) {
    init {
        require(disposition != ScrapeRunDisposition.PENDING && requests >= 0)
        require(disposition != ScrapeRunDisposition.SKIPPED || requests == 0L)
        require(operationId != pending.attemptId && operationId != identity.jobId)
    }
}

/** Fixed UUID bytes; no permissive text parsing or caller-owned byte arrays cross this boundary. */
internal object ScrapeItemWire {
    const val UUID_BYTES = 16
    const val NOT_FOUND = 2
    const val SKIPPED = 3
    const val FAILED = 4

    fun bytes(id: UUID): ByteArray = ByteBuffer.allocate(UUID_BYTES)
        .putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).array()

    fun uuid(bytes: ByteArray): UUID {
        require(bytes.size == UUID_BYTES)
        return ByteBuffer.wrap(bytes).let { UUID(it.long, it.long) }
    }
}
