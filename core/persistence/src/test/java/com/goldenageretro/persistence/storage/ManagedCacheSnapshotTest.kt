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

/** Bounded immutable capture of one volume's caller-certified inventory; model only, no filesystem is read. */
class ManagedCacheSnapshotTest {
    private fun id(value: Long) = UUID(0, value)

    private val volume = ManagedCacheVolume(id(100), 1, 1)

    private fun state(complete: Boolean = true) = ManagedCacheVolumeState(
        volume, ManagedCacheAvailability.Available, ManagedCacheFreeSpace.Known(10_000), complete,
    )

    private fun entry(number: Long, lastUse: Long = number, on: ManagedCacheVolume = volume) =
        ManagedCacheEntry(id(number), on, 1, 1, 100, completeVerified = true, pinned = false, leased = false,
            lastUseSequence = lastUse)

    private fun reservation(number: Long, bytes: Long = 50, on: ManagedCacheVolume = volume) =
        ManagedCacheReservation(id(number), on, bytes)

    private fun refused(reason: ManagedCacheCapture.Reason) = ManagedCacheCapture.Refused(reason)

    private fun capture(
        entries: List<ManagedCacheEntry> = emptyList(),
        reservations: List<ManagedCacheReservation> = emptyList(),
        protectedIds: List<UUID> = emptyList(),
        state: ManagedCacheVolumeState = state(),
    ) = ManagedCacheSnapshot.capture(state, entries, reservations, protectedIds)

    @Test fun eachListAdmitsExactly1024AndRefuses1025() {
        val entries = (1L..1025L).map { entry(it) }
        val reservations = (2001L..3025L).map { reservation(it) }
        val protectedIds = (4001L..5025L).map { id(it) }
        assertEquals("1025 entries refuse instead of truncating", refused(ManagedCacheCapture.Reason.TooManyEntries),
            capture(entries))
        assertEquals("1025 reservations refuse", refused(ManagedCacheCapture.Reason.TooManyReservations),
            capture(reservations = reservations))
        assertEquals("1025 protected IDs refuse", refused(ManagedCacheCapture.Reason.TooManyProtected),
            capture(protectedIds = protectedIds))
        assertEquals("the entry bound is reported first", refused(ManagedCacheCapture.Reason.TooManyEntries),
            capture(entries, reservations, protectedIds))
        val result = capture(entries.take(1024), reservations.take(1024), protectedIds.take(1024))
        assertTrue("1024 of each are captured", result is ManagedCacheCapture.Captured)
        val snapshot = (result as ManagedCacheCapture.Captured).snapshot
        assertEquals(1024, snapshot.entries.size)
        assertEquals(1024, snapshot.reservations.size)
        assertEquals(1024, snapshot.protectedIds.size)
    }

    @Test fun capturedListsAreOwnedAndUnmodifiable() {
        val entries = mutableListOf(entry(1))
        val reservations = mutableListOf(reservation(2))
        val protectedIds = mutableListOf(id(1))
        val result = capture(entries, reservations, protectedIds)
        assertTrue("captured", result is ManagedCacheCapture.Captured)
        val snapshot = (result as ManagedCacheCapture.Captured).snapshot
        entries += entry(3)
        reservations.clear()
        protectedIds.clear()
        assertEquals("entries are copied at capture", listOf(entry(1)), snapshot.entries)
        assertEquals("reservations are copied at capture", listOf(reservation(2)), snapshot.reservations)
        assertEquals("protected IDs are copied at capture", listOf(id(1)), snapshot.protectedIds)
        assertEquals("the volume state is kept exactly", state(), snapshot.state)
        val exposed = snapshot.entries as MutableList<ManagedCacheEntry>
        assertThrows(UnsupportedOperationException::class.java) { exposed.add(entry(4)) }
    }

    @Test fun incompleteInventoryNeverCaptures() {
        assertEquals("an incomplete inventory refuses", refused(ManagedCacheCapture.Reason.IncompleteInventory),
            capture(listOf(entry(1)), state = state(complete = false)))
        assertEquals("an empty incomplete inventory is not an empty volume",
            refused(ManagedCacheCapture.Reason.IncompleteInventory), capture(state = state(complete = false)))
        assertEquals("incompleteness outranks a foreign fence", refused(ManagedCacheCapture.Reason.IncompleteInventory),
            capture(listOf(entry(1, on = volume.copy(generation = 2))), state = state(complete = false)))
    }

    @Test fun foreignVolumeFencesRefuse() {
        assertEquals("an entry from an older volume generation is foreign",
            refused(ManagedCacheCapture.Reason.ForeignEntryFence),
            capture(listOf(entry(1), entry(2, on = volume.copy(generation = 2)))))
        assertEquals("an entry from another inventory revision is foreign",
            refused(ManagedCacheCapture.Reason.ForeignEntryFence),
            capture(listOf(entry(1, on = volume.copy(inventoryRevision = 2)))))
        assertEquals("an entry from another volume is foreign", refused(ManagedCacheCapture.Reason.ForeignEntryFence),
            capture(listOf(entry(1, on = volume.copy(volumeId = id(101))))))
        assertEquals("a reservation from another generation is foreign",
            refused(ManagedCacheCapture.Reason.ForeignReservationFence),
            capture(reservations = listOf(reservation(2, on = volume.copy(generation = 2)))))
        assertEquals("a reservation from another volume is foreign",
            refused(ManagedCacheCapture.Reason.ForeignReservationFence),
            capture(reservations = listOf(reservation(2, on = volume.copy(volumeId = id(101))))))
    }

    @Test fun repeatedIdentitiesRefuseAsDuplicateOrConflicting() {
        assertEquals("one entry twice is a duplicate", refused(ManagedCacheCapture.Reason.DuplicateEntry),
            capture(listOf(entry(1), entry(1))))
        assertEquals("one entry with two records conflicts", refused(ManagedCacheCapture.Reason.ConflictingEntry),
            capture(listOf(entry(1, lastUse = 1), entry(1, lastUse = 2))))
        val both = listOf(entry(2), entry(2), entry(1, lastUse = 1), entry(1, lastUse = 2))
        assertEquals("a conflict outranks a duplicate", refused(ManagedCacheCapture.Reason.ConflictingEntry),
            capture(both))
        assertEquals("in either order", refused(ManagedCacheCapture.Reason.ConflictingEntry), capture(both.reversed()))
        assertEquals("one reservation twice is a duplicate", refused(ManagedCacheCapture.Reason.DuplicateReservation),
            capture(reservations = listOf(reservation(2), reservation(2))))
        assertEquals("one reservation with two amounts conflicts",
            refused(ManagedCacheCapture.Reason.ConflictingReservation),
            capture(reservations = listOf(reservation(2, 50), reservation(2, 60))))
        assertTrue("entry and reservation IDs are separate namespaces",
            capture(listOf(entry(1)), listOf(reservation(1))) is ManagedCacheCapture.Captured)
    }

    @Test fun protectedIdsMustBeUniqueButMayNameAbsentEntries() {
        assertEquals("a protected ID twice refuses", refused(ManagedCacheCapture.Reason.DuplicateProtected),
            capture(listOf(entry(1)), protectedIds = listOf(id(1), id(1))))
        assertTrue("a protected rollback dependency outside the inventory is accepted",
            capture(listOf(entry(1)), protectedIds = listOf(id(77))) is ManagedCacheCapture.Captured)
    }

    @Test fun valueRangesAreEnforcedAtConstruction() {
        val illegal = listOf<() -> Any>(
            { ManagedCacheVolume(id(1), 0, 1) },
            { ManagedCacheVolume(id(1), 1, 0) },
            { ManagedCacheFreeSpace.Known(-1) },
            { ManagedCacheEntry(id(1), volume, 0, 1, 1, true, false, false, 1) },
            { ManagedCacheEntry(id(1), volume, 1, 0, 1, true, false, false, 1) },
            { ManagedCacheEntry(id(1), volume, 1, 1, -1, true, false, false, 1) },
            { ManagedCacheEntry(id(1), volume, 1, 1, 1, true, false, false, -1) },
            { ManagedCacheReservation(id(1), volume, -1) },
            { ManagedCachePolicy(-1, 0) },
            { ManagedCachePolicy(0, -1) },
            { ManagedCacheRequest.Incoming(id(1), 0, 0, 0, 0) },
            { ManagedCacheRequest.Incoming(id(1), 10, 9, 0, 0) },
            { ManagedCacheRequest.Incoming(id(1), 10, 10, -1, 0) },
            { ManagedCacheRequest.Incoming(id(1), 10, 10, 0, -1) },
        )
        illegal.forEachIndexed { index, build ->
            assertThrows("illegal value $index", IllegalArgumentException::class.java) { build() }
        }
        assertEquals("zero bytes, zero use and zero limits are legal", 0L,
            ManagedCacheEntry(id(1), volume, 1, 1, 0, true, false, false, 0).allocatedBytes +
                ManagedCachePolicy(0, 0).budgetBytes + ManagedCacheFreeSpace.Known(0).bytes)
        assertEquals("staging may equal the complete set", 10L,
            ManagedCacheRequest.Incoming(id(1), 10, 10, 0, 0).stagingBytes)
    }
}
