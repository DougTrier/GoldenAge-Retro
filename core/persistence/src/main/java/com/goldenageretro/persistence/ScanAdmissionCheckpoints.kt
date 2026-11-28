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

/** Durable retry bookkeeping, deliberately separate from a process-local ScanJobPermit. */
internal data class ScanAdmissionCheckpoint(val rootId: String, val generationId: UUID, val sequence: Long,
    val revision: Long, val attemptsStarted: Int, val retryDelayMillis: Long, val phase: String,
    val terminalReason: String?)

internal sealed interface ScanAdmissionRequestResult {
    data object AllocationRefused : ScanAdmissionRequestResult
    data class Queued(val checkpoint: ScanAdmissionCheckpoint) : ScanAdmissionRequestResult
    data object AlreadyQueued : ScanAdmissionRequestResult
    data object TerminalRetained : ScanAdmissionRequestResult
    data object RootBusy : ScanAdmissionRequestResult
    data object AtCapacity : ScanAdmissionRequestResult
    data object GenerationUnavailable : ScanAdmissionRequestResult
    data object StoreChanged : ScanAdmissionRequestResult
}

internal sealed interface ScanAdmissionMutationResult {
    data object AllocationRefused : ScanAdmissionMutationResult
    data class Updated(val checkpoint: ScanAdmissionCheckpoint) : ScanAdmissionMutationResult
    data object Exhausted : ScanAdmissionMutationResult
    data object Incomplete : ScanAdmissionMutationResult
    data object Stale : ScanAdmissionMutationResult
    data object RootChanged : ScanAdmissionMutationResult
    data object InvalidPhase : ScanAdmissionMutationResult
    data object Missing : ScanAdmissionMutationResult
    data object StoreChanged : ScanAdmissionMutationResult
}

/** Bounded recovery view; it carries no permit, grant, deadline or provider authority. */
internal sealed interface ScanAdmissionSnapshotResult {
    data class Available(val checkpoints: List<ScanAdmissionCheckpoint>) : ScanAdmissionSnapshotResult
    data object StoreChanged : ScanAdmissionSnapshotResult
}

/**
 * App-private durable admission checkpoint. It never starts, resumes or authorizes provider work.
 * A caller receives only state that a later scheduler must independently validate before dispatch.
 */
internal class ScanAdmissionCheckpoints internal constructor(private val store: DurableStore,
    internal val ownerGeneration: UUID) {
    suspend fun request(generationId: UUID): ScanAdmissionRequestResult = try {
        store.assetTransaction { meta ->
            if (owns(meta)) ScanAdmissionTransactions.request(this, generationId)
            else ScanAdmissionRequestResult.StoreChanged
        }
    } catch (_: ScanSequenceRejected) { ScanAdmissionRequestResult.AllocationRefused }

    /** Charges one bounded future attempt before any later scheduler-owned query begins. */
    suspend fun charge(generationId: UUID, expectedRevision: Long, retryDelayMillis: Long): ScanAdmissionMutationResult {
        require(retryDelayMillis in 0..MAX_RETRY_DELAY_MILLIS)
        return store.assetTransaction { meta ->
            if (owns(meta)) ScanAdmissionTransactions.charge(this, generationId, expectedRevision, retryDelayMillis)
            else ScanAdmissionMutationResult.StoreChanged
        }
    }

    /** A quiesced failed attempt returns at the durable FIFO tail without resetting its charge count. */
    suspend fun retry(generationId: UUID, expectedRevision: Long,
        retryDelayMillis: Long): ScanAdmissionMutationResult {
        require(retryDelayMillis in 0..MAX_RETRY_DELAY_MILLIS)
        return try { store.assetTransaction { meta ->
            if (owns(meta)) ScanAdmissionTransactions.requeue(this, generationId, expectedRevision, retryDelayMillis)
            else ScanAdmissionMutationResult.StoreChanged
        } } catch (_: ScanSequenceRejected) { ScanAdmissionMutationResult.AllocationRefused }
    }

    /** Recovery treats a charged row as an ambiguous attempt and preserves its full retained delay. */
    suspend fun recoverCharged(generationId: UUID, expectedRevision: Long): ScanAdmissionMutationResult = try {
        store.assetTransaction { meta ->
            if (owns(meta)) ScanAdmissionTransactions.recoverCharged(this, generationId, expectedRevision)
            else ScanAdmissionMutationResult.StoreChanged
        }
    } catch (_: ScanSequenceRejected) { ScanAdmissionMutationResult.AllocationRefused }

    /** Cancellation is terminal durable state, not a permit release or an instruction to delete staging. */
    suspend fun cancel(generationId: UUID, expectedRevision: Long): ScanAdmissionMutationResult =
        store.assetTransaction { meta ->
            if (owns(meta)) ScanAdmissionTransactions.cancel(this, generationId, expectedRevision)
            else ScanAdmissionMutationResult.StoreChanged
        }

    /** Atomically retains complete staging evidence and terminalizes a charged checkpoint. */
    suspend fun completeFrontier(generationId: UUID, expectedRevision: Long): ScanAdmissionMutationResult =
        store.assetTransaction { meta ->
            if (owns(meta)) ScanAdmissionTransactions.completeFrontier(this, generationId, expectedRevision)
            else ScanAdmissionMutationResult.StoreChanged
        }

    suspend fun checkpoint(generationId: UUID): ScanAdmissionCheckpoint? =
        store.assetTransaction { meta -> if (owns(meta)) ScanAdmissionTransactions.checkpoint(this, generationId) else null }

    /** Scheduler recovery reads a bounded durable FIFO page; charged rows remain ambiguous until recovered. */
    suspend fun nonterminal(limit: Int = MAX_NONTERMINAL.toInt()): ScanAdmissionSnapshotResult {
        require(limit in 1..MAX_NONTERMINAL.toInt())
        return store.assetTransaction { meta ->
            if (owns(meta)) ScanAdmissionSnapshotResult.Available(ScanAdmissionTransactions.nonterminal(this, limit))
            else ScanAdmissionSnapshotResult.StoreChanged
        }
    }

    private fun owns(meta: StoreMeta): Boolean = meta.generation == ownerGeneration.toString()

    internal companion object {
        const val MAX_NONTERMINAL = 128L
        const val MAX_ATTEMPTS = 5
        const val MAX_RETRY_DELAY_MILLIS = 30_000L
        const val QUEUED = "queued"
        const val CHARGED = "attempt_charged"
        const val TERMINAL = "terminal"
        const val CANCELLED = "cancelled"
        const val EXHAUSTED = "exhausted"
        const val COMPLETED_FRONTIER = "completed_frontier"
    }
}

internal object ScanAdmissionTransactions {
    suspend fun nonterminal(db: PooledConnection, limit: Int): List<ScanAdmissionCheckpoint> = db.usePrepared(
        "SELECT rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason " +
            "FROM scan_admission_checkpoint WHERE phase != ? ORDER BY sequence LIMIT ?",
    ) {
        it.bindText(1, ScanAdmissionCheckpoints.TERMINAL); it.bindLong(2, limit.toLong())
        buildList {
            while (it.step()) add(ScanAdmissionCheckpoint(it.getText(0), UUID.fromString(it.getText(1)), it.getLong(2),
                it.getLong(3), it.getLong(4).toInt(), it.getLong(5), it.getText(6), nullable(it, 7)))
        }
    }

    suspend fun request(db: PooledConnection, generationId: UUID): ScanAdmissionRequestResult {
        val existing = checkpoint(db, generationId)
        if (existing != null) return when (existing.phase) {
            ScanAdmissionCheckpoints.QUEUED, ScanAdmissionCheckpoints.CHARGED -> ScanAdmissionRequestResult.AlreadyQueued
            else -> ScanAdmissionRequestResult.TerminalRetained
        }
        val generation = generation(db, generationId) ?: return ScanAdmissionRequestResult.GenerationUnavailable
        if (!rootCurrent(db, generation)) return ScanAdmissionRequestResult.GenerationUnavailable
        if (checkpointForRoot(db, generation.rootId) != null) return ScanAdmissionRequestResult.RootBusy
        if (nonterminalCount(db) >= ScanAdmissionCheckpoints.MAX_NONTERMINAL) return ScanAdmissionRequestResult.AtCapacity
        val priorTerminal = terminalCheckpointForRoot(db, generation.rootId)
        return ScanAdmissionSequence.allocating {
            if (priorTerminal != null && (priorTerminal.revision <= 0 || priorTerminal.revision == Long.MAX_VALUE)) throw ScanSequenceRejected()
            val sequence = ScanAdmissionSequence.next(db)
            val checkpoint = ScanAdmissionCheckpoint(generation.rootId, generationId, sequence,
                if (priorTerminal == null) 1 else priorTerminal.revision + 1, 0, 0, ScanAdmissionCheckpoints.QUEUED, null)
            if (priorTerminal == null) {
                insert(db, checkpoint)
                ScanAdmissionSequence.requireOneChange(db)
            } else if (updateExact(db, priorTerminal, checkpoint) !is ScanAdmissionMutationResult.Updated) {
                throw ScanSequenceRejected()
            }
            verifyAllocation(db, checkpoint)
            ScanAdmissionRequestResult.Queued(checkpoint)
        }
    }

    suspend fun charge(db: PooledConnection, generationId: UUID, expectedRevision: Long,
        retryDelayMillis: Long): ScanAdmissionMutationResult {
        val checkpoint = checkpoint(db, generationId) ?: return ScanAdmissionMutationResult.Missing
        if (checkpoint.revision != expectedRevision) return ScanAdmissionMutationResult.Stale
        if (checkpoint.phase != ScanAdmissionCheckpoints.QUEUED) return ScanAdmissionMutationResult.InvalidPhase
        val generation = generation(db, generationId) ?: return ScanAdmissionMutationResult.RootChanged
        if (generation.rootId != checkpoint.rootId || !rootCurrent(db, generation)) return ScanAdmissionMutationResult.RootChanged
        if (checkpoint.attemptsStarted >= ScanAdmissionCheckpoints.MAX_ATTEMPTS) return exhaust(db, checkpoint)
        val updated = checkpoint.copy(revision = Math.addExact(checkpoint.revision, 1),
            attemptsStarted = checkpoint.attemptsStarted + 1, retryDelayMillis = retryDelayMillis,
            phase = ScanAdmissionCheckpoints.CHARGED)
        return updateExact(db, checkpoint, updated)
    }

    suspend fun requeue(db: PooledConnection, generationId: UUID, expectedRevision: Long,
        retryDelayMillis: Long): ScanAdmissionMutationResult {
        val checkpoint = checkpoint(db, generationId) ?: return ScanAdmissionMutationResult.Missing
        if (checkpoint.revision != expectedRevision) return ScanAdmissionMutationResult.Stale
        if (checkpoint.phase != ScanAdmissionCheckpoints.CHARGED) return ScanAdmissionMutationResult.InvalidPhase
        val generation = generation(db, generationId) ?: return ScanAdmissionMutationResult.RootChanged
        if (generation.rootId != checkpoint.rootId || !rootCurrent(db, generation)) return ScanAdmissionMutationResult.RootChanged
        if (checkpoint.attemptsStarted >= ScanAdmissionCheckpoints.MAX_ATTEMPTS) return exhaust(db, checkpoint)
        return requeueAtTail(db, checkpoint, retryDelayMillis)
    }

    suspend fun recoverCharged(db: PooledConnection, generationId: UUID,
        expectedRevision: Long): ScanAdmissionMutationResult {
        val checkpoint = checkpoint(db, generationId) ?: return ScanAdmissionMutationResult.Missing
        if (checkpoint.revision != expectedRevision) return ScanAdmissionMutationResult.Stale
        if (checkpoint.phase != ScanAdmissionCheckpoints.CHARGED) return ScanAdmissionMutationResult.InvalidPhase
        // A charged attempt with no owner in this process whose folder has since changed (removed and added back, a card
        // out and in) can never resume: every step of it is refused as RootChanged. Left charged, its staging generation
        // kept the folder "active" and refused every later scan for good (found October 15, 2026 by the nightly: the test
        // folder answered NotStarted to 228 scans; INV-561). It ends here, terminal, with its staging fenced.
        val generation = generation(db, generationId) ?: return abandon(db, checkpoint)
        if (generation.rootId != checkpoint.rootId || !rootCurrent(db, generation)) return abandon(db, checkpoint)
        if (checkpoint.attemptsStarted >= ScanAdmissionCheckpoints.MAX_ATTEMPTS) return exhaust(db, checkpoint)
        return requeueAtTail(db, checkpoint, checkpoint.retryDelayMillis)
    }

    /** Ends a charged checkpoint that can never resume, and fences its staging so the folder can scan again (INV-561). */
    private suspend fun abandon(db: PooledConnection, checkpoint: ScanAdmissionCheckpoint): ScanAdmissionMutationResult {
        if (terminal(db, checkpoint, ROOT_CHANGED) !is ScanAdmissionMutationResult.Updated) return ScanAdmissionMutationResult.Stale
        ScanStagingTransactions.fence(db, checkpoint.generationId)
        return ScanAdmissionMutationResult.RootChanged
    }

    private const val ROOT_CHANGED = "root_changed"

    suspend fun cancel(db: PooledConnection, generationId: UUID, expectedRevision: Long): ScanAdmissionMutationResult {
        val checkpoint = checkpoint(db, generationId) ?: return ScanAdmissionMutationResult.Missing
        if (checkpoint.revision != expectedRevision) return ScanAdmissionMutationResult.Stale
        if (checkpoint.phase == ScanAdmissionCheckpoints.TERMINAL) return ScanAdmissionMutationResult.InvalidPhase
        return terminal(db, checkpoint, ScanAdmissionCheckpoints.CANCELLED)
    }

    /** The frontier and checkpoint checks intentionally share one writer transaction. */
    suspend fun completeFrontier(db: PooledConnection, generationId: UUID,
        expectedRevision: Long): ScanAdmissionMutationResult {
        val checkpoint = checkpoint(db, generationId) ?: return ScanAdmissionMutationResult.Missing
        if (checkpoint.revision != expectedRevision) return ScanAdmissionMutationResult.Stale
        if (checkpoint.phase != ScanAdmissionCheckpoints.CHARGED) return ScanAdmissionMutationResult.InvalidPhase
        val generation = generation(db, generationId) ?: return ScanAdmissionMutationResult.RootChanged
        if (generation.rootId != checkpoint.rootId || !rootCurrent(db, generation)) return ScanAdmissionMutationResult.RootChanged
        val unfinished = db.usePrepared("SELECT COUNT(*) FROM scan_frontier WHERE generationId = ? AND state IN ('pending', 'leased')") {
            it.bindText(1, generationId.toString()); check(it.step()); it.getLong(0)
        }
        if (unfinished != 0L) return ScanAdmissionMutationResult.Incomplete
        db.usePrepared("UPDATE scan_generation SET state = 'complete_staged', cleanupCursor = NULL WHERE generationId = ? AND state = 'staging'") {
            it.bindText(1, generationId.toString()); it.step()
        }
        val rows = db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
        if (rows != 1L) return ScanAdmissionMutationResult.Stale
        return terminal(db, checkpoint, ScanAdmissionCheckpoints.COMPLETED_FRONTIER).also {
            check(it is ScanAdmissionMutationResult.Updated) { "Root completion checkpoint CAS lost" }
        }
    }

    suspend fun checkpoint(db: PooledConnection, generationId: UUID): ScanAdmissionCheckpoint? = db.usePrepared(
        "SELECT rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason FROM scan_admission_checkpoint WHERE generationId = ?",
    ) {
        it.bindText(1, generationId.toString())
        if (!it.step()) null else ScanAdmissionCheckpoint(it.getText(0), UUID.fromString(it.getText(1)), it.getLong(2),
            it.getLong(3), it.getLong(4).toInt(), it.getLong(5), it.getText(6), nullable(it, 7))
    }

    private suspend fun requeueAtTail(db: PooledConnection, checkpoint: ScanAdmissionCheckpoint,
        retryDelayMillis: Long): ScanAdmissionMutationResult {
        return ScanAdmissionSequence.allocating {
            if (checkpoint.revision <= 0 || checkpoint.revision == Long.MAX_VALUE) throw ScanSequenceRejected()
            val updated = checkpoint.copy(sequence = ScanAdmissionSequence.next(db), revision = checkpoint.revision + 1,
                retryDelayMillis = retryDelayMillis, phase = ScanAdmissionCheckpoints.QUEUED, terminalReason = null)
            if (updateExact(db, checkpoint, updated) !is ScanAdmissionMutationResult.Updated) throw ScanSequenceRejected()
            verifyAllocation(db, updated)
            ScanAdmissionMutationResult.Updated(updated)
        }
    }

    private suspend fun verifyAllocation(db: PooledConnection, expected: ScanAdmissionCheckpoint) {
        if (checkpoint(db, expected.generationId) != expected) throw ScanSequenceRejected()
        ScanAdmissionSequence.requireCurrent(db, expected.sequence + 1)
    }

    private suspend fun terminal(db: PooledConnection, checkpoint: ScanAdmissionCheckpoint,
        reason: String): ScanAdmissionMutationResult {
        val updated = checkpoint.copy(revision = Math.addExact(checkpoint.revision, 1), retryDelayMillis = 0,
            phase = ScanAdmissionCheckpoints.TERMINAL, terminalReason = reason)
        return updateExact(db, checkpoint, updated)
    }

    private suspend fun exhaust(db: PooledConnection, checkpoint: ScanAdmissionCheckpoint): ScanAdmissionMutationResult =
        when (terminal(db, checkpoint, ScanAdmissionCheckpoints.EXHAUSTED)) {
            is ScanAdmissionMutationResult.Updated -> ScanAdmissionMutationResult.Exhausted
            else -> ScanAdmissionMutationResult.Stale
        }

    private suspend fun updateExact(db: PooledConnection, prior: ScanAdmissionCheckpoint,
        updated: ScanAdmissionCheckpoint): ScanAdmissionMutationResult {
        db.usePrepared("UPDATE scan_admission_checkpoint SET generationId = ?, sequence = ?, checkpointRevision = ?, attemptsStarted = ?, retryDelayMillis = ?, phase = ?, terminalReason = ? WHERE rootId = ? AND generationId = ? AND checkpointRevision = ? AND phase = ?") {
            it.bindText(1, updated.generationId.toString()); it.bindLong(2, updated.sequence); it.bindLong(3, updated.revision)
            it.bindLong(4, updated.attemptsStarted.toLong()); it.bindLong(5, updated.retryDelayMillis); it.bindText(6, updated.phase)
            nullableBind(it, 7, updated.terminalReason); it.bindText(8, prior.rootId); it.bindText(9, prior.generationId.toString())
            it.bindLong(10, prior.revision); it.bindText(11, prior.phase)
            it.step()
        }
        val rows = db.usePrepared("SELECT changes()") { changes -> check(changes.step()); changes.getLong(0) }
        return if (rows == 1L) ScanAdmissionMutationResult.Updated(updated) else ScanAdmissionMutationResult.Stale
    }

    private suspend fun insert(db: PooledConnection, checkpoint: ScanAdmissionCheckpoint) {
        db.usePrepared("INSERT INTO scan_admission_checkpoint(rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason) VALUES (?, ?, ?, ?, ?, ?, ?, ?)") {
            it.bindText(1, checkpoint.rootId); it.bindText(2, checkpoint.generationId.toString()); it.bindLong(3, checkpoint.sequence)
            it.bindLong(4, checkpoint.revision); it.bindLong(5, checkpoint.attemptsStarted.toLong()); it.bindLong(6, checkpoint.retryDelayMillis)
            it.bindText(7, checkpoint.phase); nullableBind(it, 8, checkpoint.terminalReason); it.step()
        }
    }

    private suspend fun nonterminalCount(db: PooledConnection): Long = db.usePrepared(
        "SELECT COUNT(*) FROM scan_admission_checkpoint WHERE phase != ?",
    ) { it.bindText(1, ScanAdmissionCheckpoints.TERMINAL); check(it.step()); it.getLong(0) }

    private suspend fun checkpointForRoot(db: PooledConnection, rootId: String): ScanAdmissionCheckpoint? = db.usePrepared(
        "SELECT rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason FROM scan_admission_checkpoint WHERE rootId = ? AND phase != ?",
    ) {
        it.bindText(1, rootId); it.bindText(2, ScanAdmissionCheckpoints.TERMINAL)
        if (!it.step()) null else ScanAdmissionCheckpoint(it.getText(0), UUID.fromString(it.getText(1)), it.getLong(2),
            it.getLong(3), it.getLong(4).toInt(), it.getLong(5), it.getText(6), nullable(it, 7))
    }

    /** Schema15 uses rootId as its checkpoint key, so only a retained terminal row may be reused. */
    private suspend fun terminalCheckpointForRoot(db: PooledConnection, rootId: String): ScanAdmissionCheckpoint? = db.usePrepared(
        "SELECT rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason FROM scan_admission_checkpoint WHERE rootId = ? AND phase = ?",
    ) {
        it.bindText(1, rootId); it.bindText(2, ScanAdmissionCheckpoints.TERMINAL)
        if (!it.step()) null else ScanAdmissionCheckpoint(it.getText(0), UUID.fromString(it.getText(1)), it.getLong(2),
            it.getLong(3), it.getLong(4).toInt(), it.getLong(5), it.getText(6), nullable(it, 7))
    }

    private suspend fun generation(db: PooledConnection, generationId: UUID): Generation? = db.usePrepared(
        "SELECT rootId, rootAvailabilityRevision, state, rootGrantUri, rootAndroidProfile, rootProviderAuthority, rootTreeDocumentId FROM scan_generation WHERE generationId = ?",
    ) {
        it.bindText(1, generationId.toString())
        if (!it.step()) null else Generation(it.getText(0), it.getLong(1), it.getText(2), nullable(it, 3),
            nullable(it, 4), nullable(it, 5), nullable(it, 6))
    }

    private suspend fun rootCurrent(db: PooledConnection, generation: Generation): Boolean {
        if (generation.state != "staging" || generation.grantUri == null || generation.profile == null ||
            generation.authority == null || generation.treeDocumentId == null) return false
        return db.usePrepared("SELECT 1 FROM library_root WHERE rootId = ? AND availability = 'available' AND availabilityRevision = ? AND grantUri = ? AND androidProfile = ? AND providerAuthority = ? AND treeDocumentId = ?") {
            it.bindText(1, generation.rootId); it.bindLong(2, generation.rootRevision); it.bindText(3, generation.grantUri)
            it.bindText(4, generation.profile); it.bindText(5, generation.authority); it.bindText(6, generation.treeDocumentId); it.step()
        }
    }

    private fun nullable(statement: androidx.sqlite.SQLiteStatement, index: Int): String? =
        if (statement.isNull(index)) null else statement.getText(index)
    private fun nullableBind(statement: androidx.sqlite.SQLiteStatement, index: Int, value: String?) {
        if (value == null) statement.bindNull(index) else statement.bindText(index, value)
    }
    private data class Generation(val rootId: String, val rootRevision: Long, val state: String, val grantUri: String?,
        val profile: String?, val authority: String?, val treeDocumentId: String?)
}
