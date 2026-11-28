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
import androidx.sqlite.SQLiteStatement
import com.goldenageretro.persistence.ScanActionTransactions.row
import java.util.UUID

/** Bounded journal/currentness queries shared by the cursor owner; no provider or nested transaction. */
internal object DescriptorBatchTransactions {
    suspend fun action(db: PooledConnection, id: UUID): ScanActionSnapshot =
        (db.row(id) ?: reject(DescriptorBatchResult.Missing)).snapshot() ?: reject()

    suspend fun fence(db: PooledConnection, expected: ScanActionSnapshot, receipt: ScanPublicationReceipt) {
        if (!validId(receipt.rootId, 256) || receipt.rootAvailabilityRevision <= 0 || receipt.receiptRevision <= 0) reject()
        val current = action(db, expected.actionId)
        if (current != expected) reject(DescriptorBatchResult.Changed)
        if (current.phase !in setOf("ready", "partial")) reject()
        val epoch = RootRegistryEpoch.current(db) ?: reject()
        if (epoch != current.registryRevision) reject(DescriptorBatchResult.RegistryChanged)
        val sql = "SELECT 1 FROM scan_action_root m JOIN library_root root ON root.rootId=m.rootId " +
            "JOIN scan_generation g ON g.generationId=m.requestedGenerationId JOIN scan_publication_receipt r ON r.rootId=m.rootId " +
            "WHERE m.actionId=? AND m.rootId=? AND m.phase='completed' AND m.availability='available' AND m.availabilityRevision=? " +
            "AND m.requestedGenerationId=? AND m.receiptRevision=? AND r.generationId=m.requestedGenerationId " +
            "AND r.rootAvailabilityRevision=m.availabilityRevision AND r.receiptRevision=m.receiptRevision " +
            "AND root.availability='available' AND root.availabilityRevision=m.availabilityRevision " +
            "AND g.rootId=m.rootId AND g.rootAvailabilityRevision=m.availabilityRevision AND g.state='complete_staged' " +
            "AND g.rootGrantUri IS root.grantUri AND g.rootAndroidProfile IS root.androidProfile " +
            "AND g.rootProviderAuthority IS root.providerAuthority AND g.rootTreeDocumentId IS root.treeDocumentId " +
            "AND NOT EXISTS (SELECT 1 FROM scan_frontier f WHERE f.generationId=g.generationId AND f.state IN ('pending','leased')) " +
            "AND EXISTS (SELECT 1 FROM scan_admission_checkpoint c WHERE c.rootId=g.rootId AND c.generationId=g.generationId AND c.phase='terminal' AND c.terminalReason='completed_frontier') " +
            "AND EXISTS (SELECT 1 FROM scan_descriptor_observation_state s WHERE s.generationId=g.generationId AND s.state='available')"
        ScanTrace.plan(db, "descriptor.complete_receipt", sql)
        val complete = db.usePrepared(sql) {
            it.bindText(1, current.actionId.toString()); it.bindText(2, receipt.rootId); it.bindLong(3, receipt.rootAvailabilityRevision)
            it.bindText(4, receipt.generationId.toString()); it.bindLong(5, receipt.receiptRevision); it.step()
        }
        if (!complete) reject(DescriptorBatchResult.Changed)
    }

    suspend fun batch(db: PooledConnection, action: ScanActionSnapshot, rootId: String): DescriptorBatchSnapshot? {
        if (!validId(rootId, 256)) reject()
        return db.usePrepared("SELECT generationId,rootAvailabilityRevision,receiptRevision,afterDocumentId,phase,batchRevision,typeof(rootAvailabilityRevision),typeof(receiptRevision),typeof(batchRevision) FROM descriptor_batch_root WHERE actionId=? AND rootId=?") {
            it.bindText(1, action.actionId.toString()); it.bindText(2, rootId)
            if (!it.step()) return@usePrepared null
            if ((6..8).any { index -> it.getText(index) != "integer" }) reject()
            val raw = it.getText(0)
            val id = try { UUID.fromString(raw).takeIf { value -> value.toString() == raw } } catch (_: IllegalArgumentException) { null }
                ?: reject()
            val batch = DescriptorBatchSnapshot(action, ScanPublicationReceipt(rootId, id, it.getLong(1), it.getLong(2)), nullable(it, 3), it.getText(4), it.getLong(5))
            if (batch.receipt.rootAvailabilityRevision <= 0 || batch.receipt.receiptRevision <= 0 || batch.revision <= 0 ||
                batch.phase !in setOf("open", "exhausted") || batch.afterDocumentId?.let { value -> !validId(value, 4096) } == true) reject()
            batch
        }
    }

    /** A cursor must name the last acknowledged item, never an invented future or rewound ID. */
    suspend fun tail(db: PooledConnection, batch: DescriptorBatchSnapshot) {
        val last = db.usePrepared("SELECT documentId FROM descriptor_batch_item WHERE actionId=? AND rootId=? ORDER BY documentId DESC LIMIT 1") {
            it.bindText(1, batch.action.actionId.toString()); it.bindText(2, batch.receipt.rootId); if (it.step()) it.getText(0) else null
        }
        if (last != batch.afterDocumentId || (last != null && batch.revision < 2)) reject()
        if (last != null) {
            val item = item(db, batch, last) ?: reject()
            val observation = observation(db, batch, last) ?: reject(DescriptorBatchResult.Changed)
            if (item.observationDigest != observation.observationDigest || item.grammar != observation.grammar) reject(DescriptorBatchResult.Changed)
        }
    }

    suspend fun item(db: PooledConnection, batch: DescriptorBatchSnapshot, documentId: String): DescriptorBatchItem? {
        if (!validId(documentId, 4096)) reject()
        return db.usePrepared("SELECT observationDigest,grammar,resultKind,reason,candidateGameId,outcomeFingerprint,itemRevision,typeof(itemRevision) FROM descriptor_batch_item WHERE actionId=? AND rootId=? AND documentId=?") {
            it.bindText(1, batch.action.actionId.toString()); it.bindText(2, batch.receipt.rootId); it.bindText(3, documentId)
            if (!it.step()) return@usePrepared null
            val digest = it.getText(0)
            val grammar = DescriptorEligibilityFormat.entries.firstOrNull { format -> format.name == it.getText(1) } ?: reject()
            if (!validDigest(digest) || it.getLong(6) != 1L || it.getText(7) != "integer") reject()
            when (it.getText(2)) {
                "Unresolved" -> {
                    val reason = if (it.isNull(3)) null else DescriptorUnresolvedReason.entries.firstOrNull { reason -> reason.name == it.getText(3) }
                    if (reason == null || !it.isNull(4) || !it.isNull(5)) reject()
                    DescriptorBatchItem.Unresolved(documentId, digest, grammar, reason)
                }
                "Admitted" -> {
                    if (!it.isNull(3) || it.isNull(4) || it.isNull(5)) reject()
                    val raw = it.getText(4)
                    val id = try { UUID.fromString(raw).takeIf { value -> value.toString() == raw } } catch (_: IllegalArgumentException) { null } ?: reject()
                    val fingerprint = it.getText(5)
                    if (!validDigest(fingerprint)) reject()
                    DescriptorBatchItem.Admitted(documentId, digest, grammar, id, fingerprint)
                }
                else -> reject()
            }
        }
    }

    suspend fun first(db: PooledConnection, batch: DescriptorBatchSnapshot): DescriptorBatchToken? =
        queryObservation(db, batch, batch.afterDocumentId, exact = false)

    suspend fun observation(db: PooledConnection, batch: DescriptorBatchSnapshot, id: String): DescriptorBatchToken? =
        queryObservation(db, batch, id, exact = true)

    private suspend fun queryObservation(db: PooledConnection, batch: DescriptorBatchSnapshot, id: String?, exact: Boolean): DescriptorBatchToken? {
        if (id?.let { !validId(it, 4096) } == true) reject()
        val seek = if (id == null) "" else if (exact) " AND j.documentId=?" else " AND j.documentId>?"
        return db.usePrepared("SELECT j.documentId,j.evidenceDigest,j.grammar,o.parentDocumentId,o.mimeType,o.displayName,o.sizeBytes,o.lastModifiedMillis,o.flags,o.documentId,typeof(o.sizeBytes),typeof(o.lastModifiedMillis),typeof(o.flags) " +
            "FROM scan_descriptor_observation j LEFT JOIN scan_observation o ON o.generationId=j.generationId AND o.documentId=j.documentId " +
            "WHERE j.generationId=?$seek ORDER BY j.documentId LIMIT 1") {
            it.bindText(1, batch.receipt.generationId.toString()); id?.let { cursor -> it.bindText(2, cursor) }
            if (!it.step()) return@usePrepared null
            val documentId = it.getText(0); val digest = it.getText(1); val grammar = it.getText(2)
            val format = DescriptorEligibilityFormat.entries.firstOrNull { format -> format.name == grammar }
            val expected = descriptorObservationEvidenceDigest(documentId, nullable(it, 3), nullable(it, 4), nullable(it, 5), nullableLong(it, 6), nullableLong(it, 7), nullableLong(it, 8))
            if ((10..12).any { index -> it.getText(index) !in listOf("integer", "null") } || it.isNull(9) || !validId(documentId, 4096) || !validDigest(digest) || digest != expected || format == null ||
                format != nullable(it, 5)?.let(DescriptorEligibility::grammarForDisplayName)) reject(DescriptorBatchResult.Changed)
            DescriptorBatchToken(batch, documentId, digest, format)
        }
    }

    private fun nullable(row: SQLiteStatement, index: Int): String? = if (row.isNull(index)) null else row.getText(index)
    private fun nullableLong(row: SQLiteStatement, index: Int): Long? = if (row.isNull(index)) null else row.getLong(index)
    private fun validId(value: String, max: Int): Boolean = value.isNotBlank() && value.length <= max
    private fun validDigest(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
    private fun reject(result: DescriptorBatchResult = DescriptorBatchResult.Ineligible): Nothing = throw DescriptorBatchRejected(result)
}
