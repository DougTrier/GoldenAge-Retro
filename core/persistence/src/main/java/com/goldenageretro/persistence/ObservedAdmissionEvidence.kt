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
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/** Joins supplied parser evidence with its original, privately completed discovery operation. */
internal data class ObservedAdmissionInput(val discovery: ActionDocumentDiscovery, val scope: ObservedDescriptorScope)

internal object ObservedAdmissionEvidence {
    suspend fun validate(db: PooledConnection, meta: StoreMeta, plan: DescriptorRelationshipPlan,
        inputs: List<ObservedAdmissionInput>, proofs: List<RootScopeCurrentProof>, expected: ObservedEvidenceAssembly,
        caller: CoroutineContext) {
        val generation = db.usePrepared("SELECT generation FROM store_meta WHERE id=1") { if (it.step()) it.getText(0) else null }
        if (generation != meta.generation) refuse(ObservedReconciliationFailure.StoreChanged)
        val scopes = ArrayList<ObservedDescriptorScope>(inputs.size)
        for (input in inputs) {
            caller.ensureActive()
            val current = input.discovery.validateCompletedInTransaction(db, meta, caller) as? ActionDocumentDiscoveryResult.Found
                ?: refuse(ObservedReconciliationFailure.EvidenceChanged)
            if (current.value != input.scope.discovery) refuse(ObservedReconciliationFailure.EvidenceChanged)
            val evidence = ArrayList<ObservedRelationshipEvidence>(input.scope.evidence.size)
            for (side in input.scope.evidence) {
                caller.ensureActive()
                val ids = side.observations.map { it.documentId }
                val placeholders = ids.joinToString(",") { "?" }
                val rows = db.usePrepared("SELECT generationId,documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags,typeof(sizeBytes),typeof(lastModifiedMillis),typeof(flags) FROM scan_observation WHERE generationId=? AND documentId IN ($placeholders)") {
                    it.bindText(1, side.receipt.generationId.toString())
                    ids.forEachIndexed { index, id -> it.bindText(index + 2, id) }
                    val result = ArrayList<ScanObservationRow>(ids.size)
                    while (it.step()) {
                        caller.ensureActive()
                        if ((8..10).any { column -> it.getText(column) !in listOf("integer", "null") }) {
                            refuse(ObservedReconciliationFailure.EvidenceChanged)
                        }
                        result += ScanObservationRow(it.getText(0), it.getText(1), nullable(it, 2), nullable(it, 3), nullable(it, 4),
                            number(it, 5), number(it, 6), number(it, 7))
                    }
                    result
                }
                evidence += side.copy(observations = rows)
            }
            scopes += ObservedDescriptorScope(current.value, evidence)
        }
        for (proof in proofs) {
            caller.ensureActive()
            if (RootScopeRelationTransactions.currentProof(db, proof.proof.firstRootId, proof.proof.secondRootId) != proof) {
                refuse(ObservedReconciliationFailure.OwnershipChanged)
            }
        }
        val actual = ObservedEvidenceAssemblies.assemble(plan, scopes, proofs) as? ObservedEvidenceAssemblyResult.Accepted
        if (actual?.value != expected) refuse(ObservedReconciliationFailure.EvidenceChanged)
        caller.ensureActive()
    }

    private fun nullable(row: androidx.sqlite.SQLiteStatement, index: Int) = if (row.isNull(index)) null else row.getText(index)
    private fun number(row: androidx.sqlite.SQLiteStatement, index: Int) = if (row.isNull(index)) null else row.getLong(index)
    private fun refuse(reason: ObservedReconciliationFailure): Nothing = throw ObservedAdmissionRefusal(reason)
}
