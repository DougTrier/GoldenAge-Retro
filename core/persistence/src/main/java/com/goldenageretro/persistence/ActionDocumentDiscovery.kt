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
import com.goldenageretro.persistence.ScanActionTransactions.row
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Observed snapshot only; the eventual writer must revalidate this stamp and its source/proof facts. */
internal data class ActionDiscoveryStamp(val ownerGeneration: UUID, val action: ScanActionSnapshot, val nextScanSequence: Long)
internal data class ActionDocumentEntry(val receipt: ScanPublicationReceipt, val root: RootScopeObservation, val observation: ScanObservationRow)
internal data class ActionDocumentCompetitors(val stamp: ActionDiscoveryStamp, val candidateReceipt: ScanPublicationReceipt,
    val documentId: String, val entries: List<ActionDocumentEntry>, val evidenceRevision: Long? = null)
internal sealed interface ActionDocumentDiscoveryResult {
    data class More(val token: UUID) : ActionDocumentDiscoveryResult
    data class Found(val value: ActionDocumentCompetitors) : ActionDocumentDiscoveryResult
    data object Changed : ActionDocumentDiscoveryResult
    data object Missing : ActionDocumentDiscoveryResult
    data object Ineligible : ActionDocumentDiscoveryResult
    data object RegistryChanged : ActionDocumentDiscoveryResult
    data object StoreChanged : ActionDocumentDiscoveryResult
    data object IncompleteScope : ActionDocumentDiscoveryResult
    data object CapacityRefused : ActionDocumentDiscoveryResult
    data object Busy : ActionDocumentDiscoveryResult
    data object Closed : ActionDocumentDiscoveryResult
    data object Cancelled : ActionDocumentDiscoveryResult
}

/** One foreground read-only attempt; opaque tokens cannot supply or skip an unchecked root cursor. */
internal class ActionDocumentDiscovery private constructor(
    private val store: DurableStore,
    private val ownerGeneration: UUID,
    private val beforePage: suspend () -> Unit,
    private val rootCheckpoint: (String) -> Unit,
    private val sourceMode: Boolean = false,
) {
    private data class Request(val action: ScanActionSnapshot, val receipt: ScanPublicationReceipt, val documentId: String)
    private data class Progress(val request: Request, val stamp: ActionDiscoveryStamp, val candidate: ActionDocumentEntry,
        val afterRoot: String?, val entries: List<ActionDocumentEntry>, val token: UUID, val evidenceRevision: Long?)
    private data class MatchLimit(val stamp: ActionDiscoveryStamp, val candidate: ActionDocumentEntry,
        val documentId: String, val entries: List<ActionDocumentEntry>, val evidenceRevision: Long)
    private data class Incomplete(val stamp: ActionDiscoveryStamp, val candidate: ActionDocumentEntry,
        val documentId: String, val root: ScanActionScopeQueries.Entry, val evidenceRevision: Long)
    private data class Page(val result: ActionDocumentDiscoveryResult, val progress: Progress? = null,
        val limit: MatchLimit? = null, val incomplete: Incomplete? = null)
    private class Refused(val result: ActionDocumentDiscoveryResult) : RuntimeException()
    private val started = AtomicBoolean(false)
    private val active = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val progress = AtomicReference<Progress?>(null)
    private val completed = AtomicReference<ActionDocumentCompetitors?>(null)
    private val limited = AtomicReference<MatchLimit?>(null)
    private val incomplete = AtomicReference<Incomplete?>(null)

    suspend fun begin(action: ScanActionSnapshot, receipt: ScanPublicationReceipt, documentId: String): ActionDocumentDiscoveryResult =
        read(Request(action, receipt, documentId), null)
    suspend fun next(token: UUID): ActionDocumentDiscoveryResult = read(null, token)
    fun close() { closed.set(true); progress.set(null); completed.set(null); limited.set(null); incomplete.set(null) }

    /** Lifetime only: one-shot completion cannot be replaced; this never validates a database epoch. */
    internal fun retainsSourceCompletion(): Boolean = sourceMode && completed.get() != null
    internal fun retainsSourcePreparationEvidence(): Boolean = sourceMode && (completed.get() != null || limited.get() != null || incomplete.get() != null)

    /** Only privately observed match-limit or incomplete-peer branches can retain non-ownership witnesses. */
    internal suspend fun validateSourcePreparationInTransaction(db: PooledConnection, meta: StoreMeta,
        caller: CoroutineContext): SourcePreparationEvidence {
        if (!sourceMode) return SourcePreparationEvidence.Refused(ActionDocumentDiscoveryResult.Ineligible)
        if (completed.get() != null) return when(val result=validateCompletion(db,meta,caller,true)) {
            is ActionDocumentDiscoveryResult.Found -> SourcePreparationEvidence.Complete(result.value)
            else -> SourcePreparationEvidence.Refused(result)
        }
        if (!active.compareAndSet(false,true)) return SourcePreparationEvidence.Refused(ActionDocumentDiscoveryResult.Busy)
        try {
            incomplete.get()?.let { return validateIncomplete(db,meta,caller,it) }
            val retained=limited.get() ?: return SourcePreparationEvidence.Refused(ActionDocumentDiscoveryResult.Closed)
            fun live() {
                caller.ensureActive()
                if(limited.get() !== retained) throw CancellationException("Source match-limit witness closed")
            }
            live()
            if(meta.generation != ownerGeneration.toString()) refuse(ActionDocumentDiscoveryResult.StoreChanged)
            if(stamp(db,retained.stamp.action) != retained.stamp || sourceEpoch(db) != retained.evidenceRevision) refuse(ActionDocumentDiscoveryResult.Changed)
            if(retained.entries.size != MAX_ENTRIES+1 || retained.entries.map { it.receipt.rootId }.toSet().size != MAX_ENTRIES+1) refuse(ActionDocumentDiscoveryResult.Ineligible)
            for(expected in listOf(retained.candidate)+retained.entries) {
                live(); rootCheckpoint(expected.receipt.rootId); live()
                DescriptorBatchTransactions.fence(db,retained.stamp.action,expected.receipt)
                val currentRoot=root(db,expected.receipt)
                if(currentRoot != expected.root || entry(db,meta,expected.receipt,currentRoot,retained.documentId) != expected ||
                    currentRoot.descriptor.androidProfile != retained.candidate.root.descriptor.androidProfile ||
                    currentRoot.descriptor.providerAuthority != retained.candidate.root.descriptor.providerAuthority) refuse(ActionDocumentDiscoveryResult.Changed)
            }
            live()
            if(stamp(db,retained.stamp.action) != retained.stamp || sourceEpoch(db) != retained.evidenceRevision) refuse(ActionDocumentDiscoveryResult.Changed)
            return SourcePreparationEvidence.MatchLimit(retained.stamp,retained.candidate,retained.documentId,retained.evidenceRevision)
        } catch(_: CancellationException) { close(); return SourcePreparationEvidence.Refused(ActionDocumentDiscoveryResult.Cancelled) }
        catch(failure: Refused) { close(); return SourcePreparationEvidence.Refused(failure.result) }
        catch(_: CompletedObservationRejected) { close(); return SourcePreparationEvidence.Refused(ActionDocumentDiscoveryResult.Ineligible) }
        catch(_: ScanSequenceRejected) { close(); return SourcePreparationEvidence.Refused(ActionDocumentDiscoveryResult.Ineligible) }
        catch(failure: DescriptorBatchRejected) { close(); return SourcePreparationEvidence.Refused(batchRefusal(failure)) }
        finally { active.set(false) }
    }

    /** An actual incomplete peer is only a non-ownership witness, never negative coverage. */
    private suspend fun validateIncomplete(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext,
        retained: Incomplete): SourcePreparationEvidence {
        fun live() {
            caller.ensureActive()
            if(incomplete.get() !== retained) throw CancellationException("Incomplete scope witness closed")
        }
        live()
        if(meta.generation != ownerGeneration.toString()) refuse(ActionDocumentDiscoveryResult.StoreChanged)
        if(stamp(db,retained.stamp.action) != retained.stamp || sourceEpoch(db) != retained.evidenceRevision) refuse(ActionDocumentDiscoveryResult.Changed)
        rootCheckpoint(retained.root.rootId); live()
        val peer = ScanActionScopeQueries.exact(db,retained.stamp.action,retained.root.rootId)
        if(peer != retained.root || peer.receipt != null || peer.separateFrom(retained.candidate.root.descriptor)) refuse(ActionDocumentDiscoveryResult.Changed)
        val receipt = retained.candidate.receipt
        DescriptorBatchTransactions.fence(db,retained.stamp.action,receipt)
        val currentRoot = root(db,receipt)
        if(currentRoot != retained.candidate.root || entry(db,meta,receipt,currentRoot,retained.documentId) != retained.candidate) refuse(ActionDocumentDiscoveryResult.Changed)
        live()
        if(stamp(db,retained.stamp.action) != retained.stamp || sourceEpoch(db) != retained.evidenceRevision) refuse(ActionDocumentDiscoveryResult.Changed)
        return SourcePreparationEvidence.IncompleteScope(retained.stamp,retained.candidate,retained.documentId,retained.evidenceRevision)
    }

    /** Rechecks privately retained coverage on the eventual writer; returned data alone grants no authority. */
    internal suspend fun validateCompletedInTransaction(
        db: PooledConnection,
        meta: StoreMeta,
        caller: CoroutineContext,
    ): ActionDocumentDiscoveryResult = validateCompletion(db,meta,caller,false)

    internal suspend fun validateSourceCompletedInTransaction(db: PooledConnection, meta: StoreMeta,
        caller: CoroutineContext): ActionDocumentDiscoveryResult = validateCompletion(db,meta,caller,true)

    private suspend fun validateCompletion(
        db: PooledConnection, meta: StoreMeta, caller: CoroutineContext, expectedSourceMode: Boolean,
    ): ActionDocumentDiscoveryResult {
        if (sourceMode != expectedSourceMode) return ActionDocumentDiscoveryResult.Ineligible
        if (!active.compareAndSet(false, true)) return ActionDocumentDiscoveryResult.Busy
        try {
            caller.ensureActive()
            val retained = completed.get() ?: return ActionDocumentDiscoveryResult.Closed
            fun checkCompletion() {
                caller.ensureActive()
                if (completed.get() !== retained) throw CancellationException("Discovery completion closed")
            }
            checkCompletion()
            if (meta.generation != ownerGeneration.toString()) refuse(ActionDocumentDiscoveryResult.StoreChanged)
            if (stamp(db, retained.stamp.action) != retained.stamp) refuse(ActionDocumentDiscoveryResult.Changed)
            if (sourceEpoch(db) != retained.evidenceRevision) refuse(ActionDocumentDiscoveryResult.Changed)
            for (expected in retained.entries) {
                checkCompletion()
                rootCheckpoint(expected.receipt.rootId)
                checkCompletion()
                DescriptorBatchTransactions.fence(db, retained.stamp.action, expected.receipt)
                val currentRoot = root(db, expected.receipt)
                if (currentRoot != expected.root || entry(db, meta, expected.receipt, currentRoot, retained.documentId) != expected) {
                    refuse(ActionDocumentDiscoveryResult.Changed)
                }
            }
            checkCompletion()
            return ActionDocumentDiscoveryResult.Found(retained.copy(entries = retained.entries.toList()))
        } catch (_: CancellationException) {
            close(); return ActionDocumentDiscoveryResult.Cancelled
        } catch (failure: Refused) {
            close(); return failure.result
        } catch (_: CompletedObservationRejected) {
            close(); return ActionDocumentDiscoveryResult.Ineligible
        } catch (_: ScanSequenceRejected) {
            close(); return ActionDocumentDiscoveryResult.Ineligible
        } catch (failure: DescriptorBatchRejected) {
            close(); return batchRefusal(failure)
        } finally { active.set(false) }
    }

    private suspend fun read(request: Request?, token: UUID?): ActionDocumentDiscoveryResult {
        if (closed.get()) return ActionDocumentDiscoveryResult.Closed
        if (!active.compareAndSet(false, true)) return ActionDocumentDiscoveryResult.Busy
        try {
            val prior = if (request == null) progress.get() ?: return ActionDocumentDiscoveryResult.Closed else null
            if (request != null && !started.compareAndSet(false, true)) return ActionDocumentDiscoveryResult.Closed
            if (prior != null && prior.token != token) return ActionDocumentDiscoveryResult.Changed
            val caller = currentCoroutineContext()
            checkLive(caller)
            beforePage()
            checkLive(caller)
            val page = store.assetTransaction { meta ->
                if (meta.generation != ownerGeneration.toString()) refuse(ActionDocumentDiscoveryResult.StoreChanged)
                val current = if (prior == null) initial(this, meta, checkNotNull(request)) else {
                    val stamp = stamp(this, prior.request.action)
                    if (stamp != prior.stamp) refuse(ActionDocumentDiscoveryResult.Changed)
                    if (sourceEpoch(this) != prior.evidenceRevision) refuse(ActionDocumentDiscoveryResult.Changed)
                    prior
                }
                page(this, meta, current, caller)
            }
            checkLive(caller)
            if (page.progress == null) {
                val found = page.result as? ActionDocumentDiscoveryResult.Found
                completed.set(found?.value?.let { it.copy(entries = it.entries.toList()) })
                limited.set(page.limit)
                incomplete.set(page.incomplete)
                if (!closed.compareAndSet(false, true)) {
                    completed.set(null); limited.set(null); incomplete.set(null)
                    return ActionDocumentDiscoveryResult.Cancelled
                }
                progress.set(null)
            } else {
                progress.set(page.progress)
                // A concurrent close must never resurrect a saved continuation.
                checkLive(caller)
            }
            return page.result
        } catch (_: CancellationException) {
            close(); return ActionDocumentDiscoveryResult.Cancelled
        } catch (failure: Refused) {
            close(); return failure.result
        } catch (_: CompletedObservationRejected) {
            close(); return ActionDocumentDiscoveryResult.Ineligible
        } catch (_: ScanSequenceRejected) {
            close(); return ActionDocumentDiscoveryResult.Ineligible
        } catch (failure: DescriptorBatchRejected) {
            close()
            return batchRefusal(failure)
        } finally { active.set(false) }
    }

    /**
     * The whole discovery inside the caller's writer (IMPLEMENTATION-BASELINE-39): the same [initial] and [page] steps as
     * [begin] and [next], paged to completion, retaining exactly what [read] retains. One-shot, like [begin].
     */
    internal suspend fun completeInTransaction(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext,
        action: ScanActionSnapshot, receipt: ScanPublicationReceipt, documentId: String): ActionDocumentDiscoveryResult {
        if (closed.get()) return ActionDocumentDiscoveryResult.Closed
        if (!active.compareAndSet(false, true)) return ActionDocumentDiscoveryResult.Busy
        try {
            if (!started.compareAndSet(false, true)) return ActionDocumentDiscoveryResult.Closed
            checkLive(caller)
            if (meta.generation != ownerGeneration.toString()) refuse(ActionDocumentDiscoveryResult.StoreChanged)
            var current = initial(db, meta, Request(action, receipt, documentId))
            while (true) {
                checkLive(caller)
                val page = page(db, meta, current, caller)
                val next = page.progress
                if (next == null) {
                    val found = page.result as? ActionDocumentDiscoveryResult.Found
                    completed.set(found?.value?.let { it.copy(entries = it.entries.toList()) })
                    limited.set(page.limit)
                    incomplete.set(page.incomplete)
                    closed.set(true)
                    return page.result
                }
                current = next
            }
        } catch (_: CancellationException) {
            close(); return ActionDocumentDiscoveryResult.Cancelled
        } catch (failure: Refused) {
            close(); return failure.result
        } catch (_: CompletedObservationRejected) {
            close(); return ActionDocumentDiscoveryResult.Ineligible
        } catch (_: ScanSequenceRejected) {
            close(); return ActionDocumentDiscoveryResult.Ineligible
        } catch (failure: DescriptorBatchRejected) {
            close(); return batchRefusal(failure)
        } finally { active.set(false) }
    }

    private suspend fun initial(db: PooledConnection, meta: StoreMeta, request: Request): Progress {
        val budget = DescriptorClosurePlans.StringBudget()
        if (!budget.text(request.documentId) || !budget.text(request.receipt.rootId, 256)) refuse(ActionDocumentDiscoveryResult.Ineligible)
        val stamp = stamp(db, request.action)
        DescriptorBatchTransactions.fence(db, request.action, request.receipt)
        val root = root(db, request.receipt)
        val candidate = entry(db, meta, request.receipt, root, request.documentId)
        return Progress(request, stamp, candidate, null, emptyList(), UUID.randomUUID(),sourceEpoch(db))
    }

    private suspend fun sourceEpoch(db: PooledConnection): Long? = if (!sourceMode) null
        else ProjectionEvidenceEpoch.current(db) ?: refuse(ActionDocumentDiscoveryResult.Ineligible)

    private suspend fun stamp(db: PooledConnection, expected: ScanActionSnapshot): ActionDiscoveryStamp {
        val action = (db.row(expected.actionId) ?: refuse(ActionDocumentDiscoveryResult.Missing)).snapshot()
            ?: refuse(ActionDocumentDiscoveryResult.Ineligible)
        if (action != expected) refuse(ActionDocumentDiscoveryResult.Changed)
        if (action.phase !in setOf("ready","partial")) refuse(ActionDocumentDiscoveryResult.Ineligible)
        val epoch = RootRegistryEpoch.current(db) ?: refuse(ActionDocumentDiscoveryResult.Ineligible)
        if (epoch != action.registryRevision) refuse(ActionDocumentDiscoveryResult.RegistryChanged)
        return ActionDiscoveryStamp(ownerGeneration, action, ScanAdmissionSequence.observe(db))
    }

    private suspend fun page(db: PooledConnection, meta: StoreMeta, prior: Progress, caller: CoroutineContext): Page {
        val members = ScanActionScopeQueries.capturedPage(db,prior.request.action,prior.afterRoot,PAGE_SIZE+1)
        val matches = prior.entries.toMutableList()
        for (captured in members.take(PAGE_SIZE)) {
            checkLive(caller)
            rootCheckpoint(captured.rootId)
            checkLive(caller)
            val member = ScanActionScopeQueries.qualify(db,prior.request.action,captured)
            val receipt = member.receipt
            if(receipt == null) {
                if(member.separateFrom(prior.candidate.root.descriptor)) continue
                if(!sourceMode) return Page(ActionDocumentDiscoveryResult.IncompleteScope)
                return Page(ActionDocumentDiscoveryResult.IncompleteScope,incomplete=Incomplete(prior.stamp,prior.candidate,
                    prior.request.documentId,member,requireNotNull(prior.evidenceRevision)))
            }
            val root = RootScopeObservation(member.rootId,member.member.availabilityRevision,member.descriptor)
            val candidateDomain = prior.candidate.root.descriptor
            if (root.descriptor.androidProfile != candidateDomain.androidProfile || root.descriptor.providerAuthority != candidateDomain.providerAuthority) continue
            val present = db.usePrepared("SELECT 1 FROM scan_observation WHERE generationId=? AND documentId=?") {
                it.bindText(1, receipt.generationId.toString()); it.bindText(2, prior.request.documentId); it.step()
            }
            if (!present) {
                // Absence is valid only when neither source nor journal claims this exact document.
                val orphan = db.usePrepared("SELECT 1 FROM scan_descriptor_observation WHERE generationId=? AND documentId=?") {
                    it.bindText(1, receipt.generationId.toString()); it.bindText(2, prior.request.documentId); it.step()
                }
                if (orphan) refuse(ActionDocumentDiscoveryResult.Changed)
                continue
            }
            val found = entry(db, meta, receipt, root, prior.request.documentId)
            if (matches.size == MAX_ENTRIES) {
                if(!sourceMode) refuse(ActionDocumentDiscoveryResult.CapacityRefused)
                checkLive(caller)
                val bounded=matches+found
                if(bounded.map { it.receipt.rootId }.toSet().size != MAX_ENTRIES+1) refuse(ActionDocumentDiscoveryResult.Ineligible)
                return Page(ActionDocumentDiscoveryResult.CapacityRefused,limit=MatchLimit(prior.stamp,prior.candidate,
                    prior.request.documentId,bounded,requireNotNull(prior.evidenceRevision)))
            }
            matches += found
        }
        checkLive(caller)
        if (members.size > PAGE_SIZE) {
            val next = prior.copy(afterRoot = members[PAGE_SIZE - 1].rootId, entries = matches.toList(), token = UUID.randomUUID())
            return Page(ActionDocumentDiscoveryResult.More(next.token), next)
        }
        if (matches.singleOrNull { it.receipt == prior.request.receipt } != prior.candidate) refuse(ActionDocumentDiscoveryResult.Changed)
        return Page(ActionDocumentDiscoveryResult.Found(ActionDocumentCompetitors(prior.stamp, prior.request.receipt,
            prior.request.documentId, matches.toList(),prior.evidenceRevision)))
    }

    private suspend fun root(db: PooledConnection, receipt: ScanPublicationReceipt): RootScopeObservation =
        if (sourceMode) CompletedScanObservationQueries.root(db,receipt) else db.usePrepared(
        "SELECT androidProfile,providerAuthority,treeDocumentId FROM library_root WHERE rootId=?",
    ) {
        it.bindText(1, receipt.rootId)
        if (!it.step() || (0..2).any(it::isNull)) refuse(ActionDocumentDiscoveryResult.Ineligible)
        val profile = it.getText(0); val authority = it.getText(1); val tree = it.getText(2)
        val budget = DescriptorClosurePlans.StringBudget()
        if (!budget.text(profile, 256) || !budget.text(authority, 256) || !budget.text(tree)) refuse(ActionDocumentDiscoveryResult.Ineligible)
        RootScopeObservation(receipt.rootId, receipt.rootAvailabilityRevision, RootScopeDescriptor(profile, authority, tree))
    }

    private suspend fun entry(db: PooledConnection, meta: StoreMeta, receipt: ScanPublicationReceipt, root: RootScopeObservation, id: String): ActionDocumentEntry {
        if (sourceMode) {
            val row = CompletedScanObservationQueries.current(db,receipt,id)?.metadata ?: refuse(ActionDocumentDiscoveryResult.Changed)
            return ActionDocumentEntry(receipt,root,ScanObservationRow(receipt.generationId.toString(),row.documentId,
                row.parentDocumentId,row.mimeType,row.displayName,row.sizeBytes,row.lastModifiedMillis,row.flags))
        }
        val result = DescriptorObservationNominationTransactions.current(db, meta, ownerGeneration,
            DescriptorObservationNominationRequest(receipt, null, id))
        val row = (result as? DescriptorObservationNominationResult.Current)?.observation ?: refuse(ActionDocumentDiscoveryResult.Changed)
        val budget = DescriptorClosurePlans.StringBudget()
        if (!budget.optional(row.parentDocumentId) || !budget.optional(row.mimeType, 256) || !budget.optional(row.displayName, 255) ||
            row.lastModifiedMillis?.let { it < 0 } == true || row.flags?.let { it < 0 } == true ||
            DescriptorEligibility.check(DescriptorEligibilityInput(receipt, null, row)) !is DescriptorEligibilityResult.Eligible) {
            refuse(ActionDocumentDiscoveryResult.Ineligible)
        }
        return ActionDocumentEntry(receipt, root, row)
    }

    private fun batchRefusal(failure: DescriptorBatchRejected): ActionDocumentDiscoveryResult = when (failure.result) {
        DescriptorBatchResult.RegistryChanged -> ActionDocumentDiscoveryResult.RegistryChanged
        DescriptorBatchResult.Missing -> ActionDocumentDiscoveryResult.Missing
        DescriptorBatchResult.Changed -> ActionDocumentDiscoveryResult.Changed
        else -> ActionDocumentDiscoveryResult.Ineligible
    }

    private fun checkLive(caller: CoroutineContext) {
        caller.ensureActive()
        if (closed.get()) throw CancellationException("Discovery closed")
    }
    private fun refuse(result: ActionDocumentDiscoveryResult): Nothing = throw Refused(result)

    companion object {
        const val PAGE_SIZE = 128
        const val MAX_ENTRIES = 17
        suspend fun forStore(store: DurableStore): ActionDocumentDiscovery = ActionDocumentDiscovery(store, store.snapshot().generation, {}, {})
        internal suspend fun forTesting(store: DurableStore, beforePage: suspend () -> Unit = {}, rootCheckpoint: (String) -> Unit = {},
            sourceMode: Boolean = false): ActionDocumentDiscovery =
            ActionDocumentDiscovery(store, store.snapshot().generation, beforePage, rootCheckpoint,sourceMode)
        /** For a writer that already owns [generation]: reads no snapshot, so it can be created inside a transaction. */
        internal fun sourceObservationsOf(store: DurableStore, generation: UUID): SourceObservationDiscovery =
            SourceObservationDiscovery(ActionDocumentDiscovery(store, generation, {}, {}, true))
        internal suspend fun forSourceObservations(store: DurableStore, beforePage: suspend () -> Unit = {},
            rootCheckpoint: (String) -> Unit = {}): SourceObservationDiscovery =
            SourceObservationDiscovery(ActionDocumentDiscovery(store,store.snapshot().generation,beforePage,rootCheckpoint,true))
    }
}
