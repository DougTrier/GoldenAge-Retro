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

/** Which tier supplied the chosen copy. A remote tier is never a substitute edition or another game. */
enum class StorageCopyRoute { Cache, Preferred, Alternate }

/** Why a copy of exactly the requested set is not usable; each stays distinct (unknown is never offline). */
enum class StorageCopyIneligibility {
    UnknownSource, StaleConfiguration, StaleObservation, UnqualifiedNames, Offline, UnknownAvailability,
    Unverified, Partial, Corrupt,
}

/**
 * One exact copy, or a truthful refusal. Every result carries the caller's desired source unchanged: an effective
 * fallback never rewrites the desired preference (INV-26/89/90). Selection proves no cache presence, hash, network,
 * referral, SMB or emulator behavior and no gameplay; it ranks caller-trusted observations only.
 */
sealed interface StorageCopySelection {
    /** The caller's desired source exactly as supplied, never the effective one. */
    val desiredSourceId: UUID?

    /** One whole eligible copy with its exact location and version; dispatch-time revalidation still applies. */
    data class Selected(
        val copy: StorageCopyObservation,
        val route: StorageCopyRoute,
        override val desiredSourceId: UUID?,
    ) : StorageCopySelection

    /** No observation is known to be the requested set; unknown identities never match. */
    data class NoMatchingCopy(override val desiredSourceId: UUID?) : StorageCopySelection

    /** Copies of the requested set exist, and every one is ineligible for the listed reasons. */
    data class NoEligibleCopy(
        val ineligible: Set<StorageCopyIneligibility>,
        override val desiredSourceId: UUID?,
    ) : StorageCopySelection
}

/**
 * Deterministic exact-copy selection: complete verified cache, then the desired (preferred) source, then other
 * sources. Ties break by stable UUID text, then cache generation or unsigned path bytes; never input order, label,
 * version text or recency. One result names one whole copy, so bytes are never mixed across sources. Pure: no I/O,
 * clock, randomness or preference write.
 */
object StorageCopySelector {
    /** Selects one copy of exactly [requested]; [desiredSourceId] ranks and is echoed, never written. */
    fun select(
        snapshot: StorageCopySnapshot,
        requested: ContentSetIdentity,
        desiredSourceId: UUID?,
    ): StorageCopySelection {
        val current = snapshot.sources.associateBy { it.revision.sourceId }
        val wanted = StorageCopyIdentity.Known(requested)
        val matching = snapshot.copies.filter { it.identity == wanted }
        val verdicts = matching.map { it to ineligibility(it, current) }
        val chosen = verdicts.filter { it.second == null }
            .map { candidate(it.first, desiredSourceId) }
            .minWithOrNull(CANDIDATE_ORDER)
        return when {
            chosen != null -> StorageCopySelection.Selected(chosen.copy, chosen.route, desiredSourceId)
            matching.isEmpty() -> StorageCopySelection.NoMatchingCopy(desiredSourceId)
            else -> StorageCopySelection.NoEligibleCopy(verdicts.mapNotNull { it.second }.toSet(), desiredSourceId)
        }
    }

    private class Candidate(
        val copy: StorageCopyObservation,
        val route: StorageCopyRoute,
        val stableId: String,
        val generation: Long,
        val path: ScopedStoragePath?,
    )

    private val CANDIDATE_ORDER = Comparator<Candidate> { left, right ->
        compareValuesBy(left, right, { it.route }, { it.stableId }, { it.generation }, { it.path })
    }

    private fun candidate(copy: StorageCopyObservation, desiredSourceId: UUID?): Candidate =
        when (val location = copy.location) {
            is StorageCopyLocation.Cache ->
                Candidate(copy, StorageCopyRoute.Cache, location.entryId.toString(), location.generation, null)
            is StorageCopyLocation.Remote -> {
                val sourceId = location.source.sourceId
                val route = if (sourceId == desiredSourceId) StorageCopyRoute.Preferred else StorageCopyRoute.Alternate
                Candidate(copy, route, sourceId.toString(), 0, location.path)
            }
        }

    private fun ineligibility(
        copy: StorageCopyObservation,
        current: Map<UUID, StorageSourceState>,
    ): StorageCopyIneligibility? = when (val location = copy.location) {
        is StorageCopyLocation.Cache -> integrity(copy.integrity)
        is StorageCopyLocation.Remote ->
            fence(location.source, current[location.source.sourceId]) ?: integrity(copy.integrity)
    }

    /**
     * First failing fence in fixed order; a source absent from the snapshot is unknown, not offline. Any difference
     * other than the observation revision (kind or configuration) is a stale configuration; an observation revision
     * newer or older than the current one is equally stale, so recency never wins.
     */
    private fun fence(observed: StorageSourceRevision, current: StorageSourceState?): StorageCopyIneligibility? = when {
        current == null -> StorageCopyIneligibility.UnknownSource
        current.revision.copy(observationRevision = observed.observationRevision) != observed ->
            StorageCopyIneligibility.StaleConfiguration
        current.revision != observed -> StorageCopyIneligibility.StaleObservation
        current.names == StorageNameComparison.Unqualified -> StorageCopyIneligibility.UnqualifiedNames
        current.availability == StorageAvailability.Offline -> StorageCopyIneligibility.Offline
        current.availability == StorageAvailability.Unknown -> StorageCopyIneligibility.UnknownAvailability
        else -> null
    }

    private fun integrity(integrity: StorageCopyIntegrity): StorageCopyIneligibility? = when (integrity) {
        StorageCopyIntegrity.Verified -> null
        StorageCopyIntegrity.Unverified -> StorageCopyIneligibility.Unverified
        StorageCopyIntegrity.Partial -> StorageCopyIneligibility.Partial
        StorageCopyIntegrity.Corrupt -> StorageCopyIneligibility.Corrupt
    }
}
