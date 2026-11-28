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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Admission, checked sums and both capacity limits. Expected values are hand-computed from CONTRACT-228. Model
 * evidence only: no bytes are reserved, freed or written, and real free space is never read.
 */
class ManagedCachePlannerTest {
    private fun id(value: Long) = UUID(0, value)

    private val volume = ManagedCacheVolume(id(100), 3, 7)
    private val max = Long.MAX_VALUE
    private val budgetOnly = setOf(ManagedCacheConstraint.Budget)
    private val diskOnly = setOf(ManagedCacheConstraint.Disk)

    private fun state(
        free: Long? = 10_000,
        availability: ManagedCacheAvailability = ManagedCacheAvailability.Available,
    ) = ManagedCacheVolumeState(
        volume, availability, free?.let { ManagedCacheFreeSpace.Known(it) } ?: ManagedCacheFreeSpace.Unknown, true,
    )

    /** A pinned entry: resident, never evictable, so a shortfall cannot be hidden by eviction. */
    private fun pinned(number: Long, bytes: Long) =
        ManagedCacheEntry(id(number), volume, 1, 1, bytes, completeVerified = true, pinned = true, leased = false,
            lastUseSequence = number)

    private fun evictable(number: Long, bytes: Long, lastUse: Long = number) =
        ManagedCacheEntry(id(number), volume, 1, 1, bytes, completeVerified = true, pinned = false, leased = false,
            lastUseSequence = lastUse)

    private fun reservation(number: Long, bytes: Long) = ManagedCacheReservation(id(number), volume, bytes)

    private fun incoming(bytes: Long, publication: Long = 0, rollback: Long = 0, number: Long = 900) =
        ManagedCacheRequest.Incoming(id(number), bytes, bytes, publication, rollback)

    private fun snapshot(
        entries: List<ManagedCacheEntry> = emptyList(),
        reservations: List<ManagedCacheReservation> = emptyList(),
        state: ManagedCacheVolumeState = state(),
    ): ManagedCacheSnapshot {
        val result = ManagedCacheSnapshot.capture(state, entries, reservations, emptyList())
        assertTrue("fixture snapshot is captured: $result", result is ManagedCacheCapture.Captured)
        return (result as ManagedCacheCapture.Captured).snapshot
    }

    private fun plan(snapshot: ManagedCacheSnapshot, budget: Long, request: ManagedCacheRequest, reserve: Long = 0) =
        ManagedCachePlanner.plan(snapshot, ManagedCachePolicy(budget, reserve), request)

    /** Accounting before any eviction; [demands] is (budget demand, disk demand), written by hand. */
    private fun accounting(free: Long, resident: Long, outstanding: Long, peak: Long, demands: Pair<Long, Long>) =
        ManagedCacheAccounting(free, resident, outstanding, peak, 0, demands.first, demands.second)

    private fun planned(
        budget: Long,
        request: ManagedCacheRequest,
        accounting: ManagedCacheAccounting,
        reserve: Long = 0,
    ) = ManagedCachePlanResult.Planned(volume, ManagedCachePolicy(budget, reserve), request, emptyList(), accounting)

    private fun insufficient(
        budget: Long,
        request: ManagedCacheRequest,
        unmet: Set<ManagedCacheConstraint>,
        accounting: ManagedCacheAccounting,
        reserve: Long = 0,
    ) = ManagedCachePlanResult.InsufficientSpace(
        volume, ManagedCachePolicy(budget, reserve), request, unmet, 0, accounting,
    )

    @Test fun exactFitOnBothLimitsPlansAndOneByteOverEitherDoesNot() {
        // resident 300 (pinned) + outstanding 200 + peak 400 = 900 budget demand; 200 + 400 + reserve 100 = 700 disk.
        val request = incoming(400)
        val entries = listOf(pinned(1, 300))
        val reservations = listOf(reservation(2, 200))
        assertEquals("exact fit on both limits plans without eviction",
            planned(900, request, accounting(700, 300, 200, 400, 900L to 700L), 100),
            plan(snapshot(entries, reservations, state(700)), 900, request, 100))
        assertEquals("one byte over the budget is insufficient",
            insufficient(899, request, budgetOnly, accounting(700, 300, 200, 400, 900L to 700L), 100),
            plan(snapshot(entries, reservations, state(700)), 899, request, 100))
        assertEquals("one byte short on disk is insufficient",
            insufficient(900, request, diskOnly, accounting(699, 300, 200, 400, 900L to 700L), 100),
            plan(snapshot(entries, reservations, state(699)), 900, request, 100))
        assertEquals("both limits one byte short report both",
            insufficient(899, request, setOf(ManagedCacheConstraint.Budget, ManagedCacheConstraint.Disk),
                accounting(699, 300, 200, 400, 900L to 700L), 100),
            plan(snapshot(entries, reservations, state(699)), 899, request, 100))
    }

    @Test fun theFreeSpaceReserveIsKeptOnDisk() {
        val tooBig = incoming(401)
        assertEquals("one byte into the reserve is insufficient",
            insufficient(10_000, tooBig, diskOnly, accounting(500, 0, 0, 401, 401L to 501L), 100),
            plan(snapshot(state = state(500)), 10_000, tooBig, 100))
        val fits = incoming(400)
        assertEquals("the reserve exactly kept plans",
            planned(10_000, fits, accounting(500, 0, 0, 400, 400L to 500L), 100),
            plan(snapshot(state = state(500)), 10_000, fits, 100))
    }

    @Test fun eachLimitBindsIndependentlyAndCanForceEviction() {
        val old = evictable(1, 500)
        val request = incoming(100)
        val victims = listOf(ManagedCacheVictim(id(1), 1, 1, 500))
        assertEquals("disk alone forces eviction",
            ManagedCachePlanResult.Planned(volume, ManagedCachePolicy(1_000, 0), request, victims,
                ManagedCacheAccounting(50, 500, 0, 100, 500, 100, -400)),
            plan(snapshot(listOf(old), state = state(50)), 1_000, request))
        assertEquals("the budget alone forces eviction",
            ManagedCachePlanResult.Planned(volume, ManagedCachePolicy(550, 0), request, victims,
                ManagedCacheAccounting(1_000, 500, 0, 100, 500, 100, -400)),
            plan(snapshot(listOf(old), state = state(1_000)), 550, request))
        assertEquals("room on both limits evicts nothing",
            planned(1_000, request, accounting(1_000, 500, 0, 100, 600L to 100L)),
            plan(snapshot(listOf(old), state = state(1_000)), 1_000, request))
    }

    @Test fun publicationAndRollbackOverlapEachCount() {
        val publication = incoming(100, publication = 30)
        assertEquals("publication overlap counts toward the budget",
            insufficient(129, publication, budgetOnly, accounting(10_000, 0, 0, 130, 130L to 130L)),
            plan(snapshot(), 129, publication))
        val rollback = incoming(100, rollback = 20)
        assertEquals("rollback overlap counts toward the budget",
            insufficient(119, rollback, budgetOnly, accounting(10_000, 0, 0, 120, 120L to 120L)),
            plan(snapshot(), 119, rollback))
        val both = ManagedCacheRequest.Incoming(id(900), 100, 120, 30, 20)
        assertEquals("staging, publication and rollback form one peak",
            planned(170, both, accounting(170, 0, 0, 170, 170L to 170L)), plan(snapshot(state = state(170)), 170, both))
        assertEquals("the peak also binds the disk",
            insufficient(10_000, both, diskOnly, accounting(169, 0, 0, 170, 170L to 170L)),
            plan(snapshot(state = state(169)), 10_000, both))
    }

    @Test fun everyOutstandingReservationCounts() {
        val request = incoming(100)
        val reservations = listOf(reservation(2, 200), reservation(3, 300))
        assertEquals("outstanding reservations count toward the budget",
            insufficient(599, request, budgetOnly, accounting(600, 0, 500, 100, 600L to 600L)),
            plan(snapshot(reservations = reservations, state = state(600)), 599, request))
        assertEquals("outstanding reservations count on disk",
            insufficient(600, request, diskOnly, accounting(599, 0, 500, 100, 600L to 600L)),
            plan(snapshot(reservations = reservations, state = state(599)), 600, request))
        assertEquals("concurrent reservations exactly fit",
            planned(600, request, accounting(600, 0, 500, 100, 600L to 600L)),
            plan(snapshot(reservations = reservations, state = state(600)), 600, request))
    }

    @Test fun anAlreadyReservedRequestIsNotAdmittedTwice() {
        val reserved = snapshot(reservations = listOf(reservation(900, 100)))
        assertEquals("the same request ID is refused", ManagedCachePlanResult.Refused(
            ManagedCachePlanResult.Reason.DuplicateRequest), plan(reserved, 10_000, incoming(100, number = 900)))
        assertEquals("a new request ID still counts the existing reservation",
            planned(10_000, incoming(100, number = 901), accounting(10_000, 0, 100, 100, 200L to 200L)),
            plan(reserved, 10_000, incoming(100, number = 901)))
        assertEquals("maintenance has no request identity", planned(10_000, ManagedCacheRequest.Maintenance,
            accounting(10_000, 0, 100, 0, 100L to 100L)), plan(reserved, 10_000, ManagedCacheRequest.Maintenance))
    }

    @Test fun everyCheckedSumRefusesItsOwnOverflow() {
        val small = incoming(1)
        assertEquals("resident bytes overflow is refused", ManagedCachePlanResult.Overflow(ManagedCacheSum.Resident),
            plan(snapshot(listOf(pinned(1, max), pinned(2, 1))), max, small))
        assertEquals("outstanding bytes overflow is refused",
            ManagedCachePlanResult.Overflow(ManagedCacheSum.Outstanding),
            plan(snapshot(reservations = listOf(reservation(2, max), reservation(3, 1))), max, small))
        assertEquals("peak overflow is refused", ManagedCachePlanResult.Overflow(ManagedCacheSum.Peak),
            plan(snapshot(), max, ManagedCacheRequest.Incoming(id(900), 1, max, 1, 0)))
        assertEquals("budget demand overflow is refused", ManagedCachePlanResult.Overflow(ManagedCacheSum.BudgetDemand),
            plan(snapshot(listOf(pinned(1, max - 10))), max, incoming(11)))
        assertEquals("disk demand overflow is refused, reserve included",
            ManagedCachePlanResult.Overflow(ManagedCacheSum.DiskDemand), plan(snapshot(), max, small, reserve = max))
        val both = snapshot(listOf(pinned(1, max), pinned(2, 1)), listOf(reservation(3, max), reservation(4, 1)))
        assertEquals("the earliest overflowing sum is reported",
            ManagedCachePlanResult.Overflow(ManagedCacheSum.Resident), plan(both, max, small))
        assertEquals("the largest representable demand is not an overflow",
            planned(max, ManagedCacheRequest.Maintenance, accounting(max, 0, 0, 0, 0L to max), max),
            plan(snapshot(state = state(max)), max, ManagedCacheRequest.Maintenance, reserve = max))
    }

    @Test fun unavailableVolumesAndUnknownFreeSpaceRefuse() {
        val request = incoming(1)
        assertEquals("an offline volume refuses", ManagedCachePlanResult.Refused(
            ManagedCachePlanResult.Reason.VolumeOffline),
            plan(snapshot(state = state(availability = ManagedCacheAvailability.Offline)), 10_000, request))
        assertEquals("an unknown volume refuses and is not offline", ManagedCachePlanResult.Refused(
            ManagedCachePlanResult.Reason.VolumeUnknown),
            plan(snapshot(state = state(availability = ManagedCacheAvailability.Unknown)), 10_000, request))
        assertEquals("unknown free space refuses without claiming space", ManagedCachePlanResult.Refused(
            ManagedCachePlanResult.Reason.FreeSpaceUnknown), plan(snapshot(state = state(null)), 10_000, request))
        assertEquals("offline is reported before unknown free space", ManagedCachePlanResult.Refused(
            ManagedCachePlanResult.Reason.VolumeOffline),
            plan(snapshot(state = state(null, ManagedCacheAvailability.Offline)), 10_000, request))
        assertEquals("offline is reported before a duplicate request", ManagedCachePlanResult.Refused(
            ManagedCachePlanResult.Reason.VolumeOffline), plan(snapshot(reservations = listOf(reservation(900, 1)),
            state = state(availability = ManagedCacheAvailability.Offline)), 10_000, incoming(1, number = 900)))
    }

    @Test fun aPlanReservesNothing() {
        val shared = snapshot(state = state(1_000))
        val first = incoming(600, number = 901)
        val second = incoming(600, number = 902)
        assertEquals("the first plan fits", planned(1_000, first, accounting(1_000, 0, 0, 600, 600L to 600L)),
            plan(shared, 1_000, first))
        assertEquals("a second plan sees the same unreserved capacity",
            planned(1_000, second, accounting(1_000, 0, 0, 600, 600L to 600L)), plan(shared, 1_000, second))
        assertEquals("the snapshot gained no reservation", emptyList<ManagedCacheReservation>(), shared.reservations)
    }
}
