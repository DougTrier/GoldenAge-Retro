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

/** Marks a checked sum that would exceed Long. Every real quantity here is nonnegative, so it cannot collide. */
private const val OVERFLOW = -1L

/**
 * Pure managed-cache capacity planner. Both the policy budget and the physical disk must hold every resident byte,
 * every outstanding reservation and the request's full staging + publication + rollback peak, the disk also keeping
 * its free-space reserve (INV-08/90/102). Eviction follows stable LRU over eligible entries only. No I/O, clock,
 * randomness, exception path or mutation: an abandoned plan leaves nothing behind to undo.
 */
object ManagedCachePlanner {
    /** Plans [request] against one captured [snapshot] under [policy]; the result is advisory (see the result KDoc). */
    fun plan(
        snapshot: ManagedCacheSnapshot,
        policy: ManagedCachePolicy,
        request: ManagedCacheRequest,
    ): ManagedCachePlanResult = when (val admission = admit(snapshot, request)) {
        is Admission.Closed -> ManagedCachePlanResult.Refused(admission.reason)
        is Admission.Open -> {
            val base = demand(snapshot, policy, request, admission.freeBytes)
            val overflowed = base.overflowed()
            if (overflowed == null) {
                choose(snapshot, policy, request, base)
            } else {
                ManagedCachePlanResult.Overflow(overflowed)
            }
        }
    }

    private sealed interface Admission {
        data class Open(val freeBytes: Long) : Admission
        data class Closed(val reason: ManagedCachePlanResult.Reason) : Admission
    }

    /** Unknown is never offline and never available; an unknown free space is never treated as zero or enough. */
    private fun admit(snapshot: ManagedCacheSnapshot, request: ManagedCacheRequest): Admission {
        val freeSpace = snapshot.state.freeSpace
        val duplicate = request is ManagedCacheRequest.Incoming &&
            snapshot.reservations.any { it.reservationId == request.requestId }
        return when {
            snapshot.state.availability == ManagedCacheAvailability.Offline ->
                Admission.Closed(ManagedCachePlanResult.Reason.VolumeOffline)
            snapshot.state.availability == ManagedCacheAvailability.Unknown ->
                Admission.Closed(ManagedCachePlanResult.Reason.VolumeUnknown)
            freeSpace !is ManagedCacheFreeSpace.Known ->
                Admission.Closed(ManagedCachePlanResult.Reason.FreeSpaceUnknown)
            duplicate -> Admission.Closed(ManagedCachePlanResult.Reason.DuplicateRequest)
            else -> Admission.Open(freeSpace.bytes)
        }
    }

    /** The checked sums before any eviction; a value of [OVERFLOW] marks the sum that could not be represented. */
    private class Demand(
        val freeBytes: Long,
        val resident: Long,
        val outstanding: Long,
        val peak: Long,
        val budget: Long,
        val disk: Long,
    ) {
        fun overflowed(): ManagedCacheSum? = listOf(
            ManagedCacheSum.Resident to resident,
            ManagedCacheSum.Outstanding to outstanding,
            ManagedCacheSum.Peak to peak,
            ManagedCacheSum.BudgetDemand to budget,
            ManagedCacheSum.DiskDemand to disk,
        ).firstOrNull { it.second == OVERFLOW }?.first

        fun accounting(victimBytes: Long) = ManagedCacheAccounting(
            freeBytes, resident, outstanding, peak, victimBytes, budget - victimBytes, disk - victimBytes,
        )

        /** Victim bytes never exceed resident, so neither subtraction can overflow; free + victims is never formed. */
        fun unmet(policy: ManagedCachePolicy, victimBytes: Long): Set<ManagedCacheConstraint> = listOfNotNull(
            ManagedCacheConstraint.Budget.takeIf { budget - victimBytes > policy.budgetBytes },
            ManagedCacheConstraint.Disk.takeIf { disk - victimBytes > freeBytes },
        ).toSet()
    }

    private fun demand(
        snapshot: ManagedCacheSnapshot,
        policy: ManagedCachePolicy,
        request: ManagedCacheRequest,
        freeBytes: Long,
    ): Demand {
        val resident = checkedSum(snapshot.entries.map { it.allocatedBytes })
        val outstanding = checkedSum(snapshot.reservations.map { it.remainingBytes })
        val peak = when (request) {
            is ManagedCacheRequest.Incoming ->
                checkedSum(listOf(request.stagingBytes, request.publicationExtraBytes, request.rollbackExtraBytes))
            ManagedCacheRequest.Maintenance -> 0L
        }
        val budget = checkedSum(listOf(resident, outstanding, peak))
        val disk = checkedSum(listOf(outstanding, peak, policy.freeSpaceReserveBytes))
        return Demand(freeBytes, resident, outstanding, peak, budget, disk)
    }

    /** Sum of nonnegative values, or [OVERFLOW] if any input is [OVERFLOW] or the total exceeds Long. */
    private fun checkedSum(values: List<Long>): Long = values.fold(0L) { total, value ->
        if (total == OVERFLOW || value == OVERFLOW || value > Long.MAX_VALUE - total) OVERFLOW else total + value
    }

    /** Stable LRU: durable last-use sequence, then UUID text; never input order, wall time or signed UUID order. */
    private val LEAST_RECENTLY_USED = compareBy<ManagedCacheEntry>({ it.lastUseSequence }, { it.entryId.toString() })

    /**
     * Pinned, leased, protected, incomplete/unverified and zero-byte entries are never candidates, but their bytes stay
     * resident. Nothing here unpins, retires a lease or cleans up a partial entry (INV-26/89/90).
     */
    private fun candidates(snapshot: ManagedCacheSnapshot): List<ManagedCacheEntry> {
        val protectedIds = snapshot.protectedIds.toSet()
        return snapshot.entries.filter {
            it.completeVerified && !it.pinned && !it.leased && it.entryId !in protectedIds && it.allocatedBytes > 0
        }.sortedWith(LEAST_RECENTLY_USED)
    }

    /** The shortest LRU prefix meeting both constraints, or the constraints still unmet after every candidate. */
    private fun choose(
        snapshot: ManagedCacheSnapshot,
        policy: ManagedCachePolicy,
        request: ManagedCacheRequest,
        base: Demand,
    ): ManagedCachePlanResult {
        val ordered = candidates(snapshot)
        val prefixBytes = ordered.runningFold(0L) { total, entry -> total + entry.allocatedBytes }
        val length = prefixBytes.indexOfFirst { base.unmet(policy, it).isEmpty() }
        val volume = snapshot.state.volume
        return if (length < 0) {
            ManagedCachePlanResult.InsufficientSpace(
                volume, policy, request, base.unmet(policy, prefixBytes.last()), prefixBytes.last(), base.accounting(0),
            )
        } else {
            val victims = ordered.take(length).map {
                ManagedCacheVictim(it.entryId, it.generation, it.revision, it.allocatedBytes)
            }
            ManagedCachePlanResult.Planned(
                volume, policy, request, Collections.unmodifiableList(victims), base.accounting(prefixBytes[length]),
            )
        }
    }
}
