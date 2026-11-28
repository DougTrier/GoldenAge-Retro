/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import java.util.UUID

/** A current observation, separate from durable preference and real-device route qualification. */
enum class ProviderAvailability { Ready, Missing, Offline, NeedsSetup, Unavailable }

/** Supplied by the adapter's current resolver, not inferred from import or a previous Android handoff. */
data class ProviderCandidate(
    val target: GameProviderTarget,
    val availability: ProviderAvailability,
    val supported: Boolean,
    val qualified: Boolean,
)

/** A choice is a stable target ID. Its durable CAS revision is owned by persistence, never catalog refresh. */
data class PreferredGameProvider(val targetId: UUID, val revision: Long) {
    init { require(revision > 0) }
}

/** Selected typed target, an explicit chooser, or a truthful refusal; none establishes a running game. */
sealed interface ProviderSelection {
    /** A currently resolved, supported and qualified target, still subject to dispatch-time validation. */
    data class Selected(val candidate: ProviderCandidate) : ProviderSelection
    /** Several eligible targets; selection remains the user's action. */
    data class Choose(val candidates: List<ProviderCandidate>) : ProviderSelection
    /** Desired identity is retained even when its target or prerequisites disappear. */
    data class Refused(val reason: Reason, val desiredTargetId: UUID? = null) : ProviderSelection

    /** No failure is translated into successful dispatch or a different provider selection. */
    enum class Reason {
        InvalidSnapshot, MissingTarget, Unsupported, Unqualified, Missing, Offline, NeedsSetup, Unavailable,
    }
}

/** Exact-game target selection. A lost preferred host/account never silently switches services (INV-26/89–96/123). */
object GameProviderSelection {
    const val MAX_TARGETS_PER_GAME = 64

    /** Resolve exactly the requested target; without a desired target, resolve or offer the qualified choices. */
    fun select(
        gameId: UUID,
        candidates: List<ProviderCandidate>,
        preferred: PreferredGameProvider? = null,
        explicitTargetId: UUID? = null,
    ): ProviderSelection {
        if (!valid(gameId, candidates)) return ProviderSelection.Refused(ProviderSelection.Reason.InvalidSnapshot)
        val desired = explicitTargetId ?: preferred?.targetId
        return if (desired != null) exact(candidates, desired) else automatic(candidates)
    }

    private fun automatic(candidates: List<ProviderCandidate>): ProviderSelection {
        val eligible = candidates.filter { refusal(it) == null }.sortedBy { it.target.targetId.toString() }
        return when (eligible.size) {
            0 -> ProviderSelection.Refused(ProviderSelection.Reason.Unavailable)
            1 -> ProviderSelection.Selected(eligible.single())
            else -> ProviderSelection.Choose(eligible)
        }
    }

    private fun valid(gameId: UUID, candidates: List<ProviderCandidate>): Boolean =
        candidates.size <= MAX_TARGETS_PER_GAME && candidates.all { it.target.gameId == gameId } &&
            candidates.map { it.target.targetId }.distinct().size == candidates.size &&
            candidates.map { it.target.instance.instanceId to it.target.itemId }.distinct().size == candidates.size

    private fun exact(candidates: List<ProviderCandidate>, targetId: UUID): ProviderSelection {
        val candidate = candidates.singleOrNull { it.target.targetId == targetId }
            ?: return ProviderSelection.Refused(ProviderSelection.Reason.MissingTarget, targetId)
        val reason = refusal(candidate)
        return if (reason == null) ProviderSelection.Selected(candidate)
        else ProviderSelection.Refused(reason, targetId)
    }

    private fun refusal(candidate: ProviderCandidate): ProviderSelection.Reason? = when {
        !candidate.supported -> ProviderSelection.Reason.Unsupported
        candidate.availability != ProviderAvailability.Ready -> when (candidate.availability) {
            ProviderAvailability.Missing -> ProviderSelection.Reason.Missing
            ProviderAvailability.Offline -> ProviderSelection.Reason.Offline
            ProviderAvailability.NeedsSetup -> ProviderSelection.Reason.NeedsSetup
            else -> ProviderSelection.Reason.Unavailable
        }
        !candidate.qualified -> ProviderSelection.Reason.Unqualified
        else -> null
    }
}
