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

internal data class CurrentDocumentCompetitors(val candidateReceipt: ScanPublicationReceipt, val documentId: String, val receipts: List<ScanPublicationReceipt>)
internal sealed interface CurrentDocumentCompetitorsResult {
    data class Found(val value: CurrentDocumentCompetitors) : CurrentDocumentCompetitorsResult
    data object EvidenceIneligible : CurrentDocumentCompetitorsResult
    data object CapacityRefused : CurrentDocumentCompetitorsResult
    data object StoreChanged : CurrentDocumentCompetitorsResult
}

internal fun interface CurrentDocumentCompetitorSource {
    suspend fun find(receipt: ScanPublicationReceipt, documentId: String): CurrentDocumentCompetitorsResult
}

/** Index-backed current-receipt lookup only. It has no provider or content dependency. */
internal class CurrentDocumentCompetitorQueries(private val store: DurableStore, private val ownerGeneration: UUID) : CurrentDocumentCompetitorSource {
    override suspend fun find(receipt: ScanPublicationReceipt, documentId: String): CurrentDocumentCompetitorsResult = store.assetTransaction { meta ->
        if (meta.generation != ownerGeneration.toString()) return@assetTransaction CurrentDocumentCompetitorsResult.StoreChanged
        if (documentId.isBlank()) return@assetTransaction CurrentDocumentCompetitorsResult.EvidenceIneligible
        val unavailable = usePrepared("SELECT COUNT(*) FROM scan_observation o JOIN scan_publication_receipt r ON r.generationId=o.generationId JOIN library_root root ON root.rootId=r.rootId WHERE o.documentId=? AND (root.availability!='available' OR root.availabilityRevision!=r.rootAvailabilityRevision)") {
            it.bindText(1,documentId); check(it.step()); it.getLong(0) > 0L
        }
        if (unavailable) return@assetTransaction CurrentDocumentCompetitorsResult.EvidenceIneligible
        val rows = usePrepared("SELECT r.rootId, r.generationId, r.rootAvailabilityRevision, r.receiptRevision FROM scan_observation o JOIN scan_publication_receipt r ON r.generationId=o.generationId JOIN library_root root ON root.rootId=r.rootId WHERE o.documentId=? AND root.availability='available' AND root.availabilityRevision=r.rootAvailabilityRevision ORDER BY r.rootId LIMIT 18") {
            it.bindText(1,documentId); buildList { while (it.step()) add(ScanPublicationReceipt(it.getText(0), UUID.fromString(it.getText(1)), it.getLong(2), it.getLong(3))) }
        }
        if (rows.size == 18) return@assetTransaction CurrentDocumentCompetitorsResult.CapacityRefused
        if (rows.isEmpty() || rows.distinctBy { it.rootId }.size != rows.size || receipt !in rows) return@assetTransaction CurrentDocumentCompetitorsResult.EvidenceIneligible
        CurrentDocumentCompetitorsResult.Found(CurrentDocumentCompetitors(receipt, documentId, rows))
    }
}
