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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class DescriptorBatchSnapshot(val action: ScanActionSnapshot, val receipt: ScanPublicationReceipt,
    val afterDocumentId: String?, val phase: String, val revision: Long)
internal data class DescriptorBatchToken(val batch: DescriptorBatchSnapshot, val documentId: String,
    val observationDigest: String, val grammar: DescriptorEligibilityFormat)
internal enum class DescriptorUnresolvedReason {
    UnsupportedFormat, InvalidStructure, ReferenceIneligible, LimitReached, ReadUnavailable, OwnershipUnresolved, Conflict,
}
internal sealed interface DescriptorBatchItem {
    val documentId: String
    val observationDigest: String
    val grammar: DescriptorEligibilityFormat
    data class Unresolved(override val documentId: String, override val observationDigest: String,
        override val grammar: DescriptorEligibilityFormat, val reason: DescriptorUnresolvedReason) : DescriptorBatchItem
    data class Admitted(override val documentId: String, override val observationDigest: String,
        override val grammar: DescriptorEligibilityFormat, val candidateGameId: UUID, val outcomeFingerprint: String) : DescriptorBatchItem
}

/** Saved progress never grants permission to read a provider or publish a candidate. */
internal sealed interface DescriptorBatchResult {
    data class Found(val batch: DescriptorBatchSnapshot) : DescriptorBatchResult
    data class Next(val token: DescriptorBatchToken) : DescriptorBatchResult
    data class End(val batch: DescriptorBatchSnapshot) : DescriptorBatchResult
    data class Recorded(val batch: DescriptorBatchSnapshot, val item: DescriptorBatchItem) : DescriptorBatchResult
    data class AlreadyRecorded(val batch: DescriptorBatchSnapshot, val item: DescriptorBatchItem) : DescriptorBatchResult
    data object Changed : DescriptorBatchResult
    data object Conflict : DescriptorBatchResult
    data object Missing : DescriptorBatchResult
    data object Ineligible : DescriptorBatchResult
    data object RegistryChanged : DescriptorBatchResult
    data object StoreChanged : DescriptorBatchResult
    data object CapacityRefused : DescriptorBatchResult
    data object ConstraintRefused : DescriptorBatchResult
    data object Cancelled : DescriptorBatchResult
}

/** Short SQLite transactions only; callers own explicit foreground work and all reader outcomes. */
internal class DescriptorBatchProgress private constructor(private val store: DurableStore,
    private val ownerGeneration: UUID, private val budget: ReconciliationGrowthBudget,
    private val checkpoint: (String) -> Unit) {
    companion object {
        suspend fun forStore(store: DurableStore): DescriptorBatchProgress =
            DescriptorBatchProgress(store, store.snapshot().generation, ReconciliationGrowthBudget.forStore(store), {})
        internal suspend fun forTesting(store: DurableStore, budget: ReconciliationGrowthBudget = ReconciliationGrowthBudget.forStore(store),
            checkpoint: (String) -> Unit = {}): DescriptorBatchProgress =
            DescriptorBatchProgress(store, store.snapshot().generation, budget, checkpoint)
    }

    /** Observes history even after Stop. It never creates a cursor or restores live work. */
    suspend fun read(actionId: UUID, rootId: String): DescriptorBatchResult = transact {
        val action = DescriptorBatchTransactions.action(this, actionId)
        val batch = DescriptorBatchTransactions.batch(this, action, rootId) ?: return@transact DescriptorBatchResult.Missing
        DescriptorBatchResult.Found(batch)
    }

    suspend fun start(action: ScanActionSnapshot, receipt: ScanPublicationReceipt): DescriptorBatchResult {
        val allowance = try { budget.capture(null) } catch (_: CancellationException) { return DescriptorBatchResult.Cancelled }
        return transact {
            DescriptorBatchTransactions.fence(this, action, receipt)
            DescriptorBatchTransactions.batch(this, action, receipt.rootId)?.let { existing ->
                if (existing.receipt != receipt) return@transact DescriptorBatchResult.Changed
                DescriptorBatchTransactions.tail(this, existing)
                return@transact DescriptorBatchResult.Found(existing)
            }
            if (!allowance.allowsGrowth()) return@transact DescriptorBatchResult.CapacityRefused
            val batch = DescriptorBatchSnapshot(action, receipt, null, "open", 1)
            usePrepared("INSERT INTO descriptor_batch_root(actionId,rootId,generationId,rootAvailabilityRevision,receiptRevision,afterDocumentId,phase,batchRevision) VALUES (?,?,?,?,?,NULL,'open',1)") {
                it.bindText(1, action.actionId.toString()); it.bindText(2, receipt.rootId); it.bindText(3, receipt.generationId.toString())
                it.bindLong(4, receipt.rootAvailabilityRevision); it.bindLong(5, receipt.receiptRevision); it.step()
            }
            wroteOne()
            checkpoint("root")
            if (!allowance.allowsGrowth()) throw DescriptorBatchRejected(DescriptorBatchResult.CapacityRefused)
            requireStored(this, batch)
            DescriptorBatchResult.Found(batch)
        }
    }

    /** LIMIT1 BINARY seek. End is observation only; exhaust is a separate explicit write. */
    suspend fun next(expected: DescriptorBatchSnapshot): DescriptorBatchResult = transact {
        current(expected)
        val next = DescriptorBatchTransactions.first(this, expected)
        if (expected.phase == "exhausted" && next != null) DescriptorBatchResult.Changed
        else next?.let(DescriptorBatchResult::Next) ?: DescriptorBatchResult.End(expected)
    }

    suspend fun unresolved(token: DescriptorBatchToken, reason: DescriptorUnresolvedReason): DescriptorBatchResult {
        val allowance = try { budget.capture(null) } catch (_: CancellationException) { return DescriptorBatchResult.Cancelled }
        return transact {
            acknowledge(token, DescriptorBatchItem.Unresolved(token.documentId, token.observationDigest, token.grammar, reason), allowance)
        }
    }

    /** Invoked only by the atomic candidate writer; every refusal must unwind that complete transaction. */
    internal suspend fun admitted(db: PooledConnection, meta: StoreMeta, token: DescriptorBatchToken,
        outcome: DurableReconciliationOutcome, allowance: ReconciliationGrowthAllowance): DescriptorBatchResult = with(db) {
        if (meta.generation != ownerGeneration.toString()) throw DescriptorBatchRejected(DescriptorBatchResult.StoreChanged)
        checkpoint("outcome")
        val receipt = token.batch.receipt
        if (token.batch.action.phase !in setOf("ready","partial") || outcome.rootId != receipt.rootId || outcome.generationId != receipt.generationId ||
            outcome.rootAvailabilityRevision != receipt.rootAvailabilityRevision || outcome.receiptRevision != receipt.receiptRevision ||
            outcome.provenanceDescriptorDocumentId != token.documentId || outcome.kind != RetainedReconciliationOutcomeKind.Recorded || outcome.outcomeRevision != 1L) {
            throw DescriptorBatchRejected(DescriptorBatchResult.Ineligible)
        }
        if(token.batch.action.phase == "partial") {
            // Legacy candidate admission has no private exhaustive observed-ownership coverage.
            val observed = outcome.evidenceVersion == 2L && usePrepared(
                "SELECT 1 FROM reconciliation_outcome WHERE candidateGameId=? AND typeof(evidenceVersion)='integer' AND evidenceVersion=2",
            ) { it.bindText(1,outcome.candidateGameId.toString()); it.step() }
            if(!observed) throw DescriptorBatchRejected(DescriptorBatchResult.Ineligible)
        }
        val proposed = DescriptorBatchItem.Admitted(token.documentId, token.observationDigest, token.grammar,
            outcome.candidateGameId, outcome.assemblyFingerprint)
        val result = acknowledge(token, proposed, allowance)
        if (result !is DescriptorBatchResult.Recorded && result !is DescriptorBatchResult.AlreadyRecorded) throw DescriptorBatchRejected(result)
        currentCoroutineContext().ensureActive()
        result
    }

    /** One item protocol for both finite unresolved facts and actual candidate-backed outcomes. */
    private suspend fun PooledConnection.acknowledge(token: DescriptorBatchToken, proposed: DescriptorBatchItem,
        allowance: ReconciliationGrowthAllowance): DescriptorBatchResult {
        DescriptorBatchTransactions.fence(this, token.batch.action, token.batch.receipt)
        val current = DescriptorBatchTransactions.batch(this, token.batch.action, token.batch.receipt.rootId)
            ?: return DescriptorBatchResult.Missing
        if (current.receipt != token.batch.receipt) return DescriptorBatchResult.Changed
        DescriptorBatchTransactions.tail(this, current)
        DescriptorBatchTransactions.item(this, current, token.documentId)?.let { existing ->
            // An old exact acknowledgment cannot move the current cursor backwards.
            val observation = DescriptorBatchTransactions.observation(this, current, token.documentId)
                ?: return DescriptorBatchResult.Changed
            if (observation.documentId != token.documentId || observation.observationDigest != token.observationDigest ||
                observation.grammar != token.grammar) return DescriptorBatchResult.Changed
            return if (existing == proposed) DescriptorBatchResult.AlreadyRecorded(current, existing) else DescriptorBatchResult.Conflict
        }
        if (current != token.batch) return DescriptorBatchResult.Changed
        if (current.phase != "open" || current.revision == Long.MAX_VALUE) return DescriptorBatchResult.Ineligible
        if (DescriptorBatchTransactions.first(this, current) != token) return DescriptorBatchResult.Changed
        if (!allowance.allowsGrowth()) return DescriptorBatchResult.CapacityRefused
        usePrepared("INSERT INTO descriptor_batch_item(actionId,rootId,documentId,observationDigest,grammar,resultKind,reason,candidateGameId,outcomeFingerprint,itemRevision) VALUES (?,?,?,?,?,?,?,?,?,1)") {
            it.bindText(1, current.action.actionId.toString()); it.bindText(2, current.receipt.rootId)
            it.bindText(3, proposed.documentId); it.bindText(4, proposed.observationDigest); it.bindText(5, proposed.grammar.name)
            when (proposed) {
                is DescriptorBatchItem.Unresolved -> {
                    it.bindText(6, "Unresolved"); it.bindText(7, proposed.reason.name); it.bindNull(8); it.bindNull(9)
                }
                is DescriptorBatchItem.Admitted -> {
                    it.bindText(6, "Admitted"); it.bindNull(7); it.bindText(8, proposed.candidateGameId.toString()); it.bindText(9, proposed.outcomeFingerprint)
                }
            }
            it.step()
        }
        wroteOne(); checkpoint("item")
        val saved = current.copy(afterDocumentId = token.documentId, revision = current.revision + 1)
        save(saved); checkpoint("cursor")
        if (!allowance.allowsGrowth()) throw DescriptorBatchRejected(DescriptorBatchResult.CapacityRefused)
        requireStored(this, saved, proposed)
        return DescriptorBatchResult.Recorded(saved, proposed)
    }

    suspend fun exhaust(expected: DescriptorBatchSnapshot): DescriptorBatchResult {
        val allowance = try { budget.capture(null) } catch (_: CancellationException) { return DescriptorBatchResult.Cancelled }
        return transact {
            current(expected)
            if (DescriptorBatchTransactions.first(this, expected) != null) return@transact DescriptorBatchResult.Ineligible
            if (expected.phase == "exhausted") return@transact DescriptorBatchResult.Found(expected)
            if (expected.revision == Long.MAX_VALUE) return@transact DescriptorBatchResult.Ineligible
            if (!allowance.allowsGrowth()) return@transact DescriptorBatchResult.CapacityRefused
            val saved = expected.copy(phase = "exhausted", revision = expected.revision + 1)
            save(saved); checkpoint("exhausted")
            if (!allowance.allowsGrowth()) throw DescriptorBatchRejected(DescriptorBatchResult.CapacityRefused)
            requireStored(this, saved)
            DescriptorBatchResult.Found(saved)
        }
    }

    /** Writes acknowledge actual stored progress, including effects of all item/cursor triggers. */
    private suspend fun requireStored(db: PooledConnection, expected: DescriptorBatchSnapshot, item: DescriptorBatchItem? = null) {
        try {
            val generation = db.usePrepared("SELECT generation FROM store_meta WHERE id=1") { if (it.step()) it.getText(0) else null }
            if (generation != ownerGeneration.toString()) throw DescriptorBatchRejected(DescriptorBatchResult.ConstraintRefused)
            DescriptorBatchTransactions.fence(db, expected.action, expected.receipt)
            if (DescriptorBatchTransactions.batch(db, expected.action, expected.receipt.rootId) != expected) {
                throw DescriptorBatchRejected(DescriptorBatchResult.ConstraintRefused)
            }
            DescriptorBatchTransactions.tail(db, expected)
            if (item != null) {
                val stored = DescriptorBatchTransactions.item(db, expected, item.documentId)
                val observation = DescriptorBatchTransactions.observation(db, expected, item.documentId)
                if (stored != item || observation?.observationDigest != item.observationDigest || observation.grammar != item.grammar) {
                    throw DescriptorBatchRejected(DescriptorBatchResult.ConstraintRefused)
                }
            }
            if (expected.phase == "exhausted" && DescriptorBatchTransactions.first(db, expected) != null) {
                throw DescriptorBatchRejected(DescriptorBatchResult.ConstraintRefused)
            }
        } catch (_: DescriptorBatchRejected) { throw DescriptorBatchRejected(DescriptorBatchResult.ConstraintRefused) }
    }

    private suspend fun PooledConnection.current(expected: DescriptorBatchSnapshot) {
        DescriptorBatchTransactions.fence(this, expected.action, expected.receipt)
        val saved = DescriptorBatchTransactions.batch(this, expected.action, expected.receipt.rootId)
            ?: throw DescriptorBatchRejected(DescriptorBatchResult.Missing)
        if (saved != expected) throw DescriptorBatchRejected(DescriptorBatchResult.Changed)
        DescriptorBatchTransactions.tail(this, saved)
    }

    private suspend fun PooledConnection.save(batch: DescriptorBatchSnapshot) {
        usePrepared("UPDATE descriptor_batch_root SET afterDocumentId=?,phase=?,batchRevision=? WHERE actionId=? AND rootId=?") {
            if (batch.afterDocumentId == null) it.bindNull(1) else it.bindText(1, batch.afterDocumentId)
            it.bindText(2, batch.phase); it.bindLong(3, batch.revision); it.bindText(4, batch.action.actionId.toString())
            it.bindText(5, batch.receipt.rootId); it.step()
        }
        wroteOne()
    }

    private suspend fun PooledConnection.wroteOne() {
        val changed = usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
        if (changed != 1L) throw DescriptorBatchRejected(DescriptorBatchResult.ConstraintRefused)
    }

    private suspend fun transact(operation: suspend PooledConnection.() -> DescriptorBatchResult): DescriptorBatchResult = try {
        val caller = currentCoroutineContext(); caller.ensureActive()
        val result = store.assetTransaction { meta ->
            if (meta.generation != ownerGeneration.toString()) return@assetTransaction DescriptorBatchResult.StoreChanged
            caller.ensureActive()
            val value = operation()
            caller.ensureActive()
            value
        }
        caller.ensureActive(); result
    } catch (failure: DescriptorBatchRejected) { failure.result }
        catch (_: CancellationException) { DescriptorBatchResult.Cancelled }
        catch (_: android.database.SQLException) { DescriptorBatchResult.ConstraintRefused }
}

internal class DescriptorBatchRejected(val result: DescriptorBatchResult) : IllegalStateException()
