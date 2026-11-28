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

internal sealed interface UnclassifiedCandidateAdmissionResult {
    data object Recorded : UnclassifiedCandidateAdmissionResult
    data object AlreadyRecorded : UnclassifiedCandidateAdmissionResult
    data object EvidenceIneligible : UnclassifiedCandidateAdmissionResult
    data object ProvenanceChanged : UnclassifiedCandidateAdmissionResult
    data object OwnershipIneligible : UnclassifiedCandidateAdmissionResult
    data object LayoutInvalid : UnclassifiedCandidateAdmissionResult
    data object Conflict : UnclassifiedCandidateAdmissionResult
    data object ConstraintRefused : UnclassifiedCandidateAdmissionResult
    data object CapacityRefused : UnclassifiedCandidateAdmissionResult
    data object LifecycleInconsistent : UnclassifiedCandidateAdmissionResult
    data object StoreChanged : UnclassifiedCandidateAdmissionResult
}

/** Internal hooks let the paired evidence owner reserve and commit its immutable outcome in this transaction. */
internal data class CandidateAdmissionLifecycleHooks(
    val beforeNewCandidate: (suspend androidx.room.PooledConnection.(StoreMeta) -> UnclassifiedCandidateAdmissionResult?)? = null,
    val onCandidatePresent: (suspend androidx.room.PooledConnection.(StoreMeta) -> UnclassifiedCandidateAdmissionResult?)? = null,
    val onExistingCandidate: (suspend androidx.room.PooledConnection.(StoreMeta, UnclassifiedCandidateAdmissionResult) -> UnclassifiedCandidateAdmissionResult?)? = null,
    val afterNewCandidate: (suspend androidx.room.PooledConnection.(StoreMeta) -> UnclassifiedCandidateAdmissionResult?)? = null,
)

internal class CandidateAdmissionRollback(val result: UnclassifiedCandidateAdmissionResult) : RuntimeException()

/** Store-owned, all-or-nothing admission for one already-validated unclassified candidate. */
internal class UnclassifiedCandidateAdmissions(private val store: DurableStore, private val ownerGeneration: UUID) {
    suspend fun admit(
        plan: DescriptorRelationshipPlan,
        provenance: RootReconciliationProvenance,
        candidate: UnclassifiedLocalGameCandidate,
        layout: UnclassifiedContentLayoutResult.Layout,
        competitorSets: List<RelationshipCompetitorSet>,
        hooks: CandidateAdmissionLifecycleHooks? = null,
    ): UnclassifiedCandidateAdmissionResult = try { store.assetTransaction { meta ->
        if (meta.generation != ownerGeneration.toString()) return@assetTransaction UnclassifiedCandidateAdmissionResult.StoreChanged
        if (provenance.rootId != plan.receipt.rootId || provenance.generationId != plan.receipt.generationId ||
            provenance.rootAvailabilityRevision != plan.receipt.rootAvailabilityRevision ||
            provenance.receiptRevision != plan.receipt.receiptRevision || provenance.planDigest != candidate.planDigest || !provenance.matchesPlanScope(plan)) {
            return@assetTransaction UnclassifiedCandidateAdmissionResult.ProvenanceChanged
        }
        val eligible = usePrepared("SELECT COUNT(*) FROM scan_publication_receipt r JOIN library_root root ON root.rootId=r.rootId JOIN scan_generation g ON g.generationId=r.generationId WHERE r.rootId=? AND r.generationId=? AND r.rootAvailabilityRevision=? AND r.receiptRevision=? AND root.availability='available' AND root.availabilityRevision=r.rootAvailabilityRevision AND g.state='complete_staged'") {
            it.bindText(1, plan.receipt.rootId); it.bindText(2, plan.receipt.generationId.toString()); it.bindLong(3, plan.receipt.rootAvailabilityRevision); it.bindLong(4, plan.receipt.receiptRevision); check(it.step()); it.getLong(0) == 1L
        }
        val provenanceCurrent = ReconciliationProvenanceQueries.current(this, provenance.rootId, provenance.descriptorDocumentId)
        val frontierComplete = usePrepared("SELECT COUNT(*) FROM scan_frontier WHERE generationId=? AND state IN ('pending', 'leased')") {
            it.bindText(1, plan.receipt.generationId.toString()); check(it.step()); it.getLong(0) == 0L
        }
        val terminal = usePrepared("SELECT COUNT(*) FROM scan_admission_checkpoint WHERE rootId=? AND generationId=? AND phase='terminal' AND terminalReason='completed_frontier'") {
            it.bindText(1, plan.receipt.rootId); it.bindText(2, plan.receipt.generationId.toString()); check(it.step()); it.getLong(0) == 1L
        }
        if (!eligible || !frontierComplete || !terminal) return@assetTransaction UnclassifiedCandidateAdmissionResult.EvidenceIneligible
        if (provenanceCurrent != provenance) return@assetTransaction UnclassifiedCandidateAdmissionResult.ProvenanceChanged
        val aggregate = RelationshipCompetitorAggregation.aggregate(plan, competitorSets)
        if (aggregate !is RelationshipCompetitorAggregationResult.Accepted) return@assetTransaction UnclassifiedCandidateAdmissionResult.OwnershipIneligible
        for (set in competitorSets) for (competitor in set.competitors) {
            val competitorReceiptCurrent = usePrepared("SELECT COUNT(*) FROM scan_publication_receipt r JOIN library_root root ON root.rootId=r.rootId WHERE r.rootId=? AND r.generationId=? AND r.rootAvailabilityRevision=? AND r.receiptRevision=? AND root.availability='available' AND root.availabilityRevision=r.rootAvailabilityRevision") {
                it.bindText(1,competitor.receipt.rootId); it.bindText(2,competitor.receipt.generationId.toString()); it.bindLong(3,competitor.receipt.rootAvailabilityRevision); it.bindLong(4,competitor.receipt.receiptRevision); check(it.step()); it.getLong(0) == 1L
            }
            if (!competitorReceiptCurrent) return@assetTransaction UnclassifiedCandidateAdmissionResult.OwnershipIneligible
            val proof = competitor.proof ?: return@assetTransaction UnclassifiedCandidateAdmissionResult.OwnershipIneligible
            val pair = if (plan.receipt.rootId < competitor.receipt.rootId) plan.receipt.rootId to competitor.receipt.rootId
                else competitor.receipt.rootId to plan.receipt.rootId
            val durable = usePrepared("SELECT relation, proofKind, proofRevision, firstAvailabilityRevision, secondAvailabilityRevision FROM root_scope_relation WHERE firstRootId=? AND secondRootId=?") {
                it.bindText(1, pair.first); it.bindText(2, pair.second)
                if (!it.step()) null else RootScopeCurrentProof(RootScopeProof(pair.first, pair.second, RootScopeRelation.valueOf(it.getText(0)), RootScopeProofKind.valueOf(it.getText(1)), it.getLong(2)), it.getLong(3), it.getLong(4))
            }
            if (durable != proof) return@assetTransaction UnclassifiedCandidateAdmissionResult.OwnershipIneligible
        }
        val recomputed = UnclassifiedLocalGameIdentity.candidate(plan, provenance.provenanceRevision)
        if (recomputed !is UnclassifiedLocalGameIdentityResult.Candidate || recomputed.value != candidate ||
            UnclassifiedContentLayout.layout(candidate, plan, provenance.provenanceRevision) != layout) {
            return@assetTransaction UnclassifiedCandidateAdmissionResult.LayoutInvalid
        }
        CandidateContentTransactions.record(this, meta, plan, candidate, layout, hooks)
    } } catch (rollback: CandidateAdmissionRollback) { rollback.result
    } catch (_: android.database.SQLException) { UnclassifiedCandidateAdmissionResult.ConstraintRefused }

}
