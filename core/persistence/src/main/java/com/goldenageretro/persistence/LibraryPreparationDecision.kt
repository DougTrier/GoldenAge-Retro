/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import com.goldenageretro.persistence.LibraryPreparationQueries.refuse

internal enum class LibraryPreparationUnresolvedReason { ConflictingMetadata, OwnershipUnresolved, MatchLimitReached }
internal sealed interface LibraryPreparationDecision {
    data class Owner(val receipt: ScanPublicationReceipt) : LibraryPreparationDecision
    data class Proof(val firstRootId: String, val secondRootId: String) : LibraryPreparationDecision
    data class Unresolved(val reason: LibraryPreparationUnresolvedReason) : LibraryPreparationDecision

    companion object {
        /** Same-writer decision only; the caller must validate the original private discovery and preparation first. */
        suspend fun evaluate(db: PooledConnection, state: LibraryPreparationRow, scope: ActionDocumentCompetitors,
            live: () -> Unit): LibraryPreparationDecision {
            if(scope.entries.size !in 1..ActionDocumentDiscovery.MAX_ENTRIES ||
                scope.entries.map { it.receipt.rootId }.toSet().size != scope.entries.size) refuse()
            if(scope.entries.any { it.observation.copy(generationId="") != scope.entries.first().observation.copy(generationId="") }) {
                return Unresolved(LibraryPreparationUnresolvedReason.ConflictingMetadata)
            }
            val entries=scope.entries.sortedBy { it.receipt.rootId }
            val cache=HashMap<Pair<String,String>,PairFact>()
            var pending: Pair<String,String>?=null
            for(candidate in entries) {
                live()
                var rejected=false; var missing: Pair<String,String>?=null
                val seen=HashSet<Pair<String,String>>()
                for(peer in entries) {
                    if(peer.receipt.rootId == candidate.receipt.rootId) continue
                    live()
                    val pair=RootScopeRelationQueries.canonical(candidate.receipt.rootId,peer.receipt.rootId) ?: refuse()
                    val fact=cache[pair] ?: readPair(db,state,candidate,peer,pair).also {
                        if(cache.size >= 136) refuse(LibraryPreparationResult.CapacityRefused)
                        cache[pair]=it
                    }
                    val consumed=RootScopeProofConsumer.consume(RootScopeProofCandidate(candidate.receipt,candidate.observation,
                        peer.receipt,peer.observation),fact.current,seen)
                    seen+=pair
                    if(consumed is RootScopeProofConsumerResult.Reusable && consumed.proof.proof.proofKind == RootScopeProofKind.ProviderValidated) {
                        if(RootScopeOwnerSelector.owner(consumed.proof) != candidate.receipt.rootId) { rejected=true; break }
                    } else if(fact.attempted) { rejected=true; break }
                    else if(consumed is RootScopeProofConsumerResult.ProofMissing || consumed is RootScopeProofConsumerResult.ProofStaleOrUnknown ||
                        consumed is RootScopeProofConsumerResult.Reusable) {
                        if(missing == null) missing=pair
                    } else refuse()
                }
                if(!rejected) {
                    if(missing == null) return Owner(candidate.receipt)
                    if(pending == null) pending=missing
                }
            }
            live()
            return pending?.let { Proof(it.first,it.second) } ?: Unresolved(LibraryPreparationUnresolvedReason.OwnershipUnresolved)
        }

        private data class PairFact(val current: RootScopeCurrentProof?, val attempted: Boolean)
        private suspend fun readPair(db: PooledConnection, state: LibraryPreparationRow, a: ActionDocumentEntry,
            b: ActionDocumentEntry, pair: Pair<String,String>): PairFact {
            // The nullable current-proof API must not turn malformed retained bytes into a missing slot.
            RootScopeRelationQueries.stored(db,pair.first,pair.second)
            val current=RootScopeRelationTransactions.currentProof(db,pair.first,pair.second)
            val fact=LibraryPreparationProofQueries.fact(db,state.actionId,pair.first,pair.second)
            if(fact?.attemptId != state.attemptId) return PairFact(current,false)
            val first=if(a.receipt.rootId == pair.first) a else b
            val second=if(a.receipt.rootId == pair.second) a else b
            if(fact.firstAvailabilityRevision != first.receipt.rootAvailabilityRevision ||
                fact.secondAvailabilityRevision != second.receipt.rootAvailabilityRevision) refuse(LibraryPreparationResult.ConstraintRefused)
            val qualified=current?.takeIf { it.proof.proofKind == RootScopeProofKind.ProviderValidated && it.proof.relation != RootScopeRelation.Unknown }
            if(fact.proofRevision == null) {
                if(qualified != null) refuse(LibraryPreparationResult.ConstraintRefused)
            } else if(qualified?.proof?.proofRevision != fact.proofRevision || qualified.proof.relation.name != fact.relation ||
                qualified.proof.proofKind.name != fact.proofKind) refuse(LibraryPreparationResult.ConstraintRefused)
            return PairFact(current,true)
        }
    }
}
