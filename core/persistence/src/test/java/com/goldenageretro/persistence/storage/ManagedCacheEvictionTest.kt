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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stable LRU victim choice, protected entries and truthful insufficiency. Expected victims are hand-derived from
 * CONTRACT-228. A plan is advisory: nothing is deleted, unpinned or released by these model tests.
 */
class ManagedCacheEvictionTest {
    private fun id(value: Long) = UUID(0, value)

    private val volume = ManagedCacheVolume(id(100), 1, 1)

    private fun entry(
        entryId: UUID,
        bytes: Long,
        lastUse: Long,
        complete: Boolean = true,
        pinned: Boolean = false,
        leased: Boolean = false,
    ) = ManagedCacheEntry(entryId, volume, 1, 1, bytes, complete, pinned, leased, lastUse)

    private fun snapshot(
        entries: List<ManagedCacheEntry>,
        protectedIds: List<UUID> = emptyList(),
    ): ManagedCacheSnapshot {
        val state = ManagedCacheVolumeState(
            volume, ManagedCacheAvailability.Available, ManagedCacheFreeSpace.Known(10_000), true,
        )
        val result = ManagedCacheSnapshot.capture(state, entries, emptyList(), protectedIds)
        assertTrue("fixture snapshot is captured: $result", result is ManagedCacheCapture.Captured)
        return (result as ManagedCacheCapture.Captured).snapshot
    }

    private fun incoming(bytes: Long) = ManagedCacheRequest.Incoming(id(900), bytes, bytes, 0, 0)

    private fun victims(result: ManagedCachePlanResult): List<UUID>? =
        (result as? ManagedCachePlanResult.Planned)?.victims?.map { it.entryId }

    private fun plan(snapshot: ManagedCacheSnapshot, budget: Long, request: ManagedCacheRequest) =
        ManagedCachePlanner.plan(snapshot, ManagedCachePolicy(budget, 0), request)

    @Test fun theShortestLeastRecentlyUsedPrefixIsChosen() {
        // resident 1000 + peak 250 = 1250 against 1000, so 250 must go;
        // LRU 1 (100) then 2 (200) is the first prefix to fit.
        val entries = listOf(entry(id(3), 300, 3), entry(id(1), 100, 1), entry(id(4), 400, 4), entry(id(2), 200, 2))
        val request = incoming(250)
        assertEquals("the shortest LRU prefix is evicted", ManagedCachePlanResult.Planned(
            volume, ManagedCachePolicy(1_000, 0), request,
            listOf(ManagedCacheVictim(id(1), 1, 1, 100), ManagedCacheVictim(id(2), 1, 1, 200)),
            ManagedCacheAccounting(10_000, 1_000, 0, 250, 300, 950, -50),
        ), plan(snapshot(entries), 1_000, request))
        assertEquals("a single larger entry is not preferred over LRU order", listOf(id(1), id(2)),
            victims(plan(snapshot(entries), 1_000, request)))
        assertEquals("nothing is evicted when the request already fits", emptyList<UUID>(),
            victims(plan(snapshot(entries), 1_250, request)))
    }

    @Test fun tiesBreakByUuidTextNotSignedOrderOrInputOrder() {
        val signedLow = UUID(-1, 0)
        val textLow = UUID(1, 0)
        val entries = listOf(entry(signedLow, 100, 5), entry(textLow, 100, 5), entry(id(3), 100, 6))
        assertEquals("equal last use breaks by UUID text", listOf(textLow),
            victims(plan(snapshot(entries), 300, incoming(100))))
        permutations(entries).forEach { order ->
            assertEquals("the same victim in every input order", listOf(textLow),
                victims(plan(snapshot(order), 300, incoming(100))))
        }
        val recent = listOf(entry(id(1), 100, 9), entry(id(2), 100, 3))
        assertEquals("last use outranks UUID text", listOf(id(2)), victims(plan(snapshot(recent), 200, incoming(100))))
    }

    @Test fun pinnedEntriesAreNeverEvicted() {
        val entries = listOf(entry(id(1), 100, 1, pinned = true), entry(id(9), 100, 9))
        assertEquals("a pinned entry is resident but never a victim", listOf(id(9)),
            victims(plan(snapshot(entries), 200, incoming(100))))
    }

    @Test fun leasedEntriesAreNeverEvicted() {
        val entries = listOf(entry(id(1), 100, 1, leased = true), entry(id(9), 100, 9))
        assertEquals("a leased entry is resident but never a victim", listOf(id(9)),
            victims(plan(snapshot(entries), 200, incoming(100))))
    }

    @Test fun protectedRollbackDependenciesAreNeverEvicted() {
        val entries = listOf(entry(id(1), 100, 1), entry(id(9), 100, 9))
        assertEquals("a protected entry is resident but never a victim", listOf(id(9)),
            victims(plan(snapshot(entries, listOf(id(1))), 200, incoming(100))))
    }

    @Test fun partialOrUnverifiedEntriesAreNeverEvictedByLru() {
        val entries = listOf(entry(id(1), 100, 1, complete = false), entry(id(9), 100, 9))
        assertEquals("an incomplete entry is resident but never an LRU victim", listOf(id(9)),
            victims(plan(snapshot(entries), 200, incoming(100))))
    }

    @Test fun zeroByteEntriesAreNotEvicted() {
        val entries = listOf(entry(id(1), 0, 1), entry(id(9), 100, 9))
        assertEquals("a zero-byte entry frees nothing and is not a victim", listOf(id(9)),
            victims(plan(snapshot(entries), 100, incoming(100))))
    }

    @Test fun protectedBytesAboveTheBudgetAreInsufficientWithoutVictims() {
        val entries = listOf(
            entry(id(1), 300, 1, pinned = true),
            entry(id(2), 200, 2, leased = true),
            entry(id(3), 100, 3),
        )
        val shrink = ManagedCacheRequest.Maintenance
        assertEquals("a budget below pinned and leased bytes is insufficient, with no victim list",
            ManagedCachePlanResult.InsufficientSpace(volume, ManagedCachePolicy(400, 0), shrink,
                setOf(ManagedCacheConstraint.Budget), 100, ManagedCacheAccounting(10_000, 600, 0, 0, 0, 600, 0)),
            plan(snapshot(entries), 400, shrink))
        assertEquals("a zero budget is insufficient while anything is pinned",
            ManagedCachePlanResult.InsufficientSpace(volume, ManagedCachePolicy(0, 0), shrink,
                setOf(ManagedCacheConstraint.Budget), 100, ManagedCacheAccounting(10_000, 600, 0, 0, 0, 600, 0)),
            plan(snapshot(entries), 0, shrink))
        assertEquals("both limits can remain unmet",
            setOf(ManagedCacheConstraint.Budget, ManagedCacheConstraint.Disk),
            (plan(snapshot(entries), 400, incoming(20_000)) as ManagedCachePlanResult.InsufficientSpace).unmet)
    }

    @Test fun maintenanceShrinksToTheBudgetAndZeroBudgetEvictsEverythingEvictable() {
        val entries = listOf(entry(id(1), 400, 1), entry(id(2), 300, 2))
        assertEquals("a shrunk budget evicts the oldest first", listOf(id(1)),
            victims(plan(snapshot(entries), 350, ManagedCacheRequest.Maintenance)))
        assertEquals("a zero budget evicts every evictable entry", ManagedCachePlanResult.Planned(
            volume, ManagedCachePolicy(0, 0), ManagedCacheRequest.Maintenance,
            listOf(ManagedCacheVictim(id(1), 1, 1, 400), ManagedCacheVictim(id(2), 1, 1, 300)),
            ManagedCacheAccounting(10_000, 700, 0, 0, 700, 0, -700),
        ), plan(snapshot(entries), 0, ManagedCacheRequest.Maintenance))
    }

    @Test fun victimsCarryTheExactRecordExecutionMustFind() {
        val recorded = ManagedCacheEntry(id(5), volume, 7, 9, 100, true, false, false, 1)
        val result = plan(snapshot(listOf(recorded)), 0, ManagedCacheRequest.Maintenance)
        assertEquals("the victim names the entry's generation and revision",
            listOf(ManagedCacheVictim(id(5), 7, 9, 100)), (result as ManagedCachePlanResult.Planned).victims)
        assertEquals("the plan keeps the original volume fence", volume, result.volume)
    }

    @Test fun abandonedPlansLeaveNothingBehind() {
        val entries = listOf(
            entry(id(1), 400, 1, pinned = true),
            entry(id(2), 300, 2, leased = true),
            entry(id(3), 200, 3),
        )
        val shared = snapshot(entries)
        // resident 900 against 700: only the 200-byte entry is evictable, and it is exactly enough.
        val first = plan(shared, 700, ManagedCacheRequest.Maintenance)
        assertEquals("an interrupted plan changes nothing it read", entries, shared.entries)
        assertEquals("the same snapshot plans the same result again", first,
            plan(shared, 700, ManagedCacheRequest.Maintenance))
        assertEquals("pins and leases survive planning", listOf(true, false, false), shared.entries.map { it.pinned })
        val exposed = (first as ManagedCachePlanResult.Planned).victims as MutableList<ManagedCacheVictim>
        assertThrows(UnsupportedOperationException::class.java) { exposed.clear() }
    }

    private fun <T> permutations(items: List<T>): List<List<T>> = if (items.size <= 1) listOf(items) else {
        items.indices.flatMap { index ->
            permutations(items.take(index) + items.drop(index + 1)).map { listOf(items[index]) + it }
        }
    }
}
