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

internal sealed interface ObservedDescriptorBatchResult {
    data class Progress(val value: DescriptorBatchResult) : ObservedDescriptorBatchResult
    data class AdmissionRefused(val value: ObservedReconciliationAdmissionResult) : ObservedDescriptorBatchResult
}

/** Couples complete observed admission and its entry journal acknowledgment on the same store writer. */
internal class ObservedDescriptorBatchAdmissions private constructor(private val admissions: ObservedReconciliationAdmissions,
    private val progress: DescriptorBatchProgress) {
    companion object {
        suspend fun forStore(store: DurableStore): ObservedDescriptorBatchAdmissions =
            ObservedDescriptorBatchAdmissions(ObservedReconciliationAdmissions.forStore(store), DescriptorBatchProgress.forStore(store))
        internal suspend fun forTesting(store: DurableStore, budget: ReconciliationGrowthBudget = ReconciliationGrowthBudget.forStore(store),
            checkpoint: (String) -> Unit = {}): ObservedDescriptorBatchAdmissions =
            ObservedDescriptorBatchAdmissions(ObservedReconciliationAdmissions.forTesting(store, budget, checkpoint),
                DescriptorBatchProgress.forTesting(store, budget, checkpoint))
    }

    suspend fun admit(token: DescriptorBatchToken, plan: DescriptorRelationshipPlan, expectedProvenanceRevision: Long?,
        inputs: List<ObservedAdmissionInput>, proofs: List<RootScopeCurrentProof>): ObservedDescriptorBatchResult = try {
        val caller = currentCoroutineContext(); caller.ensureActive()
        val entry = plan.entryDescriptorDocumentId ?: plan.relationships.singleOrNull()?.descriptorDocumentId
        if (inputs.size !in 1..128 || token.documentId != entry || token.batch.receipt != plan.receipt ||
            token.batch.action.phase !in setOf("ready","partial") || inputs.any { it.scope.discovery.stamp.action != token.batch.action }) {
            ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.Ineligible)
        } else {
            var saved: DescriptorBatchResult? = null
            val completion = AtomicReconciliationCompletion(1_048_576) { meta, outcome, allowance ->
                caller.ensureActive()
                saved = progress.admitted(this, meta, token, outcome, allowance)
                caller.ensureActive()
            }
            val writer = admissions.withCompletion(completion)
            val result = writer.admit(plan, expectedProvenanceRevision, inputs, proofs)
            caller.ensureActive()
            when (result) {
                is ObservedReconciliationAdmissionResult.Recorded, is ObservedReconciliationAdmissionResult.AlreadyRecorded ->
                    saved?.let(ObservedDescriptorBatchResult::Progress) ?: ObservedDescriptorBatchResult.AdmissionRefused(
                        ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.LifecycleInconsistent))
                else -> ObservedDescriptorBatchResult.AdmissionRefused(result)
            }
        }
    } catch (failure: DescriptorBatchRejected) { ObservedDescriptorBatchResult.Progress(failure.result) }
        catch (_: CancellationException) { ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.Cancelled) }
}
