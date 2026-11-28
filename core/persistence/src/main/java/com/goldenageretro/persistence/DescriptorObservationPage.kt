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

/** An opaque, exclusive journal cursor. It has no provider or visible-order meaning. */
internal data class DescriptorObservationPageRequest(
    val receipt: ScanPublicationReceipt,
    val provenance: RootReconciliationProvenance?,
    val afterDocumentId: String? = null,
    val limit: Int = MAX_PAGE_SIZE,
)

internal sealed interface DescriptorObservationPageResult {
    data class Page(val documentIds: List<String>, val nextAfterDocumentId: String?) : DescriptorObservationPageResult
    data object Missing : DescriptorObservationPageResult
    data object Changed : DescriptorObservationPageResult
    data object Ineligible : DescriptorObservationPageResult
    data object Cancelled : DescriptorObservationPageResult
}

internal fun interface DescriptorObservationPageSource {
    suspend fun page(request: DescriptorObservationPageRequest): DescriptorObservationPageResult
}

/** Read-only bounded journal paging. It never invokes downstream descriptor processing. */
internal class StoreDescriptorObservationPages private constructor(
    private val store: DurableStore,
    private val ownerGeneration: UUID,
) : DescriptorObservationPageSource {
    companion object {
        suspend fun forStore(store: DurableStore): StoreDescriptorObservationPages =
            StoreDescriptorObservationPages(store, store.snapshot().generation)
    }

    override suspend fun page(request: DescriptorObservationPageRequest): DescriptorObservationPageResult = try {
        currentCoroutineContext().ensureActive()
        if (request.limit !in 1..MAX_PAGE_SIZE || request.afterDocumentId?.let { it.isBlank() || it.length > 4_096 } == true) {
            return DescriptorObservationPageResult.Ineligible
        }
        val result = store.assetTransaction { meta ->
            if (meta.generation != ownerGeneration.toString()) return@assetTransaction DescriptorObservationPageResult.Changed
            val receipt = ScanPublicationReceiptTransactions.receipt(this, request.receipt.rootId)
                ?: return@assetTransaction DescriptorObservationPageResult.Missing
            if (receipt != request.receipt) return@assetTransaction DescriptorObservationPageResult.Changed
            request.provenance?.let { expected ->
                val provenance = ReconciliationProvenanceQueries.current(this, receipt.rootId, expected.descriptorDocumentId)
                    ?: return@assetTransaction DescriptorObservationPageResult.Missing
                if (provenance != expected || !provenance.isBoundTo(receipt)) return@assetTransaction DescriptorObservationPageResult.Changed
            }
            val terminal = usePrepared("SELECT 1 FROM library_root root JOIN scan_generation generation ON generation.rootId=root.rootId WHERE root.rootId=? AND root.availability='available' AND root.availabilityRevision=? AND generation.generationId=? AND generation.rootAvailabilityRevision=? AND generation.state='complete_staged' AND NOT EXISTS (SELECT 1 FROM scan_frontier f WHERE f.generationId=generation.generationId AND f.state IN ('pending','leased')) AND EXISTS (SELECT 1 FROM scan_admission_checkpoint c WHERE c.rootId=generation.rootId AND c.generationId=generation.generationId AND c.phase='terminal' AND c.terminalReason='completed_frontier')") {
                it.bindText(1, receipt.rootId); it.bindLong(2, receipt.rootAvailabilityRevision); it.bindText(3, receipt.generationId.toString()); it.bindLong(4, receipt.rootAvailabilityRevision); it.step()
            }
            if (!terminal) return@assetTransaction DescriptorObservationPageResult.Changed
            val state = usePrepared("SELECT state FROM scan_descriptor_observation_state WHERE generationId=?") {
                it.bindText(1, receipt.generationId.toString()); if (it.step()) it.getText(0) else null
            } ?: return@assetTransaction DescriptorObservationPageResult.Missing
            if (state == "overflowed") return@assetTransaction DescriptorObservationPageResult.Ineligible
            if (state != "available") return@assetTransaction DescriptorObservationPageResult.Ineligible
            // Keep the cursor predicate sargable; later pages seek rather than scan earlier IDs.
            val cursorPredicate = if (request.afterDocumentId == null) "" else " AND journal.documentId>?"
            val rows = usePrepared("SELECT journal.documentId, journal.evidenceDigest, journal.grammar, observation.parentDocumentId, observation.mimeType, observation.displayName, observation.sizeBytes, observation.lastModifiedMillis, observation.flags, observation.documentId FROM scan_descriptor_observation journal LEFT JOIN scan_observation observation ON observation.generationId=journal.generationId AND observation.documentId=journal.documentId WHERE journal.generationId=? $cursorPredicate ORDER BY journal.documentId LIMIT ?") {
                it.bindText(1, receipt.generationId.toString())
                var parameter = 2
                request.afterDocumentId?.let { cursor -> it.bindText(parameter++, cursor) }
                it.bindLong(parameter, (request.limit + 1).toLong())
                buildList {
                    while (it.step()) add(Row(it.getText(0), it.getText(1), it.getText(2), nullable(it, 3), nullable(it, 4), nullable(it, 5), nullableLong(it, 6), nullableLong(it, 7), nullableLong(it, 8), !it.isNull(9)))
                }
            }
            if (rows.any { row -> !row.observationPresent || row.grammar != row.displayName?.let(DescriptorEligibility::grammarForDisplayName)?.name || row.digest != descriptorObservationEvidenceDigest(row.documentId, row.parentDocumentId, row.mimeType, row.displayName, row.sizeBytes, row.lastModifiedMillis, row.flags) }) return@assetTransaction DescriptorObservationPageResult.Changed
            val page = rows.take(request.limit)
            DescriptorObservationPageResult.Page(page.map(Row::documentId), page.lastOrNull()?.documentId?.takeIf { rows.size > request.limit })
        }
        currentCoroutineContext().ensureActive()
        result
    } catch (_: CancellationException) { DescriptorObservationPageResult.Cancelled }

    private data class Row(val documentId: String, val digest: String, val grammar: String, val parentDocumentId: String?, val mimeType: String?, val displayName: String?, val sizeBytes: Long?, val lastModifiedMillis: Long?, val flags: Long?, val observationPresent: Boolean)
    private fun nullable(statement: androidx.sqlite.SQLiteStatement, index: Int): String? = if (statement.isNull(index)) null else statement.getText(index)
    private fun nullableLong(statement: androidx.sqlite.SQLiteStatement, index: Int): Long? = if (statement.isNull(index)) null else statement.getLong(index)
}

private const val MAX_PAGE_SIZE = 200
