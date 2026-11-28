/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ForegroundScopedReconciliationRequest(
    val candidate: CompetitorPlanInput,
    val layout: UnclassifiedContentLayoutResult.Layout,
    val inputs: List<CompetitorPlanInput>,
    val proofs: List<CompetitorScopeProofInput>,
)

internal sealed interface ForegroundScopedReconciliationResult {
    data class Discovery(val value: CurrentDocumentCompetitorsResult) : ForegroundScopedReconciliationResult
    data class Binding(val value: CompetitorPlanBindingResult) : ForegroundScopedReconciliationResult
    data class Bridge(val value: RelationshipCompetitorBridgeResult) : ForegroundScopedReconciliationResult
    data class Assembly(val value: MultiRelationshipEvidenceAssemblyResult) : ForegroundScopedReconciliationResult
    data class Admission(val value: AtomicReconciliationAdmissionResult) : ForegroundScopedReconciliationResult
    data object EvidenceIneligible : ForegroundScopedReconciliationResult
    data object Busy : ForegroundScopedReconciliationResult
    data object Closed : ForegroundScopedReconciliationResult
    data object Cancelled : ForegroundScopedReconciliationResult
}

/** One caller-owned foreground attempt from a single exact descriptor to one atomic evidence admission. */
internal class ForegroundScopedReconciliation internal constructor(
    private val discoveries: CurrentDocumentCompetitorSource,
    private val admissions: AtomicReconciliationAdmissions,
) {
    private val active = AtomicBoolean(false)
    private val consumed = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    fun close() { closed.set(true) }

    suspend fun reconcile(request: ForegroundScopedReconciliationRequest): ForegroundScopedReconciliationResult {
        if (closed.get()) return ForegroundScopedReconciliationResult.Closed
        if (!active.compareAndSet(false, true)) return ForegroundScopedReconciliationResult.Busy
        if (!consumed.compareAndSet(false, true)) { active.set(false); return ForegroundScopedReconciliationResult.Closed }
        return try {
            currentCoroutineContext().ensureActive()
            if (!request.isExact()) return ForegroundScopedReconciliationResult.EvidenceIneligible
            val relationship = request.candidate.plan.relationships.single()
            val discovery = discoveries.find(request.candidate.receipt, relationship.descriptorDocumentId)
            currentCoroutineContext().ensureActive()
            if (closed.get()) return ForegroundScopedReconciliationResult.Cancelled
            val found = discovery as? CurrentDocumentCompetitorsResult.Found
                ?: return ForegroundScopedReconciliationResult.Discovery(discovery)
            val binding = CompetitorPlanBinding.bind(found.value, request.inputs)
            val bound = binding as? CompetitorPlanBindingResult.Bound
                ?: return ForegroundScopedReconciliationResult.Binding(binding)
            val bridge = RelationshipCompetitorBridge.bridge(found.value, bound, request.proofs)
            val built = bridge as? RelationshipCompetitorBridgeResult.Built
                ?: return ForegroundScopedReconciliationResult.Bridge(bridge)
            val assembly = MultiRelationshipEvidenceAssembly.assemble(request.candidate.plan, listOf(built.set))
            if (assembly !is MultiRelationshipEvidenceAssemblyResult.Accepted) {
                return ForegroundScopedReconciliationResult.Assembly(assembly)
            }
            currentCoroutineContext().ensureActive()
            if (closed.get()) return ForegroundScopedReconciliationResult.Cancelled
            ForegroundScopedReconciliationResult.Admission(admissions.admit(
                request.candidate.plan,
                request.candidate.provenance,
                request.candidate.candidate,
                request.layout,
                assembly,
            ))
        } catch (_: CancellationException) {
            ForegroundScopedReconciliationResult.Cancelled
        } finally {
            active.set(false)
        }
    }

    private fun ForegroundScopedReconciliationRequest.isExact(): Boolean {
        if (!candidate.provenance.matchesPlanScope(candidate.plan) || candidate.plan.relationships.size != 1 || candidate !in inputs || inputs.isEmpty() ||
            inputs.associateBy { it.receipt.rootId }.size != inputs.size ||
            UnclassifiedContentLayout.layout(candidate.candidate, candidate.plan, candidate.provenance.provenanceRevision) != layout) {
            return false
        }
        return candidate.provenance.rootId == candidate.receipt.rootId &&
            candidate.provenance.generationId == candidate.receipt.generationId &&
            candidate.provenance.rootAvailabilityRevision == candidate.receipt.rootAvailabilityRevision &&
            candidate.provenance.receiptRevision == candidate.receipt.receiptRevision &&
            candidate.provenance.planDigest == candidate.candidate.planDigest
    }

    companion object {
        suspend fun forStore(store: DurableStore): ForegroundScopedReconciliation {
            val owner = store.snapshot().generation
            return ForegroundScopedReconciliation(
                CurrentDocumentCompetitorQueries(store, owner),
                AtomicReconciliationAdmissions(
                    UnclassifiedCandidateAdmissions(store, owner),
                    ReconciliationOutcomes(store, owner),
                ),
            )
        }
    }
}
