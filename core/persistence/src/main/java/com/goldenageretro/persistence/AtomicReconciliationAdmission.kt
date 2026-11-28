/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** An internal completion step on the existing writer; rejection must throw to roll back every write. */
internal data class AtomicReconciliationCompletion(val additionalPeakBytes: Long,
    val acknowledge: suspend androidx.room.PooledConnection.(StoreMeta, DurableReconciliationOutcome, ReconciliationGrowthAllowance) -> Unit)

/** The one durable boundary for a local candidate and its immutable reconciliation outcome. */
internal sealed interface AtomicReconciliationAdmissionResult {
    data class Recorded(val value: DurableReconciliationOutcome) : AtomicReconciliationAdmissionResult
    data class AlreadyRecorded(val value: DurableReconciliationOutcome) : AtomicReconciliationAdmissionResult
    data class Conflict(val existing: DurableReconciliationOutcome?) : AtomicReconciliationAdmissionResult
    data object EvidenceIneligible : AtomicReconciliationAdmissionResult
    data object ProvenanceChanged : AtomicReconciliationAdmissionResult
    data object OwnershipIneligible : AtomicReconciliationAdmissionResult
    data object LayoutInvalid : AtomicReconciliationAdmissionResult
    data object CapacityRefused : AtomicReconciliationAdmissionResult
    data object LifecycleInconsistent : AtomicReconciliationAdmissionResult
    data object ConstraintRefused : AtomicReconciliationAdmissionResult
    data object StoreChanged : AtomicReconciliationAdmissionResult
}

/**
 * Couples the already-fenced candidate admission to its first immutable outcome in one transaction.
 * It has no classification, projection, count, link, retry, provider, parser, UI, or background role.
 */
internal class AtomicReconciliationAdmissions(
    private val admissions: UnclassifiedCandidateAdmissions,
    private val outcomes: ReconciliationOutcomes,
    private val completion: AtomicReconciliationCompletion? = null,
) {
    suspend fun admit(
        plan: DescriptorRelationshipPlan,
        provenance: RootReconciliationProvenance,
        candidate: UnclassifiedLocalGameCandidate,
        layout: UnclassifiedContentLayoutResult.Layout,
        assembly: MultiRelationshipEvidenceAssemblyResult,
        kind: RetainedReconciliationOutcomeKind = RetainedReconciliationOutcomeKind.Recorded,
    ): AtomicReconciliationAdmissionResult {
        val retained = (RetainedReconciliationOutcomes.retain(kind, plan, provenance, candidate, assembly)
            as? RetainedReconciliationOutcomeResult.Retained)?.value
            ?: return AtomicReconciliationAdmissionResult.EvidenceIneligible
        var durable: DurableReconciliationOutcome? = null
        val allowance = outcomes.prepareGrowth(layout, completion?.additionalPeakBytes ?: 0)
        val result = admissions.admit(plan, provenance, candidate, layout,
            (assembly as MultiRelationshipEvidenceAssemblyResult.Accepted).competitorSets,
            CandidateAdmissionLifecycleHooks(
                beforeNewCandidate = { _ ->
                    when (outcomes.preflightInTransaction(this, candidate.gameId, allowance)) {
                        OutcomePreflight.Available -> null
                        OutcomePreflight.Exists -> UnclassifiedCandidateAdmissionResult.LifecycleInconsistent
                        OutcomePreflight.CapacityRefused -> UnclassifiedCandidateAdmissionResult.CapacityRefused
                    }
                },
                onCandidatePresent = { _ ->
                    if (outcomes.preflightInTransaction(this, candidate.gameId, allowance) == OutcomePreflight.Exists) null
                    else UnclassifiedCandidateAdmissionResult.LifecycleInconsistent
                },
                onExistingCandidate = { meta, candidateResult ->
                    if (candidateResult != UnclassifiedCandidateAdmissionResult.AlreadyRecorded) null
                    else if (outcomes.preflightInTransaction(this, candidate.gameId, allowance) != OutcomePreflight.Exists) {
                        UnclassifiedCandidateAdmissionResult.LifecycleInconsistent
                    } else when (val outcome = outcomes.recordInTransaction(this, meta, retained, null, allowance)) {
                            is ReconciliationOutcomeResult.AlreadyRecorded -> {
                                completion?.acknowledge?.invoke(this, meta, outcome.value, allowance)
                                outcomes.requireExactInTransaction(this, outcome.value)
                                durable = outcome.value; null
                            }
                            is ReconciliationOutcomeResult.Conflict -> UnclassifiedCandidateAdmissionResult.Conflict
                            ReconciliationOutcomeResult.EvidenceIneligible -> UnclassifiedCandidateAdmissionResult.EvidenceIneligible
                            ReconciliationOutcomeResult.ProvenanceChanged -> UnclassifiedCandidateAdmissionResult.ProvenanceChanged
                            ReconciliationOutcomeResult.ConstraintRefused -> UnclassifiedCandidateAdmissionResult.ConstraintRefused
                            ReconciliationOutcomeResult.CapacityRefused -> UnclassifiedCandidateAdmissionResult.CapacityRefused
                            ReconciliationOutcomeResult.StoreChanged -> UnclassifiedCandidateAdmissionResult.StoreChanged
                            is ReconciliationOutcomeResult.Recorded -> UnclassifiedCandidateAdmissionResult.LifecycleInconsistent
                    }
                },
                afterNewCandidate = { meta ->
                    when (val outcome = outcomes.recordInTransaction(this, meta, retained, null, allowance)) {
                        is ReconciliationOutcomeResult.Recorded -> {
                                completion?.acknowledge?.invoke(this, meta, outcome.value, allowance)
                                outcomes.requireExactInTransaction(this, outcome.value)
                                durable = outcome.value; null
                            }
                        is ReconciliationOutcomeResult.AlreadyRecorded,
                        is ReconciliationOutcomeResult.Conflict -> UnclassifiedCandidateAdmissionResult.LifecycleInconsistent
                        ReconciliationOutcomeResult.EvidenceIneligible -> UnclassifiedCandidateAdmissionResult.EvidenceIneligible
                        ReconciliationOutcomeResult.ProvenanceChanged -> UnclassifiedCandidateAdmissionResult.ProvenanceChanged
                        ReconciliationOutcomeResult.ConstraintRefused -> UnclassifiedCandidateAdmissionResult.ConstraintRefused
                            ReconciliationOutcomeResult.CapacityRefused -> UnclassifiedCandidateAdmissionResult.CapacityRefused
                        ReconciliationOutcomeResult.StoreChanged -> UnclassifiedCandidateAdmissionResult.StoreChanged
                    }
                },
            ))
        return when (result) {
            UnclassifiedCandidateAdmissionResult.Recorded -> durable?.let(AtomicReconciliationAdmissionResult::Recorded)
                ?: AtomicReconciliationAdmissionResult.LifecycleInconsistent
            UnclassifiedCandidateAdmissionResult.AlreadyRecorded -> durable?.let(AtomicReconciliationAdmissionResult::AlreadyRecorded)
                ?: AtomicReconciliationAdmissionResult.LifecycleInconsistent
            UnclassifiedCandidateAdmissionResult.Conflict -> AtomicReconciliationAdmissionResult.Conflict(null)
            UnclassifiedCandidateAdmissionResult.EvidenceIneligible -> AtomicReconciliationAdmissionResult.EvidenceIneligible
            UnclassifiedCandidateAdmissionResult.ProvenanceChanged -> AtomicReconciliationAdmissionResult.ProvenanceChanged
            UnclassifiedCandidateAdmissionResult.OwnershipIneligible -> AtomicReconciliationAdmissionResult.OwnershipIneligible
            UnclassifiedCandidateAdmissionResult.LayoutInvalid -> AtomicReconciliationAdmissionResult.LayoutInvalid
            UnclassifiedCandidateAdmissionResult.CapacityRefused -> AtomicReconciliationAdmissionResult.CapacityRefused
            UnclassifiedCandidateAdmissionResult.LifecycleInconsistent -> AtomicReconciliationAdmissionResult.LifecycleInconsistent
            UnclassifiedCandidateAdmissionResult.ConstraintRefused -> AtomicReconciliationAdmissionResult.ConstraintRefused
            UnclassifiedCandidateAdmissionResult.StoreChanged -> AtomicReconciliationAdmissionResult.StoreChanged
        }
    }
}
