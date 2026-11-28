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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ObservedReconciliationFailure {
    EvidenceIneligible, EvidenceChanged, OwnershipChanged, ProvenanceChanged, LifecycleInconsistent,
    Conflict, CapacityRefused, ConstraintRefused, StoreChanged, Cancelled,
}
internal sealed interface ObservedReconciliationAdmissionResult {
    data class Recorded(val value: DurableReconciliationOutcome) : ObservedReconciliationAdmissionResult
    data class AlreadyRecorded(val value: DurableReconciliationOutcome) : ObservedReconciliationAdmissionResult
    data class Refused(val reason: ObservedReconciliationFailure) : ObservedReconciliationAdmissionResult
}
internal class ObservedAdmissionRefusal(val reason: ObservedReconciliationFailure) : RuntimeException()

/** Original discovery owners, entry provenance, candidate and all observed dependencies share one writer. */
internal class ObservedReconciliationAdmissions private constructor(private val store: DurableStore,
    private val ownerGeneration: UUID, private val growth: ReconciliationGrowthBudget, private val checkpoint: (String) -> Unit,
    private val completion: AtomicReconciliationCompletion?) {
    companion object {
        suspend fun forStore(store: DurableStore, completion: AtomicReconciliationCompletion? = null): ObservedReconciliationAdmissions =
            ObservedReconciliationAdmissions(store, store.snapshot().generation, ReconciliationGrowthBudget.forStore(store), {}, completion)
        internal suspend fun forTesting(store: DurableStore, growth: ReconciliationGrowthBudget = ReconciliationGrowthBudget.forStore(store),
            checkpoint: (String) -> Unit = {}, completion: AtomicReconciliationCompletion? = null): ObservedReconciliationAdmissions =
            ObservedReconciliationAdmissions(store, store.snapshot().generation, growth, checkpoint, completion)
    }

    internal fun withCompletion(completion: AtomicReconciliationCompletion): ObservedReconciliationAdmissions =
        ObservedReconciliationAdmissions(store, ownerGeneration, growth, checkpoint, completion)

    suspend fun admit(plan: DescriptorRelationshipPlan, expectedProvenanceRevision: Long?,
        inputs: List<ObservedAdmissionInput>, proofs: List<RootScopeCurrentProof>): ObservedReconciliationAdmissionResult = try {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (inputs.size !in 1..128) refuse(ObservedReconciliationFailure.CapacityRefused)
        val assembly = when (val result = ObservedEvidenceAssemblies.assemble(plan, inputs.map { it.scope }, proofs)) {
            is ObservedEvidenceAssemblyResult.Accepted -> result.value
            ObservedEvidenceAssemblyResult.CapacityRefused -> refuse(ObservedReconciliationFailure.CapacityRefused)
            else -> refuse(ObservedReconciliationFailure.EvidenceIneligible)
        }
        if (assembly.stamp.ownerGeneration != ownerGeneration) refuse(ObservedReconciliationFailure.StoreChanged)
        val estimateCandidate = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as? UnclassifiedLocalGameIdentityResult.Candidate)?.value
            ?: refuse(ObservedReconciliationFailure.EvidenceIneligible)
        val estimateLayout = UnclassifiedContentLayout.layout(estimateCandidate, plan, 1) as? UnclassifiedContentLayoutResult.Layout
            ?: refuse(ObservedReconciliationFailure.EvidenceIneligible)
        val completionPeak = completion?.additionalPeakBytes ?: 0
        if (completionPeak !in 0..ReconciliationGrowthBudget.MAX_ESTIMATED_PEAK) refuse(ObservedReconciliationFailure.CapacityRefused)
        val allowance = growth.capture(estimateLayout, ObservedReconciliationRows.additionalPeak(assembly) + completionPeak)
        caller.ensureActive()
        store.assetTransaction { meta ->
            fun cut(name: String) { caller.ensureActive(); checkpoint(name); caller.ensureActive() }
            if (meta.generation != ownerGeneration.toString()) refuse(ObservedReconciliationFailure.StoreChanged)
            ObservedAdmissionEvidence.validate(this, meta, plan, inputs, proofs, assembly, caller)
            cut("evidence")
            val oldProvenance = ReconciliationProvenanceQueries.current(this, plan.receipt.rootId, assembly.entryDocumentId)
            if (!(oldProvenance?.isBoundTo(plan.receipt) == true && oldProvenance.planDigest == estimateCandidate.planDigest) &&
                !allowance.allowsGrowth()) refuse(ObservedReconciliationFailure.CapacityRefused)
            val provenance = when (val recorded = RootReconciliationProvenances(store, ownerGeneration)
                .recordObservedInTransaction(this, meta, plan, expectedProvenanceRevision)) {
                is RootReconciliationProvenanceResult.Recorded -> recorded.value
                RootReconciliationProvenanceResult.ConstraintRefused -> refuse(ObservedReconciliationFailure.ConstraintRefused)
                else -> refuse(ObservedReconciliationFailure.ProvenanceChanged)
            }
            cut("provenance")
            val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, provenance.provenanceRevision) as? UnclassifiedLocalGameIdentityResult.Candidate)?.value
                ?: refuse(ObservedReconciliationFailure.EvidenceIneligible)
            val layout = UnclassifiedContentLayout.layout(candidate, plan, provenance.provenanceRevision) as? UnclassifiedContentLayoutResult.Layout
                ?: refuse(ObservedReconciliationFailure.EvidenceIneligible)
            val outcome = DurableReconciliationOutcome(candidate.gameId, plan.receipt.rootId, plan.receipt.generationId,
                plan.receipt.rootAvailabilityRevision, plan.receipt.receiptRevision, provenance.provenanceRevision,
                candidate.planDigest, assembly.fingerprint, RetainedReconciliationOutcomeKind.Recorded, 1, assembly.entryDocumentId, 2)
            val candidateExists = usePrepared("SELECT 1 FROM game_identity WHERE gameId=?") { it.bindText(1, candidate.gameId.toString()); it.step() }
            val outcomeExists = ObservedReconciliationRows.outcomeExists(this, candidate.gameId)
            if (candidateExists != outcomeExists) refuse(ObservedReconciliationFailure.LifecycleInconsistent)
            if (candidateExists) {
                if (oldProvenance != provenance) refuse(ObservedReconciliationFailure.LifecycleInconsistent)
                ObservedReconciliationRows.requireExact(this, outcome, assembly, caller)
            } else if (!allowance.allowsGrowth()) refuse(ObservedReconciliationFailure.CapacityRefused)
            val stored = CandidateContentTransactions.record(this, meta, plan, candidate, layout, checkpoint = { cut("content_row") })
            if (stored != (if (candidateExists) UnclassifiedCandidateAdmissionResult.AlreadyRecorded else UnclassifiedCandidateAdmissionResult.Recorded)) {
                refuse(ObservedReconciliationFailure.Conflict)
            }
            cut("content")
            if (!candidateExists) ObservedReconciliationRows.insert(this, outcome, assembly, caller, ::cut)
            completion?.acknowledge?.invoke(this, meta, outcome, allowance)
            cut("complete")
            if (!candidateExists && !allowance.allowsGrowth()) refuse(ObservedReconciliationFailure.CapacityRefused)
            ObservedReconciliationRows.requireExact(this, outcome, assembly, caller)
            CandidateContentTransactions.requireNewLayout(this, plan, candidate, layout)
            if (ReconciliationProvenanceQueries.current(this, provenance.rootId, provenance.descriptorDocumentId) != provenance) {
                refuse(ObservedReconciliationFailure.ProvenanceChanged)
            }
            ObservedAdmissionEvidence.validate(this, meta, plan, inputs, proofs, assembly, caller)
            caller.ensureActive()
            if (candidateExists) ObservedReconciliationAdmissionResult.AlreadyRecorded(outcome)
            else ObservedReconciliationAdmissionResult.Recorded(outcome)
        }
    } catch (refused: ObservedAdmissionRefusal) { ObservedReconciliationAdmissionResult.Refused(refused.reason)
    } catch (_: CandidateAdmissionRollback) { ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.ConstraintRefused)
    } catch (_: android.database.SQLException) { ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.ConstraintRefused)
    } catch (_: CancellationException) { ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.Cancelled)
    } catch (_: IllegalArgumentException) { ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.EvidenceIneligible) }

    private fun refuse(reason: ObservedReconciliationFailure): Nothing = throw ObservedAdmissionRefusal(reason)
}
