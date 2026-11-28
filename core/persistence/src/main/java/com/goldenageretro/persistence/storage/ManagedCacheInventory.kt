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

/**
 * Fence of one managed cache volume: its stable UUID, the generation it was mounted/identified under and the inventory
 * revision the caller enumerated. A change in any of the three invalidates every plan made from older values.
 */
data class ManagedCacheVolume(val volumeId: UUID, val generation: Long, val inventoryRevision: Long) {
    init { require(generation > 0 && inventoryRevision > 0) }
}

/** Observed reachability. [Unknown] is neither offline nor available, and never plans (INV-02/06). */
enum class ManagedCacheAvailability { Available, Offline, Unknown }

/** Observed physical free bytes. An unknown observation is never treated as zero or as enough. */
sealed interface ManagedCacheFreeSpace {
    /** A nonnegative observation; it reserves nothing and may be stale by the time a plan is executed. */
    data class Known(val bytes: Long) : ManagedCacheFreeSpace {
        init { require(bytes >= 0) }
    }

    /** The free space could not be observed. */
    data object Unknown : ManagedCacheFreeSpace
}

/**
 * What the caller observed about the volume as a whole. [inventoryComplete] is the caller's certification that the
 * entries and reservations are the complete set for [volume]; an incomplete inventory never plans (INV-02).
 */
data class ManagedCacheVolumeState(
    val volume: ManagedCacheVolume,
    val availability: ManagedCacheAvailability,
    val freeSpace: ManagedCacheFreeSpace,
    val inventoryComplete: Boolean,
)

/**
 * One launcher-owned cache entry as durably recorded. [allocatedBytes] always counts as resident, whatever the state.
 * Only a complete and verified, unpinned, unleased entry can become an eviction candidate; [pinned] and [leased] are
 * the durable pin and an active launch/transfer lease, and nothing here clears either (INV-26/89/90).
 * [lastUseSequence] is a durable monotonic use sequence, never wall time.
 */
data class ManagedCacheEntry(
    val entryId: UUID,
    val volume: ManagedCacheVolume,
    val generation: Long,
    val revision: Long,
    val allocatedBytes: Long,
    val completeVerified: Boolean,
    val pinned: Boolean,
    val leased: Boolean,
    val lastUseSequence: Long,
) {
    init {
        require(generation > 0 && revision > 0)
        require(allocatedBytes >= 0 && lastUseSequence >= 0)
    }
}

/**
 * An outstanding reservation's bytes NOT yet allocated. Bytes it has already allocated are in some entry's
 * [ManagedCacheEntry.allocatedBytes]; counting them here too would double-count them. Only its later durable owner
 * retires a reservation, so every one counts regardless of its worker's state.
 */
data class ManagedCacheReservation(val reservationId: UUID, val volume: ManagedCacheVolume, val remainingBytes: Long) {
    init { require(remainingBytes >= 0) }
}

/** A bounded immutable inventory snapshot, or the one structural reason it cannot be trusted. Nothing is truncated. */
sealed interface ManagedCacheCapture {
    /** Within bounds, complete and consistent for one volume fence. */
    data class Captured(val snapshot: ManagedCacheSnapshot) : ManagedCacheCapture

    /** Refused as a whole; no partial snapshot is offered. */
    data class Refused(val reason: Reason) : ManagedCacheCapture

    /** When several apply, the earliest declared reason is reported, so input order never changes the answer. */
    enum class Reason {
        TooManyEntries, TooManyReservations, TooManyProtected, IncompleteInventory, ForeignEntryFence,
        ForeignReservationFence, ConflictingEntry, DuplicateEntry, ConflictingReservation, DuplicateReservation,
        DuplicateProtected,
    }
}

/**
 * One volume's complete inventory, copied at capture so later caller changes cannot alter a plan. [protectedIds] name
 * entries that must not be evicted for reasons this snapshot cannot see, such as retained previous copies or rollback
 * dependencies of an unfinished publication; an ID absent from [entries] protects nothing and is accepted.
 */
class ManagedCacheSnapshot private constructor(
    val state: ManagedCacheVolumeState,
    entries: List<ManagedCacheEntry>,
    reservations: List<ManagedCacheReservation>,
    protectedIds: List<UUID>,
) {
    val entries: List<ManagedCacheEntry> = Collections.unmodifiableList(entries)
    val reservations: List<ManagedCacheReservation> = Collections.unmodifiableList(reservations)
    val protectedIds: List<UUID> = Collections.unmodifiableList(protectedIds)

    /** The reviewed bound and the only way to create a snapshot. */
    companion object {
        /** Admission bound for each list per call; an admission limit, not a benchmark. */
        const val MAX_ITEMS = 1024

        /** Bounds are checked before anything is copied, so oversized input costs no proportional work. */
        fun capture(
            state: ManagedCacheVolumeState,
            entries: List<ManagedCacheEntry>,
            reservations: List<ManagedCacheReservation>,
            protectedIds: List<UUID>,
        ): ManagedCacheCapture {
            val bound = when {
                entries.size > MAX_ITEMS -> ManagedCacheCapture.Reason.TooManyEntries
                reservations.size > MAX_ITEMS -> ManagedCacheCapture.Reason.TooManyReservations
                protectedIds.size > MAX_ITEMS -> ManagedCacheCapture.Reason.TooManyProtected
                else -> null
            }
            val ownedEntries = if (bound == null) entries.toList() else emptyList()
            val ownedReservations = if (bound == null) reservations.toList() else emptyList()
            val ownedProtected = if (bound == null) protectedIds.toList() else emptyList()
            val refusal = bound ?: structuralRefusal(state, ownedEntries, ownedReservations, ownedProtected)
            return if (refusal == null) {
                ManagedCacheCapture.Captured(
                    ManagedCacheSnapshot(state, ownedEntries, ownedReservations, ownedProtected),
                )
            } else {
                ManagedCacheCapture.Refused(refusal)
            }
        }

        private fun structuralRefusal(
            state: ManagedCacheVolumeState,
            entries: List<ManagedCacheEntry>,
            reservations: List<ManagedCacheReservation>,
            protectedIds: List<UUID>,
        ): ManagedCacheCapture.Reason? {
            val reasons = listOfNotNull(
                ManagedCacheCapture.Reason.IncompleteInventory.takeIf { !state.inventoryComplete },
                ManagedCacheCapture.Reason.ForeignEntryFence.takeIf { entries.any { it.volume != state.volume } },
                ManagedCacheCapture.Reason.ForeignReservationFence
                    .takeIf { reservations.any { it.volume != state.volume } },
                ManagedCacheCapture.Reason.DuplicateProtected
                    .takeIf { protectedIds.distinct().size != protectedIds.size },
            ) + entries.groupBy { it.entryId }.values.mapNotNull {
                identityReason(
                    it,
                    ManagedCacheCapture.Reason.ConflictingEntry,
                    ManagedCacheCapture.Reason.DuplicateEntry,
                )
            } + reservations.groupBy { it.reservationId }.values.mapNotNull {
                identityReason(
                    it,
                    ManagedCacheCapture.Reason.ConflictingReservation,
                    ManagedCacheCapture.Reason.DuplicateReservation,
                )
            }
            return reasons.minByOrNull { it.ordinal }
        }

        /** One identity twice is a duplicate when the records are equal and a conflict when they are not. */
        private fun identityReason(
            group: List<Any>,
            conflicting: ManagedCacheCapture.Reason,
            duplicate: ManagedCacheCapture.Reason,
        ): ManagedCacheCapture.Reason? = when {
            group.size < 2 -> null
            group.distinct().size == 1 -> duplicate
            else -> conflicting
        }
    }
}
