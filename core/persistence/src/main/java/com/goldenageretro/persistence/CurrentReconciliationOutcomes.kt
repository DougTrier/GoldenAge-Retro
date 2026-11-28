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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Complete durable evidence only for one candidate at one immutable outcome revision. */
internal data class CurrentReconciliationOutcome(val outcome: DurableReconciliationOutcome)

internal sealed interface CurrentReconciliationOutcomeResult {
    data class Ready(val value: CurrentReconciliationOutcome) : CurrentReconciliationOutcomeResult
    data class Conflict(val value: DurableReconciliationOutcome) : CurrentReconciliationOutcomeResult
    data object Missing : CurrentReconciliationOutcomeResult
    data object EvidenceIneligible : CurrentReconciliationOutcomeResult
    data object ProvenanceChanged : CurrentReconciliationOutcomeResult
    data object StoreChanged : CurrentReconciliationOutcomeResult
}

internal sealed interface DescriptorProjectionReadResult {
    data class Ready(val outcome: DurableReconciliationOutcome, val shape: DescriptorProjectionShape) : DescriptorProjectionReadResult
    data class Refused(val reason: CurrentReconciliationOutcomeResult) : DescriptorProjectionReadResult
}

/** Store-owned immutable reader. It returns provenance, never a classified or visible library entry. */
internal class CurrentReconciliationOutcomes internal constructor(
    private val store: DurableStore,
    internal val ownerGeneration: UUID,
) {
    suspend fun read(candidateGameId: UUID): CurrentReconciliationOutcomeResult {
        val caller = currentCoroutineContext()
        return store.assetTransaction { meta -> readInTransaction(this, meta, candidateGameId, caller) }
    }

    /** One immutable v2 shape from this exact read transaction; no permission to publish or suppress. */
    suspend fun readProjection(candidateGameId: UUID): DescriptorProjectionReadResult {
        val caller = currentCoroutineContext()
        return store.assetTransaction { meta -> readProjectionInTransaction(this, meta, candidateGameId, caller) }
    }

    internal suspend fun readProjectionInTransaction(db: PooledConnection, meta: StoreMeta, candidateGameId: UUID,
        caller: CoroutineContext): DescriptorProjectionReadResult {
        var shape: DescriptorProjectionShape? = null
        val current = readInTransaction(db, meta, candidateGameId, caller) { shape = it }
        caller.ensureActive()
        return if (current is CurrentReconciliationOutcomeResult.Ready) {
            shape?.let { DescriptorProjectionReadResult.Ready(current.value.outcome, it) }
                ?: DescriptorProjectionReadResult.Refused(CurrentReconciliationOutcomeResult.EvidenceIneligible)
        } else DescriptorProjectionReadResult.Refused(current)
    }

    internal suspend fun readInTransaction(db: PooledConnection, meta: StoreMeta, candidateGameId: UUID,
        caller: CoroutineContext, projection: ((DescriptorProjectionShape) -> Unit)? = null): CurrentReconciliationOutcomeResult = with(db) {
        caller.ensureActive()
        if (meta.generation != ownerGeneration.toString()) return@with CurrentReconciliationOutcomeResult.StoreChanged
        val outcome = try { outcome(candidateGameId) } catch (_: IllegalArgumentException) { return@with CurrentReconciliationOutcomeResult.EvidenceIneligible }
            ?: return@with CurrentReconciliationOutcomeResult.Missing
        if (outcome.evidenceVersion !in 1L..2L) return@with CurrentReconciliationOutcomeResult.EvidenceIneligible
        if (outcome.evidenceVersion == 1L && usePrepared("SELECT 1 FROM reconciliation_observed_scope WHERE candidateGameId=?") {
            it.bindText(1, candidateGameId.toString()); it.step()
        }) return@with CurrentReconciliationOutcomeResult.EvidenceIneligible
        if (!currentReceipt(outcome)) return@with CurrentReconciliationOutcomeResult.EvidenceIneligible
        val provenance = ReconciliationProvenanceQueries.current(this, outcome.rootId, outcome.provenanceDescriptorDocumentId)
        if (provenance == null || provenance.generationId != outcome.generationId ||
            provenance.rootAvailabilityRevision != outcome.rootAvailabilityRevision ||
            provenance.receiptRevision != outcome.receiptRevision || provenance.provenanceRevision != outcome.provenanceRevision ||
            provenance.planDigest != outcome.planDigest) return@with CurrentReconciliationOutcomeResult.ProvenanceChanged
        if (!candidate(candidateGameId)) return@with CurrentReconciliationOutcomeResult.EvidenceIneligible
        if (outcome.evidenceVersion == 2L && !ObservedOutcomeCurrentness.valid(this, meta, outcome, caller, projection)) {
            return@with CurrentReconciliationOutcomeResult.EvidenceIneligible
        }
        caller.ensureActive()
        when (outcome.kind) {
            RetainedReconciliationOutcomeKind.Conflict -> CurrentReconciliationOutcomeResult.Conflict(outcome)
            RetainedReconciliationOutcomeKind.Recorded, RetainedReconciliationOutcomeKind.AlreadyRecorded ->
                CurrentReconciliationOutcomeResult.Ready(CurrentReconciliationOutcome(outcome))
        }
    }

    private suspend fun PooledConnection.outcome(id: UUID): DurableReconciliationOutcome? = usePrepared(
        "SELECT rootId, generationId, rootAvailabilityRevision, receiptRevision, provenanceRevision, planDigest, assemblyFingerprint, outcomeKind, outcomeRevision, provenanceDescriptorDocumentId, CASE WHEN typeof(evidenceVersion)='integer' THEN evidenceVersion ELSE 0 END FROM reconciliation_outcome WHERE candidateGameId=?",
    ) {
        it.bindText(1, id.toString())
        if (!it.step()) null else runCatching { RetainedReconciliationOutcomeKind.valueOf(it.getText(7)) }.getOrNull()?.let { kind ->
            DurableReconciliationOutcome(id, it.getText(0), UUID.fromString(it.getText(1)), it.getLong(2), it.getLong(3),
                it.getLong(4), it.getText(5), it.getText(6), kind, it.getLong(8), if (it.isNull(9)) null else it.getText(9), it.getLong(10))
        }
    }

    private suspend fun PooledConnection.currentReceipt(outcome: DurableReconciliationOutcome): Boolean {
        val current = usePrepared("SELECT COUNT(*) FROM scan_publication_receipt r JOIN library_root root ON root.rootId=r.rootId JOIN scan_generation g ON g.generationId=r.generationId WHERE r.rootId=? AND r.generationId=? AND r.rootAvailabilityRevision=? AND r.receiptRevision=? AND root.availability='available' AND root.availabilityRevision=r.rootAvailabilityRevision AND g.state='complete_staged'") {
            it.bindText(1, outcome.rootId); it.bindText(2, outcome.generationId.toString())
            it.bindLong(3, outcome.rootAvailabilityRevision); it.bindLong(4, outcome.receiptRevision)
            check(it.step()); it.getLong(0) == 1L
        }
        if (!current) return false
        val frontier = usePrepared("SELECT COUNT(*) FROM scan_frontier WHERE generationId=? AND state IN ('pending', 'leased')") {
            it.bindText(1, outcome.generationId.toString()); check(it.step()); it.getLong(0) == 0L
        }
        return frontier && usePrepared("SELECT COUNT(*) FROM scan_admission_checkpoint WHERE rootId=? AND generationId=? AND phase='terminal' AND terminalReason='completed_frontier'") {
            it.bindText(1, outcome.rootId); it.bindText(2, outcome.generationId.toString()); check(it.step()); it.getLong(0) == 1L
        }
    }

    private suspend fun PooledConnection.candidate(id: UUID): Boolean = usePrepared(
        "SELECT COUNT(*) FROM game_identity WHERE gameId=? AND kind='local_unclassified' AND canonicalGameId IS NULL AND linkRevision=1 AND tombstoned=0",
    ) { it.bindText(1, id.toString()); check(it.step()); it.getLong(0) == 1L }
}
