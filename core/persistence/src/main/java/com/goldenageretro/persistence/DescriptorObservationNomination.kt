/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One opaque caller-supplied identity; it has no page, provider locator, or selection order. */
internal data class DescriptorObservationNominationRequest(
    val receipt: ScanPublicationReceipt,
    val provenance: RootReconciliationProvenance?,
    val documentId: String,
)

/** Read-only finite result for one exact journal-backed observation. */
internal sealed interface DescriptorObservationNominationResult {
    data class Current(val observation: ScanObservationRow) : DescriptorObservationNominationResult
    data object Missing : DescriptorObservationNominationResult
    data object Changed : DescriptorObservationNominationResult
    data object Ineligible : DescriptorObservationNominationResult
    data object Cancelled : DescriptorObservationNominationResult
}

internal fun interface DescriptorObservationNominationSource {
    suspend fun current(request: DescriptorObservationNominationRequest): DescriptorObservationNominationResult
}

/** One-store source; it never selects, retains, or invokes a downstream seam. */
internal class StoreDescriptorObservationNominations private constructor(
    private val store: DurableStore,
    private val ownerGeneration: UUID,
    private val beforeRead: suspend () -> Unit,
) : DescriptorObservationNominationSource {
    companion object {
        suspend fun forStore(store: DurableStore): StoreDescriptorObservationNominations =
            StoreDescriptorObservationNominations(store, store.snapshot().generation, {})

        internal fun forStoreWithCheckpoint(store: DurableStore, ownerGeneration: UUID,
            beforeRead: suspend () -> Unit): StoreDescriptorObservationNominations =
            StoreDescriptorObservationNominations(store, ownerGeneration, beforeRead)
    }

    override suspend fun current(request: DescriptorObservationNominationRequest): DescriptorObservationNominationResult = try {
        currentCoroutineContext().ensureActive()
        beforeRead()
        currentCoroutineContext().ensureActive()
        val result = store.assetTransaction { meta ->
            DescriptorObservationNominationTransactions.current(this, meta, ownerGeneration, request)
        }
        currentCoroutineContext().ensureActive()
        result
    } catch (_: CancellationException) {
        DescriptorObservationNominationResult.Cancelled
    }
}

/** Shared exact nomination fences for consumers that must resolve more evidence in the same transaction. */
internal object DescriptorObservationNominationTransactions {
    suspend fun current(db: androidx.room.PooledConnection, meta: StoreMeta, ownerGeneration: UUID,
        request: DescriptorObservationNominationRequest): DescriptorObservationNominationResult = with(db) {
        if (meta.generation != ownerGeneration.toString()) return@with DescriptorObservationNominationResult.Changed
        if (request.provenance?.descriptorDocumentId?.let { it != request.documentId } == true) return@with DescriptorObservationNominationResult.Ineligible
        if (request.documentId.isBlank()) return@with DescriptorObservationNominationResult.Ineligible
        val receipt = ScanPublicationReceiptTransactions.receipt(this, request.receipt.rootId)
            ?: return@with DescriptorObservationNominationResult.Missing
        if (receipt != request.receipt) return@with DescriptorObservationNominationResult.Changed
        request.provenance?.let { expected ->
            val provenance = ReconciliationProvenanceQueries.current(this, receipt.rootId, expected.descriptorDocumentId)
                ?: return@with DescriptorObservationNominationResult.Missing
            if (provenance != expected || !provenance.isBoundTo(receipt)) return@with DescriptorObservationNominationResult.Changed
        }
        val terminal = usePrepared("SELECT 1 FROM library_root root JOIN scan_generation generation ON generation.rootId=root.rootId WHERE root.rootId=? AND root.availability='available' AND root.availabilityRevision=? AND generation.generationId=? AND generation.rootAvailabilityRevision=? AND generation.state='complete_staged' AND NOT EXISTS (SELECT 1 FROM scan_frontier f WHERE f.generationId=generation.generationId AND f.state IN ('pending','leased')) AND EXISTS (SELECT 1 FROM scan_admission_checkpoint c WHERE c.rootId=generation.rootId AND c.generationId=generation.generationId AND c.phase='terminal' AND c.terminalReason='completed_frontier')") {
            it.bindText(1, receipt.rootId); it.bindLong(2, receipt.rootAvailabilityRevision); it.bindText(3, receipt.generationId.toString()); it.bindLong(4, receipt.rootAvailabilityRevision); it.step()
        }
        if (!terminal) return@with DescriptorObservationNominationResult.Changed
        val state = usePrepared("SELECT state FROM scan_descriptor_observation_state WHERE generationId=?") {
            it.bindText(1, receipt.generationId.toString()); if (it.step()) it.getText(0) else null
        } ?: return@with DescriptorObservationNominationResult.Missing
        if (state == "overflowed") return@with DescriptorObservationNominationResult.Ineligible
        if (state != "available") return@with DescriptorObservationNominationResult.Ineligible
        val journal = usePrepared("SELECT evidenceDigest, grammar FROM scan_descriptor_observation WHERE generationId=? AND documentId=?") {
            it.bindText(1, receipt.generationId.toString()); it.bindText(2, request.documentId)
            if (it.step()) it.getText(0) to it.getText(1) else null
        } ?: return@with DescriptorObservationNominationResult.Missing
        val observation = usePrepared("SELECT generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags FROM scan_observation WHERE generationId=? AND documentId=?") {
            it.bindText(1, receipt.generationId.toString()); it.bindText(2, request.documentId)
            if (!it.step()) null else ScanObservationRow(it.getText(0), it.getText(1), if (it.isNull(2)) null else it.getText(2), if (it.isNull(3)) null else it.getText(3), if (it.isNull(4)) null else it.getText(4), if (it.isNull(5)) null else it.getLong(5), if (it.isNull(6)) null else it.getLong(6), if (it.isNull(7)) null else it.getLong(7))
        } ?: return@with DescriptorObservationNominationResult.Missing
        val grammar = observation.displayName?.let(DescriptorEligibility::grammarForDisplayName)?.name
        val digest = descriptorObservationEvidenceDigest(observation.documentId, observation.parentDocumentId, observation.mimeType,
            observation.displayName, observation.sizeBytes, observation.lastModifiedMillis, observation.flags)
        if (observation.generationId != receipt.generationId.toString() || journal != (digest to grammar)) DescriptorObservationNominationResult.Changed
        else DescriptorObservationNominationResult.Current(observation)
    }
}
