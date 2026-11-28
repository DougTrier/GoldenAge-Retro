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

/** Syntax locators plus the exact frozen descriptor whose bytes supplied them. */
internal data class DescriptorObservationReferenceLookupRequest(
    val receipt: ScanPublicationReceipt,
    val provenance: RootReconciliationProvenance?,
    val descriptor: ScanObservationRow,
    val locators: List<String>,
)

internal sealed interface DescriptorObservationReferenceLookupResult {
    /** Only this descriptor and its resolved graph; the row count is internal budget evidence. */
    data class Graph(val observations: List<ScanObservationRow>, val fetchedRows: Int) : DescriptorObservationReferenceLookupResult
    data object Missing : DescriptorObservationReferenceLookupResult
    data object Changed : DescriptorObservationReferenceLookupResult
    data object Ineligible : DescriptorObservationReferenceLookupResult
    data object Ambiguous : DescriptorObservationReferenceLookupResult
    data object ReferenceIneligible : DescriptorObservationReferenceLookupResult
    data object LimitReached : DescriptorObservationReferenceLookupResult
    data object Cancelled : DescriptorObservationReferenceLookupResult
}

/** No provider, durable write, full-generation materialization or retained graph. */
internal class StoreDescriptorObservationReferenceLookup private constructor(
    private val store: DurableStore,
    private val ownerGeneration: UUID,
    private val checkpoint: () -> Unit,
) {
    companion object {
        private const val DIRECTORY_MIME = "vnd.android.document/directory"
        private const val MAX_FETCHED_ROWS = 512

        suspend fun forStore(store: DurableStore): StoreDescriptorObservationReferenceLookup =
            StoreDescriptorObservationReferenceLookup(store, store.snapshot().generation, {})

        internal suspend fun forStoreWithCheckpoint(store: DurableStore, checkpoint: () -> Unit): StoreDescriptorObservationReferenceLookup =
            StoreDescriptorObservationReferenceLookup(store, store.snapshot().generation, checkpoint)
    }

    suspend fun resolve(request: DescriptorObservationReferenceLookupRequest): DescriptorObservationReferenceLookupResult = try {
        // Store transactions intentionally protect writes from cancellation. This read-only operation
        // must still observe its original caller between bounded probes, not that NonCancellable job.
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val locators = request.locators.take(65)
        if (locators.size !in 1..64 || locators.distinct().size != locators.size ||
            request.descriptor.documentId.isBlank() || request.descriptor.documentId.length > 4_096) {
            return DescriptorObservationReferenceLookupResult.Ineligible
        }
        val paths = locators.map { descriptorReferenceSegments(it) ?: return DescriptorObservationReferenceLookupResult.ReferenceIneligible }
        val result = store.assetTransaction { meta ->
            caller.ensureActive()
            val nominated = DescriptorObservationNominationTransactions.current(this, meta, ownerGeneration,
                DescriptorObservationNominationRequest(request.receipt, request.provenance, request.descriptor.documentId))
            val descriptor = when (nominated) {
                is DescriptorObservationNominationResult.Current -> nominated.observation
                DescriptorObservationNominationResult.Missing -> return@assetTransaction DescriptorObservationReferenceLookupResult.Missing
                DescriptorObservationNominationResult.Changed -> return@assetTransaction DescriptorObservationReferenceLookupResult.Changed
                DescriptorObservationNominationResult.Ineligible -> return@assetTransaction DescriptorObservationReferenceLookupResult.Ineligible
                DescriptorObservationNominationResult.Cancelled -> return@assetTransaction DescriptorObservationReferenceLookupResult.Cancelled
            }
            if (descriptor != request.descriptor) return@assetTransaction DescriptorObservationReferenceLookupResult.Changed
            if (descriptor.mimeType == DIRECTORY_MIME) return@assetTransaction DescriptorObservationReferenceLookupResult.Ineligible
            // Two endpoint seeks prove that every observation uses the current comparison codec.
            for (order in listOf("ASC", "DESC")) {
                val version = usePrepared("SELECT referenceKeyVersion FROM scan_observation WHERE generationId=? ORDER BY referenceKeyVersion $order LIMIT 1") {
                    it.bindText(1, request.receipt.generationId.toString()); if (it.step()) it.getText(0) else null
                }
                if (version != ReferenceNameKeys.version) return@assetTransaction DescriptorObservationReferenceLookupResult.Ineligible
            }
            val graph = linkedMapOf(descriptor.documentId to descriptor)
            val resolved = HashMap<Pair<String?, String>, ScanObservationRow>()
            val members = HashSet<String>()
            var fetchedRows = 0
            for (segments in paths) {
                var parent = descriptor.parentDocumentId
                val visited = hashSetOf(descriptor.documentId)
                parent?.let(visited::add)
                for ((index, segment) in segments.withIndex()) {
                    checkpoint()
                    caller.ensureActive()
                    val key = ReferenceNameKeys.key(segment) ?: return@assetTransaction DescriptorObservationReferenceLookupResult.ReferenceIneligible
                    val lookup = parent to key
                    val row = resolved[lookup] ?: run {
                        // Reserve the ambiguity lookahead before reading, even at the last budget slot.
                        if (fetchedRows > MAX_FETCHED_ROWS - 2) return@assetTransaction DescriptorObservationReferenceLookupResult.LimitReached
                        val candidates = usePrepared("SELECT generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags FROM scan_observation WHERE generationId=? AND parentDocumentId IS ? AND referenceNameKey=? ORDER BY documentId LIMIT 2") {
                            it.bindText(1, request.receipt.generationId.toString())
                            if (parent == null) it.bindNull(2) else it.bindText(2, requireNotNull(parent))
                            it.bindText(3, key)
                            buildList { while (it.step()) add(observation(it)) }
                        }
                        fetchedRows += candidates.size
                        if (candidates.isEmpty()) return@assetTransaction DescriptorObservationReferenceLookupResult.Missing
                        if (candidates.size != 1) return@assetTransaction DescriptorObservationReferenceLookupResult.Ambiguous
                        val match = candidates.single()
                        if (ReferenceNameKeys.key(match.displayName) != key) return@assetTransaction DescriptorObservationReferenceLookupResult.Changed
                        resolved[lookup] = match
                        match
                    }
                    if (row.displayName != segment) return@assetTransaction DescriptorObservationReferenceLookupResult.ReferenceIneligible
                    if (!visited.add(row.documentId)) return@assetTransaction DescriptorObservationReferenceLookupResult.ReferenceIneligible
                    if (index < segments.lastIndex && row.mimeType != DIRECTORY_MIME) return@assetTransaction DescriptorObservationReferenceLookupResult.ReferenceIneligible
                    if (index == segments.lastIndex && (row.mimeType == DIRECTORY_MIME || !members.add(row.documentId))) {
                        return@assetTransaction DescriptorObservationReferenceLookupResult.ReferenceIneligible
                    }
                    graph[row.documentId] = row
                    parent = row.documentId
                }
            }
            caller.ensureActive()
            DescriptorObservationReferenceLookupResult.Graph(graph.values.toList(), fetchedRows)
        }
        caller.ensureActive()
        result
    } catch (_: CancellationException) {
        DescriptorObservationReferenceLookupResult.Cancelled
    }

    private fun observation(row: androidx.sqlite.SQLiteStatement): ScanObservationRow = ScanObservationRow(
        row.getText(0), row.getText(1), text(row, 2), text(row, 3), text(row, 4), number(row, 5), number(row, 6), number(row, 7),
    )
    private fun text(row: androidx.sqlite.SQLiteStatement, index: Int): String? = if (row.isNull(index)) null else row.getText(index)
    private fun number(row: androidx.sqlite.SQLiteStatement, index: Int): Long? = if (row.isNull(index)) null else row.getLong(index)

}
