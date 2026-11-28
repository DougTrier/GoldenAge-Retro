/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.provider.DocumentsContract
import androidx.room.PooledConnection
import com.goldenageretro.persistence.LibraryPreparationQueries.refuse
import com.goldenageretro.persistence.LibraryPreparationQueries.sum
import com.goldenageretro.persistence.LibraryPreparationQueries.uuid
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface LibraryPreparationResult {
    /** Historical on inspect; all other Found results have a verified current fence at return from the writer. */
    data class Found(val state: LibraryPreparationRow) : LibraryPreparationResult
    data class NeedsOwnership(val state: LibraryPreparationRow, val receipt: ScanPublicationReceipt,
        val observation: CompletedScanObservation) : LibraryPreparationResult
    data class NeedsProof(val state: LibraryPreparationRow, val firstRootId: String, val secondRootId: String) : LibraryPreparationResult
    data class NeedsBinding(val state: LibraryPreparationRow, val receipt: ScanPublicationReceipt, val documentId: String) : LibraryPreparationResult
    data class PreparationSourceRefused(val reason: ActionDocumentDiscoveryResult) : LibraryPreparationResult
    data class ProofChecked(val state: LibraryPreparationRow, val fact: LibraryPreparationProofRow) : LibraryPreparationResult
    data class ProofSourceRefused(val reason: ActionDocumentDiscoveryResult) : LibraryPreparationResult
    data class ProofRefused(val reason: RootScopeRelationResult) : LibraryPreparationResult
    data class VerificationInterrupted(val state: LibraryPreparationRow) : LibraryPreparationResult
    data class IdentityRefused(val reason: LocalLibraryIdentityResult) : LibraryPreparationResult
    data object Missing : LibraryPreparationResult
    data object Changed : LibraryPreparationResult
    data object Ineligible : LibraryPreparationResult
    data object StoreChanged : LibraryPreparationResult
    data object CapacityRefused : LibraryPreparationResult
    data object ConstraintRefused : LibraryPreparationResult
    data object Unavailable : LibraryPreparationResult
    data object Busy : LibraryPreparationResult
    data object Closed : LibraryPreparationResult
    data object Cancelled : LibraryPreparationResult
}

/** One foreground preparation operation; proof calls retain ownership through actual verifier quiescence. */
internal class LibraryPreparationProgress private constructor(private val store: DurableStore, private val generation: UUID,
    private val budget: ReconciliationGrowthBudget, private val checkpoint: suspend (PooledConnection,String) -> Unit,
    /** Prepares single-folder files inside the batch's transaction (baseline 39); the scan coordinator turns it on. */
    private val inline: Boolean = false,
    /** Monotonic nanoseconds; a test supplies its own to force the time limit ([BATCH_NANOS]). */
    private val clock: () -> Long = System::nanoTime) {
    private val active = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val job = AtomicReference<Job?>(null)
    private data class Frame(val action: ScanActionSnapshot, val sequence: Long, val epoch: Long)
    private data class PreparedItem(val receipt: ScanPublicationReceipt, val row: CompletedScanObservation,
        val binding: LocalSourceBinding? = null, val unresolved: LibraryPreparationUnresolvedReason? = null, val carried: String? = null)
    private val identities = LocalLibraryIdentities.forGeneration(store,generation)
    private val ownership = SourceObservationOwnership.forGeneration(store,generation)

    fun close() { closed.set(true); job.get()?.cancel() }

    suspend fun inspect(actionId: UUID): LibraryPreparationResult = operation { live ->
        store.assetTransaction {
            live(); owner(this)
            val saved = LibraryPreparationQueries.read(this,actionId)
            live()
            saved?.let(LibraryPreparationResult::Found) ?: LibraryPreparationResult.Missing
        }
    }

    suspend fun begin(actionId: UUID): LibraryPreparationResult = start(actionId,null,null)
    suspend fun restart(actionId: UUID, attemptId: UUID, revision: Long): LibraryPreparationResult = start(actionId,attemptId,revision)

    private suspend fun start(actionId: UUID, expectedAttempt: UUID?, expectedRevision: Long?): LibraryPreparationResult = operation { live ->
        val allowance = budget.capture(null,ADDITIONAL_PEAK_BYTES)
        live()
        store.assetTransaction {
            live(); owner(this)
            val prior = LibraryPreparationQueries.read(this,actionId)
            if (expectedAttempt != null && (prior == null || prior.attemptId != expectedAttempt.toString() || prior.preparationRevision != expectedRevision)) {
                refuse(LibraryPreparationResult.Changed)
            }
            val frame = frame(this,actionId)
            if (prior != null && expectedAttempt == null) {
                current(prior,frame); LibraryPreparationProofQueries.requireNoPending(this,prior); live()
                return@assetTransaction LibraryPreparationResult.Found(prior)
            }
            val next = LibraryPreparationRow(actionId.toString(),UUID.randomUUID().toString(),generation.toString(),
                frame.action.registryRevision,frame.action.revision,frame.sequence,frame.epoch,
                if (prior == null) 1 else sum(prior.preparationRevision,1),"roots",null,null,null,null,null,null,0,0,0,0,0,0)
            commit(this,frame,next,prior == null,allowance,live)
        }
    }

    suspend fun advance(actionId: UUID, attemptId: UUID, revision: Long): LibraryPreparationResult = operation { live ->
        val allowance = budget.capture(null,ADDITIONAL_PEAK_BYTES)
        val caller = currentCoroutineContext()
        live()
        store.assetTransaction { meta ->
            live(); owner(this)
            val prior = LibraryPreparationQueries.read(this,actionId) ?: refuse(LibraryPreparationResult.Missing)
            if (prior.attemptId != attemptId.toString() || prior.preparationRevision != revision) refuse(LibraryPreparationResult.Changed)
            val frame = frame(this,actionId); current(prior,frame)
            LibraryPreparationProofQueries.requireNoPending(this,prior)
            if (prior.phase == "complete") return@assetTransaction LibraryPreparationResult.Found(prior)
            val next = when (prior.phase) {
                "roots" -> {
                    val roots = ScanActionScopeQueries.page(this,frame.action,prior.afterRootId,LibraryPreparationQueries.ROOT_PAGE_SIZE+1)
                    val page = roots.take(LibraryPreparationQueries.ROOT_PAGE_SIZE)
                    prior.copy(capturedRootCount=sum(prior.capturedRootCount,page.size.toLong()),
                        phase=if (roots.size > page.size) "roots" else "select_root",
                        afterRootId=if (roots.size > page.size) page.last().rootId else null)
                }
                "select_root" -> {
                    val root = ScanActionScopeQueries.page(this,frame.action,prior.afterRootId,1).singleOrNull()
                    if (root == null) {
                        if (prior.completedRootCount != prior.capturedRootCount) refuse()
                        prior.copy(phase="complete")
                    } else {
                        if (prior.completedRootCount >= prior.capturedRootCount) refuse()
                        val receipt = root.receipt
                        if(receipt == null) prior.copy(afterRootId=root.rootId,completedRootCount=sum(prior.completedRootCount,1))
                        else prior.copy(phase="observations",currentRootId=receipt.rootId,currentGenerationId=receipt.generationId.toString(),
                            currentRootAvailabilityRevision=receipt.rootAvailabilityRevision,currentReceiptRevision=receipt.receiptRevision)
                    }
                }
                "observations" -> {
                    val receipt = LibraryPreparationQueries.receipt(prior)
                    DescriptorBatchTransactions.fence(this,frame.action,receipt)
                    CompletedScanObservationQueries.root(this,receipt)
                    val row = CompletedScanObservationQueries.next(this,receipt,prior.afterDocumentId)
                    if (row == null) prior.copy(phase="select_root",afterRootId=receipt.rootId,currentRootId=null,currentGenerationId=null,
                        currentRootAvailabilityRevision=null,currentReceiptRevision=null,afterDocumentId=null,completedRootCount=sum(prior.completedRootCount,1))
                    else {
                        // Measured before any batch write: an inline file's identity writes happen while the batch is built.
                        val before = LibraryPreparationQueries.totalChanges(this)
                        val run = batch(this,meta,caller,frame,prior,receipt,row,allowance,live)
                        if (run.items.isEmpty()) { live(); return@assetTransaction LibraryPreparationResult.NeedsOwnership(prior,receipt,row) }
                        return@assetTransaction commitBatch(this,frame,prior,receipt,run,before,allowance,live)
                    }
                }
                else -> refuse()
            }.copy(preparationRevision=sum(prior.preparationRevision,1))
            commit(this,frame,next,false,allowance,live)
        }
    }

    /** Only original private discovery can bind the actual next source observation; snapshots cannot skip it. */
    suspend fun bind(actionId: UUID, attemptId: UUID, revision: Long, discovery: SourceObservationDiscovery): LibraryPreparationResult = operation { live ->
        val caller = currentCoroutineContext()
        val allowance = budget.capture(null,ADDITIONAL_PEAK_BYTES)
        val identities = LocalLibraryIdentities.forStore(store)
        val ownership = SourceObservationOwnership.forStore(store)
        fun liveSource() {
            live()
            if (!discovery.retainsCompletion()) refuse(LibraryPreparationResult.IdentityRefused(LocalLibraryIdentityResult.ObservationRefused(
                SourceObservationOwnershipResult.SourceRefused(ActionDocumentDiscoveryResult.Closed))))
        }
        store.assetTransaction { meta ->
            liveSource(); owner(this)
            val prior = LibraryPreparationQueries.read(this,actionId) ?: refuse(LibraryPreparationResult.Missing)
            if (prior.attemptId != attemptId.toString() || prior.preparationRevision != revision) refuse(LibraryPreparationResult.Changed)
            val frame = frame(this,actionId); current(prior,frame)
            LibraryPreparationProofQueries.requireNoPending(this,prior)
            if (prior.phase != "observations") refuse()
            val receipt = LibraryPreparationQueries.receipt(prior)
            DescriptorBatchTransactions.fence(this,frame.action,receipt)
            val row = CompletedScanObservationQueries.next(this,receipt,prior.afterDocumentId) ?: refuse()
            if (row.metadata.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) refuse()
            val next = prior.copy(afterDocumentId=row.metadata.documentId,observationCount=sum(prior.observationCount,1),
                boundCount=sum(prior.boundCount,1),preparationRevision=sum(prior.preparationRevision,1))
            val before = LibraryPreparationQueries.totalChanges(this)
            val bound = identities.bindInTransaction(this,meta,caller,discovery,ownership,allowance,
                beforeBinding = { evidence, existing ->
                    validateSource(frame,receipt,row,evidence.discovery)
                    headroom(frame,before,if(existing == null) 4 else 2,allowance)
                    liveSource()
                }, nestedCheckpoint = { point -> checkpoint(this,"identity_$point"); liveSource() })
            commit(this,frame,next,false,allowance,::liveSource,PreparedItem(receipt,row,bound),prior.afterDocumentId,before)
        }
    }

    /** Derives work or a finite unresolved result from the actual original private evidence; no caller reason/skip. */
    suspend fun resolve(actionId: UUID, attemptId: UUID, revision: Long, discovery: SourceObservationDiscovery): LibraryPreparationResult = operation { live ->
        val caller=currentCoroutineContext()
        val allowance=budget.capture(null,ADDITIONAL_PEAK_BYTES)
        fun liveSource() {
            live()
            if(!discovery.retainsPreparationEvidence()) refuse(LibraryPreparationResult.PreparationSourceRefused(ActionDocumentDiscoveryResult.Closed))
        }
        store.assetTransaction { meta ->
            liveSource(); owner(this)
            val prior=LibraryPreparationQueries.read(this,actionId) ?: refuse(LibraryPreparationResult.Missing)
            if(prior.attemptId != attemptId.toString() || prior.preparationRevision != revision) refuse(LibraryPreparationResult.Changed)
            val frame=frame(this,actionId); current(prior,frame)
            LibraryPreparationProofQueries.requireNoPending(this,prior)
            if(prior.phase != "observations") refuse()
            val receipt=LibraryPreparationQueries.receipt(prior)
            DescriptorBatchTransactions.fence(this,frame.action,receipt)
            val row=CompletedScanObservationQueries.next(this,receipt,prior.afterDocumentId) ?: refuse()
            if(row.metadata.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) refuse()
            val decision=when(val evidence=discovery.validatePreparationInTransaction(this,meta,caller)) {
                is SourcePreparationEvidence.Refused -> refuse(LibraryPreparationResult.PreparationSourceRefused(evidence.reason))
                is SourcePreparationEvidence.Complete -> {
                    validateSource(frame,receipt,row,evidence.scope)
                    LibraryPreparationDecision.evaluate(this,prior,evidence.scope,::liveSource)
                }
                is SourcePreparationEvidence.IncompleteScope -> {
                    validateEntry(frame,receipt,row,evidence.stamp,evidence.documentId,evidence.evidenceRevision,evidence.candidate)
                    LibraryPreparationDecision.Unresolved(LibraryPreparationUnresolvedReason.OwnershipUnresolved)
                }
                is SourcePreparationEvidence.MatchLimit -> {
                    validateEntry(frame,receipt,row,evidence.stamp,evidence.documentId,evidence.evidenceRevision,evidence.candidate)
                    LibraryPreparationDecision.Unresolved(LibraryPreparationUnresolvedReason.MatchLimitReached)
                }
            }
            checkpoint(this,"decision"); liveSource(); owner(this)
            if(frame(this,actionId) != frame || LibraryPreparationQueries.read(this,actionId) != prior) refuse(LibraryPreparationResult.Changed)
            when(decision) {
                is LibraryPreparationDecision.Proof -> LibraryPreparationResult.NeedsProof(prior,decision.firstRootId,decision.secondRootId)
                is LibraryPreparationDecision.Owner -> LibraryPreparationResult.NeedsBinding(prior,decision.receipt,row.metadata.documentId)
                is LibraryPreparationDecision.Unresolved -> {
                    val next=prior.copy(afterDocumentId=row.metadata.documentId,observationCount=sum(prior.observationCount,1),
                        unresolvedCount=sum(prior.unresolvedCount,1),preparationRevision=sum(prior.preparationRevision,1))
                    commit(this,frame,next,false,allowance,::liveSource,PreparedItem(receipt,row,unresolved=decision.reason),prior.afterDocumentId)
                }
            }
        }
    }

    private data class ProofScope(val frame: Frame, val state: LibraryPreparationRow, val receipt: ScanPublicationReceipt,
        val row: CompletedScanObservation, val observed: Pair<RootScopeObservation,RootScopeObservation>, val retained: RootScopeStoredProof?)
    private sealed interface ProofStart {
        data class Done(val result: LibraryPreparationResult.ProofChecked) : ProofStart
        data class Pending(val scope: ProofScope, val claim: LibraryPreparationProofClaimRow) : ProofStart
    }

    /** One private invocation owns claim → provider → atomic result. Persisted rows cannot recreate this continuation. */
    suspend fun prove(actionId: UUID, attemptId: UUID, revision: Long, discovery: SourceObservationDiscovery,
        firstRoot: String, secondRoot: String, verifier: RootScopeProofVerifier): LibraryPreparationResult = operation { live ->
        val caller = currentCoroutineContext()
        fun liveSource() {
            live()
            if (!discovery.retainsCompletion()) refuse(LibraryPreparationResult.ProofSourceRefused(ActionDocumentDiscoveryResult.Closed))
        }
        val allowance = budget.capture(null,ADDITIONAL_PEAK_BYTES)
        val begin = store.assetTransaction { meta ->
            liveSource(); owner(this)
            val prior = LibraryPreparationQueries.read(this,actionId) ?: refuse(LibraryPreparationResult.Missing)
            if (prior.attemptId != attemptId.toString() || prior.preparationRevision != revision) refuse(LibraryPreparationResult.Changed)
            val frame = frame(this,actionId); current(prior,frame)
            LibraryPreparationProofQueries.requireNoPending(this,prior)
            if (prior.phase != "observations") refuse()
            val receipt = LibraryPreparationQueries.receipt(prior)
            DescriptorBatchTransactions.fence(this,frame.action,receipt)
            val row = CompletedScanObservationQueries.next(this,receipt,prior.afterDocumentId) ?: refuse()
            if (row.metadata.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) refuse()
            val completed = discovery.validateCompletedInTransaction(this,meta,caller)
            val scope = (completed as? ActionDocumentDiscoveryResult.Found)?.value
                ?: refuse(LibraryPreparationResult.ProofSourceRefused(completed))
            validateSource(frame,receipt,row,scope)
            if (scope.entries.size !in 2..ActionDocumentDiscovery.MAX_ENTRIES ||
                scope.entries.map { it.receipt.rootId }.toSet().size != scope.entries.size ||
                scope.entries.any { it.observation.copy(generationId="") != scope.entries.first().observation.copy(generationId="") }) refuse()
            val pair = RootScopeRelationQueries.canonical(firstRoot,secondRoot) ?: refuse()
            val a = scope.entries.singleOrNull { it.receipt.rootId == pair.first } ?: refuse()
            val b = scope.entries.singleOrNull { it.receipt.rootId == pair.second } ?: refuse()
            val observed = RootScopeRelationTransactions.observe(this,pair.first,pair.second) ?: refuse()
            if (observed != a.root to b.root) refuse(LibraryPreparationResult.Changed)
            val retained = RootScopeRelationQueries.stored(this,pair.first,pair.second)
            val frameScope = ProofScope(frame,prior,receipt,row,observed,retained)
            val oldClaim = LibraryPreparationProofQueries.claim(this,prior.actionId,pair.first,pair.second)
            val oldFact = LibraryPreparationProofQueries.fact(this,prior.actionId,pair.first,pair.second)
            if (oldClaim?.attemptId == prior.attemptId) refuse(LibraryPreparationResult.VerificationInterrupted(prior))
            if (oldFact?.attemptId == prior.attemptId) {
                if (oldFact.firstAvailabilityRevision != observed.first.revision || oldFact.secondAvailabilityRevision != observed.second.revision) refuse()
                if (oldFact.proofRevision != null) {
                    val actual = RootScopeRelationTransactions.currentProof(this,pair.first,pair.second)?.proof
                    if (actual?.proofRevision != oldFact.proofRevision || actual.relation.name != oldFact.relation || actual.proofKind.name != oldFact.proofKind) refuse()
                }
                liveSource()
                return@assetTransaction ProofStart.Done(LibraryPreparationResult.ProofChecked(prior,oldFact))
            }
            LibraryPreparationProofQueries.capacity(this,prior.actionId,oldFact != null || oldClaim != null)
            val current = RootScopeRelationTransactions.currentProof(this,pair.first,pair.second)?.proof
            val before = LibraryPreparationQueries.totalChanges(this)
            if (current != null && current.proofKind == RootScopeProofKind.ProviderValidated && current.relation != RootScopeRelation.Unknown) {
                headroom(frame,before,2,allowance)
                val fact = proofFact(frameScope,current.relation,current.proofKind,current.proofRevision)
                checkpoint(this,"proof_validated"); liveSource()
                LibraryPreparationProofQueries.complete(this,fact)
                checkpoint(this,"proof_journal"); liveSource()
                val next = proofState(this,frameScope,2,before,allowance,::liveSource,null,fact)
                return@assetTransaction ProofStart.Done(LibraryPreparationResult.ProofChecked(next,fact))
            }
            if (retained?.proof?.proofRevision == Long.MAX_VALUE) refuse(LibraryPreparationResult.CapacityRefused)
            headroom(frame,before,6,allowance); sum(prior.preparationRevision,2)
            val claim = LibraryPreparationProofClaimRow(prior.actionId,pair.first,pair.second,prior.attemptId,UUID.randomUUID().toString())
            checkpoint(this,"claim_validated"); liveSource()
            LibraryPreparationProofQueries.reserve(this,claim)
            checkpoint(this,"claim"); liveSource()
            val next = proofState(this,frameScope,2,before,allowance,::liveSource,claim,null)
            ProofStart.Pending(frameScope.copy(frame=frame.copy(epoch=next.evidenceRevision),state=next),claim)
        }
        if (begin is ProofStart.Done) return@operation begin.result
        val permit = begin as ProofStart.Pending
        liveSource()
        val (relation,kind) = verifier.verifyObserved(permit.scope.observed)
        liveSource()
        if (relation != RootScopeRelation.Unknown && kind != RootScopeProofKind.ProviderValidated) refuse()
        val finishAllowance = budget.capture(null,ADDITIONAL_PEAK_BYTES)
        store.assetTransaction {
            liveSource(); owner(this)
            val saved = LibraryPreparationQueries.read(this,actionId)
            if (saved != permit.scope.state || frame(this,actionId) != permit.scope.frame ||
                LibraryPreparationProofQueries.pending(this,permit.scope.state) != permit.claim ||
                LibraryPreparationProofQueries.claim(this,permit.claim.actionId,permit.claim.firstRootId,permit.claim.secondRootId) != permit.claim) refuse(LibraryPreparationResult.Changed)
            proofSource(this,permit.scope)
            if (RootScopeRelationQueries.stored(this,permit.claim.firstRootId,permit.claim.secondRootId) != permit.scope.retained) refuse(LibraryPreparationResult.Changed)
            if (LibraryPreparationProofQueries.fact(this,permit.claim.actionId,permit.claim.firstRootId,permit.claim.secondRootId)?.attemptId == permit.claim.attemptId) refuse(LibraryPreparationResult.ConstraintRefused)
            val before = LibraryPreparationQueries.totalChanges(this)
            headroom(permit.scope.frame,before,if(relation == RootScopeRelation.Unknown) 3 else 4,finishAllowance)
            checkpoint(this,"proof_validated"); liveSource()
            var created = false
            val proofRevision = if (relation == RootScopeRelation.Unknown) null else {
                when (val result = RootScopeRelationTransactions.record(this,permit.claim.firstRootId,permit.claim.secondRootId,
                    relation,kind,permit.scope.retained?.proof?.proofRevision)) {
                    is RootScopeRelationResult.Recorded -> { created=true; result.proof.proofRevision }
                    is RootScopeRelationResult.AlreadyRecorded -> result.proof.proofRevision
                    else -> refuse(LibraryPreparationResult.ProofRefused(result))
                }
            }
            checkpoint(this,"proof"); liveSource()
            val fact = proofFact(permit.scope,relation,kind,proofRevision)
            LibraryPreparationProofQueries.complete(this,fact)
            checkpoint(this,"proof_journal"); liveSource()
            LibraryPreparationProofQueries.release(this,permit.claim)
            checkpoint(this,"claim_released"); liveSource()
            val next = proofState(this,permit.scope,if(created) 4 else 3,before,finishAllowance,::liveSource,null,fact)
            LibraryPreparationResult.ProofChecked(next,fact)
        }
    }

    private fun proofFact(scope: ProofScope, relation: RootScopeRelation, kind: RootScopeProofKind, revision: Long?) =
        LibraryPreparationProofRow(scope.state.actionId,scope.observed.first.rootId,scope.observed.second.rootId,scope.state.attemptId,
            relation.name,kind.name,scope.observed.first.revision,scope.observed.second.revision,revision)

    private suspend fun proofSource(db: PooledConnection, scope: ProofScope) {
        DescriptorBatchTransactions.fence(db,scope.frame.action,scope.receipt)
        if (CompletedScanObservationQueries.next(db,scope.receipt,scope.state.afterDocumentId) != scope.row ||
            RootScopeRelationTransactions.observe(db,scope.observed.first.rootId,scope.observed.second.rootId) != scope.observed) refuse(LibraryPreparationResult.Changed)
    }

    private suspend fun proofState(db: PooledConnection, scope: ProofScope, writes: Long, before: Long,
        allowance: ReconciliationGrowthAllowance, live: () -> Unit, claim: LibraryPreparationProofClaimRow?, fact: LibraryPreparationProofRow?): LibraryPreparationRow {
        val (epoch,changes) = headroom(scope.frame,before,writes,allowance)
        val next = scope.state.copy(evidenceRevision=epoch,preparationRevision=sum(scope.state.preparationRevision,1))
        LibraryPreparationQueries.write(db,next,false)
        checkpoint(db,if(claim == null) "proof_state" else "claim_state"); live()
        checkpoint(db,if(claim == null) "proof_commit" else "claim_commit"); live()
        owner(db)
        if (frame(db,uuid(next.actionId)) != scope.frame.copy(epoch=epoch) || LibraryPreparationQueries.totalChanges(db) != changes ||
            LibraryPreparationQueries.read(db,uuid(next.actionId)) != next) refuse(LibraryPreparationResult.ConstraintRefused)
        proofSource(db,scope)
        if (LibraryPreparationProofQueries.pending(db,next) != claim) refuse(LibraryPreparationResult.ConstraintRefused)
        if (claim != null && LibraryPreparationProofQueries.claim(db,next.actionId,claim.firstRootId,claim.secondRootId) != claim) refuse(LibraryPreparationResult.ConstraintRefused)
        if (fact != null) {
            if (LibraryPreparationProofQueries.fact(db,next.actionId,fact.firstRootId,fact.secondRootId) != fact) refuse(LibraryPreparationResult.ConstraintRefused)
            if (fact.proofRevision != null) {
                val actual = RootScopeRelationTransactions.currentProof(db,fact.firstRootId,fact.secondRootId)?.proof
                if (actual?.proofRevision != fact.proofRevision || actual.relation.name != fact.relation || actual.proofKind.name != fact.proofKind) refuse(LibraryPreparationResult.ConstraintRefused)
            }
        }
        if (!allowance.allowsGrowth()) refuse(LibraryPreparationResult.CapacityRefused)
        live(); return next
    }

    private fun validateSource(frame: Frame, receipt: ScanPublicationReceipt, row: CompletedScanObservation, scope: ActionDocumentCompetitors) {
        val entry = scope.entries.singleOrNull { it.receipt == receipt } ?: refuse(LibraryPreparationResult.Ineligible)
        validateEntry(frame,receipt,row,scope.stamp,scope.documentId,scope.evidenceRevision,entry)
    }

    private fun validateEntry(frame: Frame, receipt: ScanPublicationReceipt, row: CompletedScanObservation,
        stamp: ActionDiscoveryStamp, document: String, evidenceRevision: Long?, entry: ActionDocumentEntry) {
        if (stamp.ownerGeneration != generation || stamp.action != frame.action || stamp.nextScanSequence != frame.sequence ||
            evidenceRevision != frame.epoch || document != row.metadata.documentId) refuse(LibraryPreparationResult.Changed)
        if (entry.receipt != receipt) refuse()
        val m = row.metadata
        val exact = ScanObservationRow(receipt.generationId.toString(),m.documentId,m.parentDocumentId,m.mimeType,m.displayName,m.sizeBytes,m.lastModifiedMillis,m.flags)
        if (entry.observation.copy(referenceNameKey=null,referenceKeyVersion="") != exact) refuse(LibraryPreparationResult.Changed)
    }

    private fun headroom(frame: Frame, before: Long, writes: Long, allowance: ReconciliationGrowthAllowance): Pair<Long,Long> {
        val epoch = sum(frame.epoch,writes)
        if (epoch == Long.MAX_VALUE || !allowance.allowsGrowth()) refuse(LibraryPreparationResult.CapacityRefused)
        return epoch to sum(before,writes*2)
    }

    private class Run(val items: List<PreparedItem>, val identityWrites: Long)

    /**
     * Folders, carried files (baseline 33) and, with [inline], single-folder files prepared in full inside this
     * transaction (baseline 39), from [first] onward, up to [BATCH] items. The batch stops at the first file that needs
     * the five-step path, before anything is written for it.
     */
    private suspend fun batch(db: PooledConnection, meta: StoreMeta, caller: kotlin.coroutines.CoroutineContext, frame: Frame,
        prior: LibraryPreparationRow, receipt: ScanPublicationReceipt, first: CompletedScanObservation,
        allowance: ReconciliationGrowthAllowance, live: () -> Unit): Run {
        val carry = ScanTrace.time("prep.carryOpen") { PreparationCarry.open(db,frame.action) }
        // Without carry or inline preparation, a folder commits alone, exactly as before baseline 33.
        if (carry == null && !inline) return Run(if (first.metadata.mimeType == DocumentsContract.Document.MIME_TYPE_DIR)
            listOf(PreparedItem(receipt,first)) else emptyList(), 0)
        val items = mutableListOf<PreparedItem>()
        var identityWrites = 0L
        var row: CompletedScanObservation? = first
        // A batch also ends once its work has taken [BATCH_NANOS]: the write lock it holds is what a user's own edit
        // waits behind during a scan (INV-173). 128 inline files took 1.45 s on the Odin; the first file always goes in.
        val started = clock()
        while (row != null && items.size < BATCH && (items.isEmpty() || clock() - started < BATCH_NANOS)) {
            live()
            val current: CompletedScanObservation = row
            if (current.metadata.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) items += PreparedItem(receipt,current)
            else {
                val game = carry?.let { ScanTrace.time("prep.carryCheck") { it.carried(db,receipt,current,identities) } }
                val item = if (game != null) PreparedItem(receipt,current,carried=game)
                    else if (inline) ScanTrace.time("prep.inline") { inlineItem(db,meta,caller,frame.action,prior,receipt,current,allowance,live) }
                    else null
                if (item == null) break
                if (item.binding?.created == true) identityWrites += 2
                items += item
            }
            row = CompletedScanObservationQueries.next(db,receipt,current.metadata.documentId)
        }
        return Run(items,identityWrites)
    }

    /**
     * One file prepared as the five-step path prepares it, inside this transaction: its own discovery, the frame re-read
     * after the batch's earlier writes, source validation, the unchanged owner decision, and binding. Null (nothing
     * written) when the file needs a proof, belongs to another folder, or its source is refused.
     */
    private suspend fun inlineItem(db: PooledConnection, meta: StoreMeta, caller: kotlin.coroutines.CoroutineContext,
        action: ScanActionSnapshot, prior: LibraryPreparationRow, receipt: ScanPublicationReceipt, row: CompletedScanObservation,
        allowance: ReconciliationGrowthAllowance, live: () -> Unit): PreparedItem? {
        val discovery = ActionDocumentDiscovery.sourceObservationsOf(store,generation)
        try {
            val found = discovery.completeInTransaction(db,meta,caller,action,receipt,row.metadata.documentId)
            val usable = found is ActionDocumentDiscoveryResult.Found || (found in setOf(ActionDocumentDiscoveryResult.CapacityRefused,
                ActionDocumentDiscoveryResult.IncompleteScope) && discovery.retainsPreparationEvidence())
            if (!usable) return null
            val now = frame(db,action.actionId)
            val decision = when (val evidence = discovery.validatePreparationInTransaction(db,meta,caller)) {
                is SourcePreparationEvidence.Refused -> return null
                is SourcePreparationEvidence.Complete -> {
                    validateSource(now,receipt,row,evidence.scope)
                    LibraryPreparationDecision.evaluate(db,prior,evidence.scope,live)
                }
                is SourcePreparationEvidence.IncompleteScope -> {
                    validateEntry(now,receipt,row,evidence.stamp,evidence.documentId,evidence.evidenceRevision,evidence.candidate)
                    LibraryPreparationDecision.Unresolved(LibraryPreparationUnresolvedReason.OwnershipUnresolved)
                }
                is SourcePreparationEvidence.MatchLimit -> {
                    validateEntry(now,receipt,row,evidence.stamp,evidence.documentId,evidence.evidenceRevision,evidence.candidate)
                    LibraryPreparationDecision.Unresolved(LibraryPreparationUnresolvedReason.MatchLimitReached)
                }
            }
            return when (decision) {
                is LibraryPreparationDecision.Proof -> null
                is LibraryPreparationDecision.Owner -> if (decision.receipt != receipt) null else {
                    val bound = identities.bindInTransaction(db,meta,caller,discovery,ownership,allowance,
                        beforeBinding = { evidence, _ ->
                            validateSource(now,receipt,row,evidence.discovery)
                            if (!allowance.allowsGrowth()) refuse(LibraryPreparationResult.CapacityRefused)
                            live()
                        }, nestedCheckpoint = { point -> checkpoint(db,"identity_$point"); live() })
                    checkpoint(db,"inline"); live()
                    PreparedItem(receipt,row,bound)
                }
                is LibraryPreparationDecision.Unresolved -> PreparedItem(receipt,row,unresolved=decision.reason)
            }
        } finally { discovery.close() }
    }

    /**
     * One checked commit for a batch: the same frame, change-count and exact read-back checks as a single item. [before]
     * was read before the batch's first write, so identity writes made while it was built are counted.
     */
    private suspend fun commitBatch(db: PooledConnection, frame: Frame, prior: LibraryPreparationRow, receipt: ScanPublicationReceipt,
        run: Run, before: Long, allowance: ReconciliationGrowthAllowance, live: () -> Unit): LibraryPreparationResult {
        val items = run.items
        val carried = items.count { it.carried != null }.toLong()
        val bound = items.count { it.binding != null }.toLong()
        val unresolved = items.count { it.unresolved != null }.toLong()
        val proposed = prior.copy(afterDocumentId=items.last().row.metadata.documentId,
            observationCount=sum(prior.observationCount,items.size.toLong()),boundCount=sum(prior.boundCount,carried+bound),
            unresolvedCount=sum(prior.unresolvedCount,unresolved),
            directoryCount=sum(prior.directoryCount,items.size-carried-bound-unresolved),preparationRevision=sum(prior.preparationRevision,1))
        val (epoch,priorChanges) = headroom(frame,before,1L+items.size+run.identityWrites,allowance)
        // Each new identity also owns one immutable arrival row; it does not tick the projection clock.
        val expectedChanges = sum(priorChanges, items.count { it.binding?.created == true }.toLong())
        val next = proposed.copy(evidenceRevision=epoch)
        checkpoint(db,"validated"); live()
        for (item in items) {
            val document = item.row.metadata.documentId
            val game = item.carried
            when {
                game != null -> { LibraryPreparationQueries.carried(db,next,receipt,document,game); checkpoint(db,"carried") }
                item.binding != null -> LibraryPreparationQueries.bound(db,next,receipt,document,item.binding)
                item.unresolved != null -> LibraryPreparationQueries.unresolved(db,next,receipt,document,item.unresolved)
                else -> LibraryPreparationQueries.directory(db,next,receipt,document)
            }
            checkpoint(db,"item"); live()
        }
        LibraryPreparationQueries.write(db,next,false)
        checkpoint(db,"state"); live()
        checkpoint(db,"commit"); live()
        owner(db)
        if (frame(db,uuid(next.actionId)) != frame.copy(epoch=epoch) || LibraryPreparationQueries.totalChanges(db) != expectedChanges ||
            LibraryPreparationQueries.read(db,uuid(next.actionId)) != next) refuse(LibraryPreparationResult.ConstraintRefused)
        DescriptorBatchTransactions.fence(db,frame.action,receipt)
        var after = prior.afterDocumentId
        for (item in items) {
            val document = item.row.metadata.documentId
            val game = item.carried
            if (CompletedScanObservationQueries.next(db,receipt,after) != item.row) refuse(LibraryPreparationResult.Changed)
            if (game != null) LibraryPreparationQueries.exactCarried(db,next,receipt,document,game)
            else LibraryPreparationQueries.exactItem(db,next,receipt,document,item.binding,item.unresolved)
            after = document
        }
        if (!allowance.allowsGrowth()) refuse(LibraryPreparationResult.CapacityRefused)
        live()
        return LibraryPreparationResult.Found(next)
    }

    /** The initial change count precedes all nested writes, so a new identity cannot escape the outer frame. */
    private suspend fun commit(db: PooledConnection, frame: Frame, proposed: LibraryPreparationRow, insert: Boolean,
        allowance: ReconciliationGrowthAllowance, live: () -> Unit, item: PreparedItem? = null,
        afterDocument: String? = null, initialChanges: Long? = null): LibraryPreparationResult {
        check((item?.binding != null) == (initialChanges != null))
        val writes = 1L + (if(item == null) 0 else 1) + (if(item?.binding?.created == true) 2 else 0)
        val before = initialChanges ?: LibraryPreparationQueries.totalChanges(db)
        val (epoch,priorChanges) = headroom(frame,before,writes,allowance)
        val expectedChanges = sum(priorChanges, if (item?.binding?.created == true) 1 else 0)
        val next = proposed.copy(evidenceRevision=epoch)
        checkpoint(db,"validated"); live()
        if (item != null) {
            if (item.unresolved != null) LibraryPreparationQueries.unresolved(db,next,item.receipt,item.row.metadata.documentId,item.unresolved)
            else if (item.binding == null) LibraryPreparationQueries.directory(db,next,item.receipt,item.row.metadata.documentId)
            else LibraryPreparationQueries.bound(db,next,item.receipt,item.row.metadata.documentId,item.binding)
            checkpoint(db,"item"); live()
        }
        LibraryPreparationQueries.write(db,next,insert)
        checkpoint(db,"state"); live()
        checkpoint(db,"commit"); live()
        owner(db)
        val finalFrame = frame(db,uuid(next.actionId))
        if (finalFrame != frame.copy(epoch=epoch) || LibraryPreparationQueries.totalChanges(db) != expectedChanges ||
            LibraryPreparationQueries.read(db,uuid(next.actionId)) != next) refuse(LibraryPreparationResult.ConstraintRefused)
        if (item != null) {
            DescriptorBatchTransactions.fence(db,frame.action,item.receipt)
            if (CompletedScanObservationQueries.next(db,item.receipt,afterDocument) != item.row) refuse(LibraryPreparationResult.Changed)
            LibraryPreparationQueries.exactItem(db,next,item.receipt,item.row.metadata.documentId,item.binding,item.unresolved)
        }
        if (!allowance.allowsGrowth()) refuse(LibraryPreparationResult.CapacityRefused)
        live()
        return LibraryPreparationResult.Found(next)
    }

    private suspend fun frame(db: PooledConnection, id: UUID): Frame {
        val action = DescriptorBatchTransactions.action(db,id)
        if (action.phase !in setOf("ready","partial")) refuse()
        if (RootRegistryEpoch.current(db) != action.registryRevision) refuse(LibraryPreparationResult.Changed)
        return Frame(action,ScanAdmissionSequence.observe(db),ProjectionEvidenceEpoch.current(db) ?: refuse())
    }
    private fun current(state: LibraryPreparationRow, frame: Frame) {
        if (state.ownerGeneration != generation.toString()) refuse(LibraryPreparationResult.StoreChanged)
        if (state.actionId != frame.action.actionId.toString() || state.registryRevision != frame.action.registryRevision ||
            state.actionRevision != frame.action.revision || state.nextScanSequence != frame.sequence || state.evidenceRevision != frame.epoch) {
            refuse(LibraryPreparationResult.Changed)
        }
    }
    private suspend fun owner(db: PooledConnection) {
        val current = db.usePrepared("SELECT id,CASE WHEN typeof(generation)='text' AND length(CAST(generation AS BLOB))=36 THEN generation ELSE NULL END FROM store_meta ORDER BY id LIMIT 2") {
            it.step() && it.getLong(0) == 1L && !it.isNull(1) && it.getText(1) == generation.toString() && !it.step()
        }
        if (!current) refuse(LibraryPreparationResult.StoreChanged)
    }
    private suspend fun operation(block: suspend (() -> Unit) -> LibraryPreparationResult): LibraryPreparationResult {
        if (closed.get()) return LibraryPreparationResult.Closed
        if (!active.compareAndSet(false,true)) return LibraryPreparationResult.Busy
        val caller = currentCoroutineContext()
        val attempt = Job(caller[Job])
        job.set(attempt)
        if (closed.get()) attempt.cancel()
        try {
            val live = { caller.ensureActive(); attempt.ensureActive(); if (closed.get()) throw CancellationException("Preparation closed") }
            live()
            return withContext(attempt) { block(live) }
        } catch (failure: LibraryPreparationRejected) { return failure.result }
        catch (failure: LocalLibraryIdentityRejected) { return LibraryPreparationResult.IdentityRefused(failure.result) }
        catch (_: RootScopeValueRejected) { return LibraryPreparationResult.ConstraintRefused }
        catch (_: CompletedObservationRejected) { return LibraryPreparationResult.Ineligible }
        catch (_: DescriptorBatchRejected) { return LibraryPreparationResult.Changed }
        catch (_: ScanSequenceRejected) { return LibraryPreparationResult.Ineligible }
        catch (_: CancellationException) { return LibraryPreparationResult.Cancelled }
        catch (_: android.database.SQLException) { return LibraryPreparationResult.ConstraintRefused }
        catch (_: java.io.IOException) { return LibraryPreparationResult.Unavailable }
        finally { attempt.cancel(); job.compareAndSet(attempt,null); active.set(false) }
    }
    companion object {
        /** Items per batched commit (baseline 33). */
        internal const val BATCH = 128
        internal const val ADDITIONAL_PEAK_BYTES = 3L * (2L*1024*1024 + 4L*64*1024) + BATCH * GameLibraryArrivals.ESTIMATED_BYTES
        /** Work per batched commit before it ends early (INV-173, IMPLEMENTATION-BASELINE-49). */
        internal const val BATCH_NANOS = 200_000_000L
        suspend fun forStore(store: DurableStore) = LibraryPreparationProgress(store,store.snapshot().generation,ReconciliationGrowthBudget.forStore(store),{ _, _ -> })
        /** The scan's own preparation: single-folder files prepared inside each batch (baseline 39). */
        suspend fun forScan(store: DurableStore) = LibraryPreparationProgress(store,store.snapshot().generation,ReconciliationGrowthBudget.forStore(store),{ _, _ -> },inline = true)
        internal suspend fun forTesting(store: DurableStore, budget: ReconciliationGrowthBudget = ReconciliationGrowthBudget.forStore(store),
            inline: Boolean = false, clock: () -> Long = System::nanoTime,
            checkpoint: suspend (PooledConnection,String) -> Unit = { _, _ -> }) =
            LibraryPreparationProgress(store,store.snapshot().generation,budget,checkpoint,inline,clock)
    }
}
