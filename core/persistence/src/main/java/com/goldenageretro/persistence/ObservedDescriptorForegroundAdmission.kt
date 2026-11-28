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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal sealed interface ObservedDescriptorForegroundResult {
    data class Finished(val result: ObservedDescriptorBatchResult) : ObservedDescriptorForegroundResult
    data class Unresolved(val reason: DescriptorUnresolvedReason) : ObservedDescriptorForegroundResult
    data object Changed : ObservedDescriptorForegroundResult
    data object CapacityRefused : ObservedDescriptorForegroundResult
    data object StoreChanged : ObservedDescriptorForegroundResult
    data object ResourceCloseFailed : ObservedDescriptorForegroundResult
    data object Busy : ObservedDescriptorForegroundResult
    data object Closed : ObservedDescriptorForegroundResult
    data object Cancelled : ObservedDescriptorForegroundResult
}

/** One foreground token, complete original discovery owners, and one atomic content/item acknowledgment. */
internal class ObservedDescriptorForegroundAdmission private constructor(private val store: DurableStore,
    private val ownerGeneration: UUID, private val binding: DescriptorReaderForegroundBinding,
    private val proofAdmission: RootScopeProofAdmission, private val writer: ObservedDescriptorBatchAdmissions,
    private val onDiscovery: (ActionDocumentDiscovery) -> Unit) : DescriptorBatchAttempt {
    companion object {
        suspend fun forStore(store: DurableStore, binding: DescriptorReaderForegroundBinding, verifier: RootScopeProofVerifier) =
            create(store, binding, verifier) {}
        internal suspend fun forTesting(store: DurableStore, binding: DescriptorReaderForegroundBinding,
            verifier: RootScopeProofVerifier, onDiscovery: (ActionDocumentDiscovery) -> Unit) = create(store, binding, verifier, onDiscovery)
        private suspend fun create(store: DurableStore, binding: DescriptorReaderForegroundBinding,
            verifier: RootScopeProofVerifier, onDiscovery: (ActionDocumentDiscovery) -> Unit): ObservedDescriptorForegroundAdmission {
            val generation = store.snapshot().generation
            return ObservedDescriptorForegroundAdmission(store, generation, binding,
                RootScopeProofAdmission(RootScopeRelations(store, generation), verifier), ObservedDescriptorBatchAdmissions.forStore(store), onDiscovery)
        }
    }

    private val active = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val job = AtomicReference<Job?>(null)
    override fun close() { closed.set(true); job.get()?.cancel() }

    override suspend fun admit(token: DescriptorBatchToken): ObservedDescriptorForegroundResult {
        if (closed.get()) return ObservedDescriptorForegroundResult.Closed
        if (!active.compareAndSet(false, true)) return ObservedDescriptorForegroundResult.Busy
        if (!started.compareAndSet(false, true)) { active.set(false); return ObservedDescriptorForegroundResult.Closed }
        val attempt = Job(currentCoroutineContext()[Job])
        job.set(attempt)
        if (closed.get()) attempt.cancel()
        val owners = ArrayList<ActionDocumentDiscovery>()
        return try {
            withContext(attempt) { run(token, owners) }
        } catch (failure: Refusal) { failure.result }
            catch (failure: DescriptorBatchRejected) { ObservedDescriptorForegroundResult.Finished(ObservedDescriptorBatchResult.Progress(failure.result)) }
            catch (_: CancellationException) { ObservedDescriptorForegroundResult.Cancelled }
            catch (_: android.database.SQLException) {
                ObservedDescriptorForegroundResult.Finished(ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.ConstraintRefused))
            } catch (_: IllegalArgumentException) { ObservedDescriptorForegroundResult.Changed }
            finally {
                owners.forEach(ActionDocumentDiscovery::close)
                attempt.cancel(); job.compareAndSet(attempt, null); active.set(false)
            }
    }

    private suspend fun run(token: DescriptorBatchToken, owners: MutableList<ActionDocumentDiscovery>): ObservedDescriptorForegroundResult {
        val caller = currentCoroutineContext(); caller.ensureActive()
        val expectedProvenance = preflight(token)
        caller.ensureActive()
        val closure = when (val result = DescriptorClosureReader(binding).read(token.batch.receipt, token.documentId)) {
            is DescriptorClosureReadResult.Planned -> result
            else -> refuseClosure(result)
        }
        caller.ensureActive()
        val budget = DescriptorClosurePlans.StringBudget()
        fit(budget.text(token.documentId) && budget.text(token.batch.receipt.rootId) && budget.optional(token.batch.action.afterRootId))
        closure.plan.relationships.forEach { fit(budget.text(it.descriptorDocumentId)) }
        val candidateRows = closure.observations.associateBy { it.documentId }
        val inputs = ArrayList<ObservedAdmissionInput>()
        val roots = LinkedHashMap<String, ActionDocumentEntry>()
        for (node in closure.plan.relationships) {
            caller.ensureActive()
            val owner = ActionDocumentDiscovery.forStore(store)
            owners += owner; onDiscovery(owner)
            var discovery = owner.begin(token.batch.action, token.batch.receipt, node.descriptorDocumentId)
            while (discovery is ActionDocumentDiscoveryResult.More) {
                caller.ensureActive(); discovery = owner.next(discovery.token)
            }
            caller.ensureActive()
            val scope = (discovery as? ActionDocumentDiscoveryResult.Found)?.value ?: when (discovery) {
                ActionDocumentDiscoveryResult.CapacityRefused -> unresolved(DescriptorUnresolvedReason.LimitReached)
                ActionDocumentDiscoveryResult.IncompleteScope -> unresolved(DescriptorUnresolvedReason.OwnershipUnresolved)
                ActionDocumentDiscoveryResult.Cancelled -> throw CancellationException("Discovery cancelled")
                else -> refuse(ObservedDescriptorForegroundResult.Changed)
            }
            fit(budget.text(scope.documentId))
            val self = scope.entries.singleOrNull { it.receipt == token.batch.receipt } ?: refuse(ObservedDescriptorForegroundResult.Changed)
            val candidate = ObservedRelationshipEvidence(self.receipt, self.root, node,
                (listOf(node.descriptorDocumentId) + node.members.map { it.documentId }).map { candidateRows[it] ?: refuse(ObservedDescriptorForegroundResult.Changed) })
            val sides = ArrayList<ObservedRelationshipEvidence>()
            for (entry in scope.entries) {
                caller.ensureActive(); retainDiscovery(budget, entry)
                val previous = roots[entry.receipt.rootId]
                if (previous != null && (previous.receipt != entry.receipt || previous.root != entry.root)) refuse(ObservedDescriptorForegroundResult.Changed)
                if (previous == null && roots.size == 129) unresolved(DescriptorUnresolvedReason.LimitReached)
                roots[entry.receipt.rootId] = entry
                val side = if (entry.receipt == self.receipt) candidate else readPeer(entry)
                caller.ensureActive()
                when (ObservedRelationshipComparison.validate(side, budget)) {
                    null -> Unit
                    ObservedRelationshipComparisonResult.CapacityRefused -> unresolved(DescriptorUnresolvedReason.LimitReached)
                    else -> refuse(ObservedDescriptorForegroundResult.Changed)
                }
                val descriptor = side.observations.singleOrNull { it.documentId == node.descriptorDocumentId }
                    ?: refuse(ObservedDescriptorForegroundResult.Changed)
                if (!sameSource(descriptor, entry.observation)) refuse(ObservedDescriptorForegroundResult.Changed)
                if (entry.receipt != self.receipt && ObservedRelationshipComparison.compare(candidate, side) != ObservedRelationshipComparisonResult.Equivalent) {
                    unresolved(DescriptorUnresolvedReason.Conflict)
                }
                sides += side
            }
            inputs += ObservedAdmissionInput(owner, ObservedDescriptorScope(scope, sides))
        }
        val candidate = roots[token.batch.receipt.rootId] ?: refuse(ObservedDescriptorForegroundResult.Changed)
        val entryRoots = inputs.single { it.scope.discovery.documentId == token.documentId }.scope.discovery.entries.map { it.receipt.rootId }.toSet()
        val proofs = ArrayList<RootScopeCurrentProof>()
        for (peer in roots.values) {
            if (peer.receipt.rootId == candidate.receipt.rootId) continue
            caller.ensureActive()
            fit(budget.text(candidate.receipt.rootId) && budget.text(peer.receipt.rootId))
            proofs += proof(token, candidate, peer, peer.receipt.rootId in entryRoots)
        }
        caller.ensureActive()
        when (ObservedEvidenceAssemblies.assemble(closure.plan, inputs.map { it.scope }, proofs)) {
            is ObservedEvidenceAssemblyResult.Accepted -> Unit
            ObservedEvidenceAssemblyResult.CapacityRefused -> unresolved(DescriptorUnresolvedReason.LimitReached)
            ObservedEvidenceAssemblyResult.OwnershipIneligible -> unresolved(DescriptorUnresolvedReason.OwnershipUnresolved)
            else -> refuse(ObservedDescriptorForegroundResult.Changed)
        }
        caller.ensureActive()
        return ObservedDescriptorForegroundResult.Finished(writer.admit(token, closure.plan, expectedProvenance, inputs, proofs))
    }

    private suspend fun preflight(token: DescriptorBatchToken): Long? = store.assetTransaction { meta ->
        if (meta.generation != ownerGeneration.toString()) refuse(ObservedDescriptorForegroundResult.StoreChanged)
        if (token.batch.action.phase !in setOf("ready","partial") || token.batch.phase != "open" || token.batch.revision <= 0) refuse(ObservedDescriptorForegroundResult.Changed)
        DescriptorBatchTransactions.fence(this, token.batch.action, token.batch.receipt)
        val current = DescriptorBatchTransactions.batch(this, token.batch.action, token.batch.receipt.rootId)
            ?: refuse(ObservedDescriptorForegroundResult.Changed)
        if (current.receipt != token.batch.receipt || current.revision < token.batch.revision) refuse(ObservedDescriptorForegroundResult.Changed)
        DescriptorBatchTransactions.tail(this, current)
        val observation = DescriptorBatchTransactions.observation(this, current, token.documentId) ?: refuse(ObservedDescriptorForegroundResult.Changed)
        if (observation.observationDigest != token.observationDigest || observation.grammar != token.grammar) refuse(ObservedDescriptorForegroundResult.Changed)
        when (val item = DescriptorBatchTransactions.item(this, current, token.documentId)) {
            null -> if (DescriptorBatchTransactions.first(this, current) != token) refuse(ObservedDescriptorForegroundResult.Changed)
            is DescriptorBatchItem.Unresolved -> unresolved(DescriptorUnresolvedReason.Conflict)
            is DescriptorBatchItem.Admitted -> if (item.observationDigest != token.observationDigest || item.grammar != token.grammar) refuse(ObservedDescriptorForegroundResult.Changed)
        }
        val provenance = ReconciliationProvenanceQueries.current(this, token.batch.receipt.rootId, token.documentId)
        if (provenance != null && provenance.provenanceRevision <= 0) refuse(ObservedDescriptorForegroundResult.Changed)
        provenance?.provenanceRevision
    }

    private suspend fun readPeer(entry: ActionDocumentEntry): ObservedRelationshipEvidence {
        val bound = binding.bind(DescriptorReaderAndroidAuthorityRequest(entry.receipt, null, entry.observation.documentId))
        currentCoroutineContext().ensureActive()
        val result = bound.result as? DescriptorReaderStreamBindingResult.ReaderResult ?: refuseBinding(bound.result)
        val parsed = result.result as? DescriptorRelationshipReadResult.Parsed ?: refuseReader(result.result)
        val request = bound.readerRequest ?: refuse(ObservedDescriptorForegroundResult.Changed)
        val node = parsed.declaration
        if (request.receipt != entry.receipt || request.descriptorDocumentId != entry.observation.documentId ||
            node.descriptorDocumentId != entry.observation.documentId || request.bytes.isNotEmpty()) refuse(ObservedDescriptorForegroundResult.Changed)
        if (request.observations.size > 513 || node.members.size !in 1..64 || node.tracks.size > 4096) unresolved(DescriptorUnresolvedReason.LimitReached)
        val rows = request.observations.associateBy { it.documentId }
        if (rows.size != request.observations.size) refuse(ObservedDescriptorForegroundResult.Changed)
        val relevant = (listOf(node.descriptorDocumentId) + node.members.map { it.documentId }).map { rows[it] ?: refuse(ObservedDescriptorForegroundResult.Changed) }
        val plan = DescriptorRelationshipPlanner(entry.receipt, relevant).plan(listOf(node)) as? DescriptorRelationshipPlanResult.Planned
            ?: unresolved(DescriptorUnresolvedReason.InvalidStructure)
        return ObservedRelationshipEvidence(entry.receipt, entry.root, plan.plan.relationships.single(), relevant)
    }

    private suspend fun proof(token: DescriptorBatchToken, candidate: ActionDocumentEntry, peer: ActionDocumentEntry,
        competesForEntry: Boolean): RootScopeCurrentProof {
        val expected = if (candidate.root.rootId < peer.root.rootId) candidate.root to peer.root else peer.root to candidate.root
        suspend fun current(): RootScopeCurrentProof? = store.assetTransaction { meta ->
            if (meta.generation != ownerGeneration.toString()) refuse(ObservedDescriptorForegroundResult.StoreChanged)
            DescriptorBatchTransactions.fence(this, token.batch.action, token.batch.receipt)
            if (RootScopeRelationTransactions.observe(this, expected.first.rootId, expected.second.rootId) != expected) refuse(ObservedDescriptorForegroundResult.Changed)
            RootScopeRelationTransactions.currentProof(this, expected.first.rootId, expected.second.rootId)
        }
        var saved = current()
        currentCoroutineContext().ensureActive()
        if (saved == null || saved.proof.proofKind != RootScopeProofKind.ProviderValidated || saved.proof.relation == RootScopeRelation.Unknown) {
            val result = proofAdmission.admit(expected.first.rootId, expected.second.rootId)
            currentCoroutineContext().ensureActive()
            when (result) {
                is RootScopeProofAdmissionResult.Finished -> when (result.storeResult) {
                    is RootScopeRelationResult.Recorded, is RootScopeRelationResult.AlreadyRecorded -> Unit
                    RootScopeRelationResult.CapacityRefused -> refuse(ObservedDescriptorForegroundResult.CapacityRefused)
                    RootScopeRelationResult.StoreChanged -> refuse(ObservedDescriptorForegroundResult.StoreChanged)
                    RootScopeRelationResult.ConstraintRefused -> refuse(ObservedDescriptorForegroundResult.Finished(
                        ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.ConstraintRefused)))
                    else -> refuse(ObservedDescriptorForegroundResult.Changed)
                }
                RootScopeProofAdmissionResult.Cancelled -> throw CancellationException("Proof cancelled")
                RootScopeProofAdmissionResult.Busy -> refuse(ObservedDescriptorForegroundResult.Busy)
                RootScopeProofAdmissionResult.RootsIneligible -> refuse(ObservedDescriptorForegroundResult.Changed)
                is RootScopeProofAdmissionResult.VerifierRefused -> unresolved(DescriptorUnresolvedReason.OwnershipUnresolved)
            }
            saved = current()
        }
        val selectedOwner = saved?.let(RootScopeOwnerSelector::owner)
        if (saved == null || saved.proof.proofKind != RootScopeProofKind.ProviderValidated || selectedOwner == null ||
            competesForEntry && selectedOwner != candidate.receipt.rootId) {
            unresolved(DescriptorUnresolvedReason.OwnershipUnresolved)
        }
        return saved
    }

    private fun retainDiscovery(budget: DescriptorClosurePlans.StringBudget, entry: ActionDocumentEntry) {
        val root = entry.root.descriptor; val row = entry.observation
        fit(budget.text(entry.receipt.rootId) && budget.text(entry.root.rootId) && budget.optional(root.androidProfile, 256) &&
            budget.optional(root.providerAuthority, 256) && budget.optional(root.treeDocumentId) && budget.text(row.documentId) &&
            budget.optional(row.parentDocumentId) && budget.optional(row.mimeType, 256) && budget.optional(row.displayName, 255))
    }
    private fun sameSource(a: ScanObservationRow, b: ScanObservationRow) = a.generationId == b.generationId &&
        a.documentId == b.documentId && a.parentDocumentId == b.parentDocumentId && a.mimeType == b.mimeType &&
        a.displayName == b.displayName && a.sizeBytes == b.sizeBytes && a.lastModifiedMillis == b.lastModifiedMillis && a.flags == b.flags
    private fun refuseClosure(result: DescriptorClosureReadResult): Nothing = when (result) {
        is DescriptorClosureReadResult.BindingRefused -> refuseBinding(result.reason)
        is DescriptorClosureReadResult.ReaderRefused -> refuseReader(result.reason)
        is DescriptorClosureReadResult.Rejected -> unresolved(DescriptorUnresolvedReason.InvalidStructure)
        DescriptorClosureReadResult.CapacityRefused -> unresolved(DescriptorUnresolvedReason.LimitReached)
        DescriptorClosureReadResult.Cancelled -> throw CancellationException("Closure cancelled")
        else -> refuse(ObservedDescriptorForegroundResult.Changed)
    }
    private fun refuseBinding(result: DescriptorReaderStreamBindingResult): Nothing = when (result) {
        DescriptorReaderStreamBindingResult.ResourceCloseFailed -> refuse(ObservedDescriptorForegroundResult.ResourceCloseFailed)
        DescriptorReaderStreamBindingResult.Cancelled -> throw CancellationException("Binding cancelled")
        DescriptorReaderStreamBindingResult.DurableFenceChanged, DescriptorReaderStreamBindingResult.DescriptorMetadataChanged -> refuse(ObservedDescriptorForegroundResult.Changed)
        DescriptorReaderStreamBindingResult.ByteLimitReached -> unresolved(DescriptorUnresolvedReason.LimitReached)
        else -> unresolved(DescriptorUnresolvedReason.ReadUnavailable)
    }
    private fun refuseReader(result: DescriptorRelationshipReadResult): Nothing = when (result) {
        DescriptorRelationshipReadResult.LimitReached -> unresolved(DescriptorUnresolvedReason.LimitReached)
        DescriptorRelationshipReadResult.UnsupportedFormat -> unresolved(DescriptorUnresolvedReason.UnsupportedFormat)
        DescriptorRelationshipReadResult.ReferenceIneligible -> unresolved(DescriptorUnresolvedReason.ReferenceIneligible)
        else -> unresolved(DescriptorUnresolvedReason.InvalidStructure)
    }
    private fun fit(value: Boolean) { if (!value) unresolved(DescriptorUnresolvedReason.LimitReached) }
    private fun unresolved(reason: DescriptorUnresolvedReason): Nothing = refuse(ObservedDescriptorForegroundResult.Unresolved(reason))
    private fun refuse(result: ObservedDescriptorForegroundResult): Nothing = throw Refusal(result)
    private class Refusal(val result: ObservedDescriptorForegroundResult) : RuntimeException()
}
