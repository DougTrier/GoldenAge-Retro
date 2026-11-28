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

/** Display/decision data only; preparation must obtain it from the original private owner in its writer. */
internal sealed interface SourcePreparationEvidence {
    data class Complete(val scope: ActionDocumentCompetitors) : SourcePreparationEvidence
    data class MatchLimit(val stamp: ActionDiscoveryStamp, val candidate: ActionDocumentEntry,
        val documentId: String, val evidenceRevision: Long) : SourcePreparationEvidence
    data class IncompleteScope(val stamp: ActionDiscoveryStamp, val candidate: ActionDocumentEntry,
        val documentId: String, val evidenceRevision: Long) : SourcePreparationEvidence
    data class Refused(val reason: ActionDocumentDiscoveryResult) : SourcePreparationEvidence
}

/** Distinct private coverage owner for generic metadata; it cannot be a descriptor-admission input. */
internal class SourceObservationDiscovery internal constructor(private val delegate: ActionDocumentDiscovery) {
    suspend fun begin(action: ScanActionSnapshot, receipt: ScanPublicationReceipt, documentId: String) = delegate.begin(action,receipt,documentId)
    suspend fun next(token: UUID) = delegate.next(token)
    fun close() = delegate.close()
    internal fun retainsCompletion(): Boolean = delegate.retainsSourceCompletion()
    internal fun retainsPreparationEvidence(): Boolean = delegate.retainsSourcePreparationEvidence()
    internal suspend fun validatePreparationInTransaction(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext) =
        delegate.validateSourcePreparationInTransaction(db,meta,caller)
    internal suspend fun validateCompletedInTransaction(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext) =
        delegate.validateSourceCompletedInTransaction(db,meta,caller)
    internal suspend fun completeInTransaction(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext,
        action: ScanActionSnapshot, receipt: ScanPublicationReceipt, documentId: String) =
        delegate.completeInTransaction(db,meta,caller,action,receipt,documentId)

    companion object {
        suspend fun forStore(store: DurableStore) = ActionDocumentDiscovery.forSourceObservations(store)
        internal suspend fun forTesting(store: DurableStore, beforePage: suspend () -> Unit = {}, rootCheckpoint: (String) -> Unit = {}) =
            ActionDocumentDiscovery.forSourceObservations(store,beforePage,rootCheckpoint)
    }
}
