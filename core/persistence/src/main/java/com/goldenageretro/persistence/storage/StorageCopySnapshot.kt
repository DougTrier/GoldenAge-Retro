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

/** A bounded immutable snapshot, or the one structural reason it cannot be trusted. Nothing is truncated. */
sealed interface StorageSnapshotCapture {
    /** Within bounds and structurally consistent; eligibility is still decided per copy at selection. */
    data class Captured(val snapshot: StorageCopySnapshot) : StorageSnapshotCapture

    /** The snapshot cannot be trusted as a whole; no partial snapshot is offered. */
    data class Refused(val reason: Reason) : StorageSnapshotCapture

    /** When several apply, the earliest declared reason is reported, so input order never changes the answer. */
    enum class Reason {
        TooManySources, TooManyCopies, AmbiguousSource, DuplicateSource, NameCollision, AmbiguousObservation,
        DuplicateObservation,
    }
}

/**
 * Current source fences plus copy observations, copied at capture so later caller changes cannot alter a selection.
 *
 * Two observations of one source path under the same full source revision are contradictory unless identical, and
 * the snapshot refuses rather than silently preferring either. Observations under different revisions are not
 * contradictory; the current fence decides which one is eligible, never recency (INV-02/03/102).
 */
class StorageCopySnapshot private constructor(
    sources: List<StorageSourceState>,
    copies: List<StorageCopyObservation>,
) {
    val sources: List<StorageSourceState> = Collections.unmodifiableList(sources)
    val copies: List<StorageCopyObservation> = Collections.unmodifiableList(copies)

    /** The reviewed bound and the only way to create a snapshot. */
    companion object {
        /** Admission bound per list per call; an admission limit, not a benchmark. */
        const val MAX_OBSERVATIONS = 1024

        /** Bounds are checked before anything is copied, so oversized input costs no proportional work. */
        fun capture(
            sources: List<StorageSourceState>,
            copies: List<StorageCopyObservation>,
        ): StorageSnapshotCapture {
            val bound = when {
                sources.size > MAX_OBSERVATIONS -> StorageSnapshotCapture.Reason.TooManySources
                copies.size > MAX_OBSERVATIONS -> StorageSnapshotCapture.Reason.TooManyCopies
                else -> null
            }
            val ownedSources = if (bound == null) sources.toList() else emptyList()
            val ownedCopies = if (bound == null) copies.toList() else emptyList()
            val refusal = bound ?: structuralRefusal(ownedSources, ownedCopies)
            return if (refusal == null) {
                StorageSnapshotCapture.Captured(StorageCopySnapshot(ownedSources, ownedCopies))
            } else {
                StorageSnapshotCapture.Refused(refusal)
            }
        }

        private fun structuralRefusal(
            sources: List<StorageSourceState>,
            copies: List<StorageCopyObservation>,
        ): StorageSnapshotCapture.Reason? {
            val names = sources.associate { it.revision.sourceId to it.names }
            val sourceReasons = sources.groupBy { it.revision.sourceId }.values.mapNotNull { sourceReason(it) }
            val remote = copies.mapNotNull { copy ->
                (copy.location as? StorageCopyLocation.Remote)?.let { it to copy }
            }
            val remoteReasons = remote.groupBy { (location, _) -> location.source }.flatMap { (revision, group) ->
                val comparison = names[revision.sourceId] ?: StorageNameComparison.Unqualified
                group.groupBy { (location, _) -> pathKey(location.path, comparison) }.values.mapNotNull { colliding ->
                    pathReason(colliding.map { it.first.path }, colliding.map { it.second })
                }
            }
            val cacheReasons = copies
                .mapNotNull { copy -> (copy.location as? StorageCopyLocation.Cache)?.let { it.entryId to copy } }
                .groupBy({ it.first }, { it.second }).values.mapNotNull { observationReason(it) }
            return (sourceReasons + remoteReasons + cacheReasons).minByOrNull { it.ordinal }
        }

        /** Unqualified or unknown policies still compare exact names, so exact duplicates are always found. */
        private fun pathKey(path: ScopedStoragePath, comparison: StorageNameComparison): List<String> =
            path.comparisonKey(comparison) ?: path.segments

        private fun sourceReason(group: List<StorageSourceState>): StorageSnapshotCapture.Reason? = when {
            group.size < 2 -> null
            group.distinct().size == 1 -> StorageSnapshotCapture.Reason.DuplicateSource
            else -> StorageSnapshotCapture.Reason.AmbiguousSource
        }

        private fun pathReason(
            paths: List<ScopedStoragePath>,
            group: List<StorageCopyObservation>,
        ): StorageSnapshotCapture.Reason? =
            if (paths.distinct().size > 1) StorageSnapshotCapture.Reason.NameCollision else observationReason(group)

        private fun observationReason(group: List<StorageCopyObservation>): StorageSnapshotCapture.Reason? = when {
            group.size < 2 -> null
            group.distinct().size == 1 -> StorageSnapshotCapture.Reason.DuplicateObservation
            else -> StorageSnapshotCapture.Reason.AmbiguousObservation
        }
    }
}
