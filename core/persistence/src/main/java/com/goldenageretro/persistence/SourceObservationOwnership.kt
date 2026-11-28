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
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class SourceOwnershipEvidence(val key: LocalLibrarySourceKey, val discovery: ActionDocumentCompetitors,
    val proofs: List<RootScopeCurrentProof>)

internal sealed interface SourceObservationOwnershipResult {
    data class Ready(val value: SourceOwnershipEvidence) : SourceObservationOwnershipResult
    data class SourceRefused(val result: ActionDocumentDiscoveryResult) : SourceObservationOwnershipResult
    data object ConflictingMetadata : SourceObservationOwnershipResult
    data object OwnershipUnresolved : SourceObservationOwnershipResult
    data object Ineligible : SourceObservationOwnershipResult
    data object StoreChanged : SourceObservationOwnershipResult
    data object Cancelled : SourceObservationOwnershipResult
}

/** Same-transaction ownership read only. Returned evidence cannot publish or create a stable identity. */
internal class SourceObservationOwnership private constructor(private val store: DurableStore, private val generation: UUID) {
    suspend fun read(discovery: SourceObservationDiscovery): SourceObservationOwnershipResult = try {
        val caller=currentCoroutineContext(); caller.ensureActive()
        store.assetTransaction { meta -> readInTransaction(this,meta,caller,discovery) }
    } catch (_: CancellationException) { SourceObservationOwnershipResult.Cancelled }

    internal suspend fun readInTransaction(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext,
        discovery: SourceObservationDiscovery): SourceObservationOwnershipResult {
        caller.ensureActive()
        if (meta.generation!=generation.toString()) return SourceObservationOwnershipResult.StoreChanged
        val current=discovery.validateCompletedInTransaction(db,meta,caller)
        val scope=(current as? ActionDocumentDiscoveryResult.Found)?.value ?: return SourceObservationOwnershipResult.SourceRefused(current)
        if (scope.evidenceRevision==null || scope.entries.size !in 1..ActionDocumentDiscovery.MAX_ENTRIES ||
            scope.entries.map { it.receipt.rootId }.toSet().size!=scope.entries.size) return SourceObservationOwnershipResult.Ineligible
        val candidate=scope.entries.singleOrNull { it.receipt==scope.candidateReceipt } ?: return SourceObservationOwnershipResult.Ineligible
        if (scope.entries.any { it.observation.copy(generationId="")!=candidate.observation.copy(generationId="") }) {
            return SourceObservationOwnershipResult.ConflictingMetadata
        }
        val proofs=ArrayList<RootScopeCurrentProof>()
        val pairs=HashSet<Pair<String,String>>()
        for (peer in scope.entries) {
            caller.ensureActive()
            if (peer.receipt==candidate.receipt) continue
            val proof=RootScopeRelationTransactions.currentProof(db,candidate.receipt.rootId,peer.receipt.rootId)
            val consumed=RootScopeProofConsumer.consume(RootScopeProofCandidate(candidate.receipt,candidate.observation,peer.receipt,peer.observation),proof,pairs)
            if (consumed !is RootScopeProofConsumerResult.Reusable || consumed.proof.proof.proofKind!=RootScopeProofKind.ProviderValidated ||
                RootScopeOwnerSelector.owner(consumed.proof)!=candidate.receipt.rootId) return SourceObservationOwnershipResult.OwnershipUnresolved
            proofs+=consumed.proof
            pairs+=consumed.proof.proof.firstRootId to consumed.proof.proof.secondRootId
        }
        caller.ensureActive()
        val namespace=candidate.root.descriptor
        val profile=namespace.androidProfile ?: return SourceObservationOwnershipResult.Ineligible
        val authority=namespace.providerAuthority ?: return SourceObservationOwnershipResult.Ineligible
        val evidence=SourceOwnershipEvidence(LocalLibrarySourceKey(profile,authority,scope.documentId),
            scope.copy(entries=scope.entries.toList()),proofs.toList())
        if (!SourceOwnershipStructure.valid(evidence)) return SourceObservationOwnershipResult.Ineligible
        return SourceObservationOwnershipResult.Ready(evidence)
    }

    companion object {
        suspend fun forStore(store: DurableStore)=SourceObservationOwnership(store,store.snapshot().generation)
        /** For a writer that already owns [generation]; reads no snapshot, so it is safe inside a transaction. */
        internal fun forGeneration(store: DurableStore, generation: UUID)=SourceObservationOwnership(store,generation)
    }
}
