/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.util.UUID

/** The user's configured cache budget and the existing free-space reserve, echoed exactly; no default is guessed. */
data class ManagedCachePolicy(val budgetBytes: Long, val freeSpaceReserveBytes: Long) {
    init { require(budgetBytes >= 0 && freeSpaceReserveBytes >= 0) }
}

/** What a plan must make room for. */
sealed interface ManagedCacheRequest {
    /**
     * A whole content set about to be staged. [stagingBytes] is the full staged copy (at least the complete set);
     * [publicationExtraBytes] and [rollbackExtraBytes] are further allocations that coexist with it during publication
     * and rollback. Already-resident retained copies are not counted again here. These are the caller's exact
     * requirements for the whole set, never derived from one member, and are never reduced.
     */
    data class Incoming(
        val requestId: UUID,
        val completeSetBytes: Long,
        val stagingBytes: Long,
        val publicationExtraBytes: Long,
        val rollbackExtraBytes: Long,
    ) : ManagedCacheRequest {
        init {
            require(completeSetBytes > 0 && stagingBytes >= completeSetBytes)
            require(publicationExtraBytes >= 0 && rollbackExtraBytes >= 0)
        }
    }

    /** No incoming set: plans only a reduced budget or the free-space reserve. Its new peak is zero. */
    data object Maintenance : ManagedCacheRequest
}

/** One entry a plan would evict, with the exact generation/revision execution must still find before acting. */
data class ManagedCacheVictim(val entryId: UUID, val generation: Long, val revision: Long, val allocatedBytes: Long)

/**
 * The plan's arithmetic. [budgetDemandBytes] is resident + outstanding + new peak − victim bytes and must not exceed
 * the budget; [diskDemandBytes] is outstanding + new peak + reserve − victim bytes and must not exceed [freeBytes].
 * Both demands are after the planned victims. The budget demand is never negative (victims never exceed resident);
 * the disk demand is negative when victim bytes exceed it.
 */
data class ManagedCacheAccounting(
    val freeBytes: Long,
    val residentBytes: Long,
    val outstandingReservedBytes: Long,
    val newPeakBytes: Long,
    val victimBytes: Long,
    val budgetDemandBytes: Long,
    val diskDemandBytes: Long,
)

/** The two independent limits. Meeting one never implies the other. */
enum class ManagedCacheConstraint { Budget, Disk }

/** The checked sums, in the order an overflow is reported. */
enum class ManagedCacheSum { Resident, Outstanding, Peak, BudgetDemand, DiskDemand }

/**
 * Advisory planning outcome. None reserves bytes, deletes anything, confirms freed space, acknowledges a pin or proves
 * that content exists; execution must re-read every volume, inventory, pin, lease and reservation fence atomically,
 * record eviction intent and confirm each actual release before using projected capacity (INV-08/89/90).
 */
sealed interface ManagedCachePlanResult {
    /** Both constraints are met after evicting exactly [victims], the shortest stable-LRU prefix (possibly empty). */
    data class Planned(
        val volume: ManagedCacheVolume,
        val policy: ManagedCachePolicy,
        val request: ManagedCacheRequest,
        val victims: List<ManagedCacheVictim>,
        val accounting: ManagedCacheAccounting,
    ) : ManagedCachePlanResult

    /**
     * Even evicting every candidate leaves [unmet] constraints. There is deliberately no victim list; [accounting] is
     * before any eviction and [reclaimableBytes] is the sum of every candidate.
     */
    data class InsufficientSpace(
        val volume: ManagedCacheVolume,
        val policy: ManagedCachePolicy,
        val request: ManagedCacheRequest,
        val unmet: Set<ManagedCacheConstraint>,
        val reclaimableBytes: Long,
        val accounting: ManagedCacheAccounting,
    ) : ManagedCachePlanResult

    /** A checked sum would exceed Long; nothing is wrapped, saturated or assumed to fit. */
    data class Overflow(val sum: ManagedCacheSum) : ManagedCachePlanResult

    /** The snapshot or request cannot be planned at all. */
    data class Refused(val reason: Reason) : ManagedCachePlanResult

    /** First failing admission rule, in this order. */
    enum class Reason { VolumeOffline, VolumeUnknown, FreeSpaceUnknown, DuplicateRequest }
}
