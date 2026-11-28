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
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/** Exact, typed row acknowledgment for the bounded observed format; never repairs existing rows. */
internal object ObservedReconciliationRows {
    private data class Row(val table: String, val columns: List<String>, val values: List<Any>)

    suspend fun outcomeExists(db: PooledConnection, id: UUID): Boolean = db.usePrepared(
        "SELECT 1 FROM reconciliation_outcome WHERE candidateGameId=?",
    ) { it.bindText(1, id.toString()); it.step() }

    suspend fun insert(db: PooledConnection, outcome: DurableReconciliationOutcome, assembly: ObservedEvidenceAssembly,
        caller: CoroutineContext, checkpoint: (String) -> Unit) {
        for (row in rows(outcome, assembly)) {
            caller.ensureActive()
            val columns = row.columns.joinToString(",")
            val placeholders = row.values.joinToString(",") { "?" }
            db.usePrepared("INSERT INTO ${row.table}($columns) VALUES ($placeholders)") { statement ->
                row.values.forEachIndexed { index, value -> bind(statement, index + 1, value) }
                statement.step()
            }
            val count = db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
            if (count != 1L) refuse()
            checkpoint(row.table)
            caller.ensureActive()
        }
        requireExact(db, outcome, assembly, caller)
    }

    suspend fun requireExact(db: PooledConnection, outcome: DurableReconciliationOutcome,
        assembly: ObservedEvidenceAssembly, caller: CoroutineContext) {
        val rows = rows(outcome, assembly)
        val grouped = rows.groupBy { it.table }
        for (table in listOf("reconciliation_outcome", "reconciliation_observed_scope", "reconciliation_observed_root",
            "reconciliation_observed_descriptor", "reconciliation_observed_proof")) {
            val expected = grouped[table].orEmpty()
            caller.ensureActive()
            val count = db.usePrepared("SELECT COUNT(*) FROM $table WHERE candidateGameId=?") {
                it.bindText(1, outcome.candidateGameId.toString()); check(it.step()); it.getLong(0)
            }
            if (count != expected.size.toLong()) refuse()
        }
        for (row in rows) {
            caller.ensureActive()
            val where = row.columns.mapIndexed { index, column ->
                val type = if (row.values[index] is Long) "integer" else "text"
                "$column IS ? AND typeof($column)='$type'"
            }.joinToString(" AND ")
            val exact = db.usePrepared("SELECT 1 FROM ${row.table} WHERE $where") { statement ->
                row.values.forEachIndexed { index, value -> bind(statement, index + 1, value) }
                statement.step()
            }
            if (!exact) refuse()
        }
    }

    /** Uses actual dependency columns; candidate content has its separate existing estimate. */
    fun additionalPeak(assembly: ObservedEvidenceAssembly): Long {
        val sample = DurableReconciliationOutcome(UUID(0, 0), assembly.candidateRootId, UUID(0, 0), 1, 1, 1,
            "0".repeat(64), assembly.fingerprint, RetainedReconciliationOutcomeKind.Recorded, 1, assembly.entryDocumentId, 2)
        var bytes = 1_048_576L
        for (row in rows(sample, assembly)) {
            bytes = Math.addExact(bytes, 16_384L)
            for (value in row.values) if (value is String) bytes = Math.addExact(bytes, value.length.toLong() * 12)
        }
        return bytes
    }

    private fun rows(outcome: DurableReconciliationOutcome, assembly: ObservedEvidenceAssembly): List<Row> {
        val result = ArrayList<Row>(2 + assembly.roots.size + assembly.descriptors.size + assembly.proofs.size)
        val id = outcome.candidateGameId.toString()
        fun row(table: String, columns: String, vararg values: Any) { result += Row(table, columns.split(','), values.toList()) }
        row("reconciliation_outcome", "candidateGameId,rootId,generationId,rootAvailabilityRevision,receiptRevision,provenanceRevision,planDigest,assemblyFingerprint,outcomeKind,outcomeRevision,provenanceDescriptorDocumentId,evidenceVersion",
            id, outcome.rootId, outcome.generationId.toString(), outcome.rootAvailabilityRevision, outcome.receiptRevision,
            outcome.provenanceRevision, outcome.planDigest, outcome.assemblyFingerprint, outcome.kind.name, outcome.outcomeRevision,
            requireNotNull(outcome.provenanceDescriptorDocumentId), outcome.evidenceVersion)
        row("reconciliation_observed_scope", "candidateGameId,actionId,actionRevision,registryRevision,nextScanSequence,entryDescriptorDocumentId,relationshipCount,rootCount,descriptorCount,proofCount",
            id, assembly.stamp.action.actionId.toString(), assembly.stamp.action.revision, assembly.stamp.action.registryRevision,
            assembly.stamp.nextScanSequence, assembly.entryDocumentId, assembly.descriptors.count { it.rootId == assembly.candidateRootId }.toLong(),
            assembly.roots.size.toLong(), assembly.descriptors.size.toLong(), assembly.proofs.size.toLong())
        for (root in assembly.roots) row("reconciliation_observed_root", "candidateGameId,rootId,generationId,rootAvailabilityRevision,receiptRevision,androidProfile,providerAuthority,treeDocumentId",
            id, root.receipt.rootId, root.receipt.generationId.toString(), root.receipt.rootAvailabilityRevision, root.receipt.receiptRevision,
            requireNotNull(root.root.descriptor.androidProfile), requireNotNull(root.root.descriptor.providerAuthority), requireNotNull(root.root.descriptor.treeDocumentId))
        for (descriptor in assembly.descriptors) row("reconciliation_observed_descriptor", "candidateGameId,rootId,documentId,observationDigest,grammar,descriptorEvidenceHash,relationshipFingerprint",
            id, descriptor.rootId, descriptor.documentId, descriptor.observationDigest, descriptor.grammar,
            descriptor.descriptorEvidenceHash, descriptor.relationshipFingerprint)
        for (current in assembly.proofs) row("reconciliation_observed_proof", "candidateGameId,firstRootId,secondRootId,relation,proofKind,proofRevision,firstAvailabilityRevision,secondAvailabilityRevision",
            id, current.proof.firstRootId, current.proof.secondRootId, current.proof.relation.name, current.proof.proofKind.name,
            current.proof.proofRevision, current.firstAvailabilityRevision, current.secondAvailabilityRevision)
        return result
    }

    private fun bind(statement: SQLiteStatement, index: Int, value: Any) {
        when (value) {
            is String -> statement.bindText(index, value)
            is Long -> statement.bindLong(index, value)
            else -> error("Unsupported internal observed row value")
        }
    }
    private fun refuse(): Nothing = throw ObservedAdmissionRefusal(ObservedReconciliationFailure.ConstraintRefused)
}
