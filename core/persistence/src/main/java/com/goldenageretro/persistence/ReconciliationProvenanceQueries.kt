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

/** Exact scope selection only; a missing descriptor scope never falls back to legacy root evidence. */
internal object ReconciliationProvenanceQueries {
    suspend fun current(db: PooledConnection, rootId: String, descriptorDocumentId: String?): RootReconciliationProvenance? {
        val table = if (descriptorDocumentId == null) "root_reconciliation_provenance" else "descriptor_reconciliation_provenance"
        val scope = if (descriptorDocumentId == null) "" else " AND descriptorDocumentId=?"
        return db.usePrepared("SELECT generationId,rootAvailabilityRevision,receiptRevision,planDigest,CASE WHEN typeof(rootAvailabilityRevision)='integer' AND typeof(receiptRevision)='integer' AND typeof(provenanceRevision)='integer' THEN provenanceRevision ELSE 0 END FROM $table WHERE rootId=?$scope") {
            it.bindText(1, rootId)
            descriptorDocumentId?.let { document -> it.bindText(2, document) }
            if (!it.step()) null else RootReconciliationProvenance(rootId, UUID.fromString(it.getText(0)), it.getLong(1),
                it.getLong(2), it.getText(3), it.getLong(4), descriptorDocumentId)
        }
    }

    /** SQL predicate for an already receipt-fenced immutable outcome aliased as o. */
    const val CURRENT_OUTCOME = "(typeof(o.evidenceVersion)='integer' AND o.evidenceVersion=1 AND NOT EXISTS (SELECT 1 FROM reconciliation_observed_scope observed WHERE observed.candidateGameId=o.candidateGameId) AND ((o.provenanceDescriptorDocumentId IS NULL AND EXISTS (SELECT 1 FROM root_reconciliation_provenance p WHERE p.rootId=o.rootId AND p.generationId=o.generationId AND p.rootAvailabilityRevision=o.rootAvailabilityRevision AND p.receiptRevision=o.receiptRevision AND p.provenanceRevision=o.provenanceRevision AND p.planDigest=o.planDigest)) OR (o.provenanceDescriptorDocumentId IS NOT NULL AND EXISTS (SELECT 1 FROM descriptor_reconciliation_provenance p WHERE p.rootId=o.rootId AND p.descriptorDocumentId=o.provenanceDescriptorDocumentId AND p.generationId=o.generationId AND p.rootAvailabilityRevision=o.rootAvailabilityRevision AND p.receiptRevision=o.receiptRevision AND p.provenanceRevision=o.provenanceRevision AND p.planDigest=o.planDigest))))"
}
