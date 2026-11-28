/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface DescriptorBatchCandidateResult {
    data class Progress(val value: DescriptorBatchResult) : DescriptorBatchCandidateResult
    data class AdmissionRefused(val value: AtomicReconciliationAdmissionResult) : DescriptorBatchCandidateResult
}

/** Couples one exact candidate to its journal acknowledgment; no parser/provider/controller work. */
internal class DescriptorBatchCandidateAdmissions private constructor(private val admissions: UnclassifiedCandidateAdmissions,
    private val outcomes: ReconciliationOutcomes, private val progress: DescriptorBatchProgress) {
    companion object {
        suspend fun forStore(store: DurableStore): DescriptorBatchCandidateAdmissions {
            val owner = store.snapshot().generation
            return DescriptorBatchCandidateAdmissions(UnclassifiedCandidateAdmissions(store, owner), store.reconciliationOutcomes(),
                DescriptorBatchProgress.forStore(store))
        }
        internal suspend fun forTesting(store: DurableStore,
            budget: ReconciliationGrowthBudget = ReconciliationGrowthBudget.forStore(store),
            checkpoint: (String) -> Unit = {}): DescriptorBatchCandidateAdmissions {
            val owner = store.snapshot().generation
            return DescriptorBatchCandidateAdmissions(UnclassifiedCandidateAdmissions(store, owner), ReconciliationOutcomes(store, owner, budget),
                DescriptorBatchProgress.forTesting(store, budget, checkpoint))
        }
    }

    suspend fun admit(token: DescriptorBatchToken, plan: DescriptorRelationshipPlan, provenance: RootReconciliationProvenance,
        candidate: UnclassifiedLocalGameCandidate, layout: UnclassifiedContentLayoutResult.Layout,
        assembly: MultiRelationshipEvidenceAssemblyResult): DescriptorBatchCandidateResult = try {
        val caller = currentCoroutineContext(); caller.ensureActive()
        var saved: DescriptorBatchResult? = null
        val atomic = AtomicReconciliationAdmissions(admissions, outcomes, AtomicReconciliationCompletion(1024L * 1024) { meta, outcome, allowance ->
            caller.ensureActive()
            saved = progress.admitted(this, meta, token, outcome, allowance)
            caller.ensureActive()
        })
        val result = atomic.admit(plan, provenance, candidate, layout, assembly)
        caller.ensureActive()
        when (result) {
            is AtomicReconciliationAdmissionResult.Recorded, is AtomicReconciliationAdmissionResult.AlreadyRecorded ->
                saved?.let(DescriptorBatchCandidateResult::Progress)
                    ?: DescriptorBatchCandidateResult.AdmissionRefused(AtomicReconciliationAdmissionResult.LifecycleInconsistent)
            else -> DescriptorBatchCandidateResult.AdmissionRefused(result)
        }
    } catch (failure: DescriptorBatchRejected) { DescriptorBatchCandidateResult.Progress(failure.result) }
        catch (_: CancellationException) { DescriptorBatchCandidateResult.Progress(DescriptorBatchResult.Cancelled) }
}
