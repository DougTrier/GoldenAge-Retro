/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Immutable current-proof input supplied by a later store-owned reconciliation boundary. */
internal data class RootScopeCurrentProof(
    val proof: RootScopeProof,
    val firstAvailabilityRevision: Long,
    val secondAvailabilityRevision: Long,
)

internal data class RootScopeProofCandidate(
    val firstReceipt: ScanPublicationReceipt,
    val firstObservation: ScanObservationRow,
    val secondReceipt: ScanPublicationReceipt,
    val secondObservation: ScanObservationRow,
)

internal sealed interface RootScopeProofConsumerResult {
    data class Reusable(val proof: RootScopeCurrentProof) : RootScopeProofConsumerResult
    data object InvalidCandidate : RootScopeProofConsumerResult
    data object DuplicatePair : RootScopeProofConsumerResult
    data object CapacityRefused : RootScopeProofConsumerResult
    data object ProofMissing : RootScopeProofConsumerResult
    data object ProofStaleOrUnknown : RootScopeProofConsumerResult
}

/** Pure candidate gate. It cannot read a store, invoke admission, or choose a reconciliation owner. */
internal object RootScopeProofConsumer {
    const val MAX_PAIRS = 128

    fun consume(candidate: RootScopeProofCandidate, current: RootScopeCurrentProof?, seenPairs: Set<Pair<String, String>>): RootScopeProofConsumerResult {
        val pair = canonical(candidate.firstReceipt.rootId, candidate.secondReceipt.rootId)
            ?: return RootScopeProofConsumerResult.InvalidCandidate
        if (candidate.firstObservation.generationId != candidate.firstReceipt.generationId.toString() ||
            candidate.secondObservation.generationId != candidate.secondReceipt.generationId.toString() ||
            candidate.firstObservation.documentId.isBlank() || candidate.firstObservation.documentId != candidate.secondObservation.documentId) {
            return RootScopeProofConsumerResult.InvalidCandidate
        }
        if (pair in seenPairs) return RootScopeProofConsumerResult.DuplicatePair
        if (seenPairs.size >= MAX_PAIRS) return RootScopeProofConsumerResult.CapacityRefused
        if (current == null) return RootScopeProofConsumerResult.ProofMissing
        if (current.proof.firstRootId != pair.first || current.proof.secondRootId != pair.second ||
            current.firstAvailabilityRevision != receiptRevision(candidate, pair.first) ||
            current.secondAvailabilityRevision != receiptRevision(candidate, pair.second) ||
            current.proof.relation == RootScopeRelation.Unknown) return RootScopeProofConsumerResult.ProofStaleOrUnknown
        return RootScopeProofConsumerResult.Reusable(current)
    }

    private fun receiptRevision(candidate: RootScopeProofCandidate, rootId: String) =
        if (candidate.firstReceipt.rootId == rootId) candidate.firstReceipt.rootAvailabilityRevision else candidate.secondReceipt.rootAvailabilityRevision
    private fun canonical(first: String, second: String) = if (first.isBlank() || second.isBlank() || first == second) null else if (first < second) first to second else second to first
}
