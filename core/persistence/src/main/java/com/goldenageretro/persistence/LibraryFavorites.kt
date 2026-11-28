/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

/** Where a bulk Favorite job stands. */
enum class LibraryFavoriteState { Paused, Cancelled, Complete, UndoPaused, Undone, UndoConflict }
/** What the person asks of a bulk Favorite job. */
enum class LibraryFavoriteAction { Resume, Cancel, Undo, ResumeUndo, Retire }

/** Counts are durable outcomes, never queued work. Unacknowledged writes are Unknown instead of invented failures. */
data class LibraryFavoriteCounts(val processed: Long, val added: Long, val alreadyFavorite: Long, val missing: Long,
    val conflict: Long, val undoProcessed: Long, val undone: Long, val undoMissing: Long, val undoConflict: Long)

/** Where the next page of bulk Favorite jobs starts. */
data class LibraryFavoriteJobsCursor(val generation: UUID, val epoch: Long, val storeRevision: Long, val afterJobId: UUID)
/** One page of bulk Favorite jobs, or why it could not be read. */
sealed interface LibraryFavoriteJobsRead {
    data class Ready(val jobs: List<LibraryFavoriteSnapshot>, val next: LibraryFavoriteJobsCursor?) : LibraryFavoriteJobsRead
    data object Changed : LibraryFavoriteJobsRead
    data object Unknown : LibraryFavoriteJobsRead
}

/** Read-only after restart, even when a former execution UUID remains. Only a new explicit action grants execution. */
data class LibraryFavoriteSnapshot(val jobId: UUID, val captureId: UUID, val snapshotId: UUID, val generation: UUID,
    val epoch: Long, val originalGeneration: UUID, val revision: Long, val state: LibraryFavoriteState,
    val expectedCount: Long, val counts: LibraryFavoriteCounts, val afterGameId: UUID?, val undoAfterGameId: UUID?,
    val executionId: UUID?, val undoOperationId: UUID?, val undoOwnerId: UUID?, val createdAtMillis: Long,
    val undoAvailable: Boolean) {
    val inspectionOnly: Boolean get() = true
}

/** The request that starts a bulk Favorite job over a captured selection. */
data class LibraryFavoriteStart(val operationId: UUID, val generation: UUID, val epoch: Long,
    val capture: LibraryCapturedSnapshot) {
    internal fun identity(): String = encoded {
        capture.context.encoded()
        require(epoch > 0 && capture.state == LibraryCaptureState.Ready && capture.failure == null &&
            capture.expectedCount == capture.capturedCount && capture.capturedCount in 0..LibraryCaptureRows.MAX_TARGETS &&
            capture.visitedCount>=capture.capturedCount && capture.epoch>0)
        writeInt(1); writeUTF(operationId.toString()); writeUTF(generation.toString()); writeLong(epoch)
        writeUTF(capture.operationId.toString()); writeUTF(capture.snapshotId.toString())
        writeUTF(capture.generation.toString()); writeLong(capture.epoch)
        writeUTF(capture.context.id.toString()); writeUTF(capture.context.specification)
        writeLong(capture.expectedCount); writeLong(capture.capturedCount); writeLong(capture.visitedCount)
    }.also { require(it.toByteArray().size <= LibraryFavoriteRows.MAX_START_BYTES) }
}

/** One action on an existing bulk Favorite job, at the exact snapshot the person saw. */
data class LibraryFavoriteCommand(val operationId: UUID, val expected: LibraryFavoriteSnapshot,
    val action: LibraryFavoriteAction) {
    internal fun identity(): String = encoded {
        require(expected.epoch > 0 && expected.revision > 0 && operationId != expected.jobId)
        writeInt(1); writeUTF(operationId.toString()); writeUTF(action.name)
        writeUTF(expected.jobId.toString()); writeUTF(expected.captureId.toString()); writeUTF(expected.snapshotId.toString())
        writeUTF(expected.generation.toString()); writeUTF(expected.originalGeneration.toString()); writeLong(expected.epoch)
        writeLong(expected.revision); writeUTF(expected.state.name); writeLong(expected.expectedCount)
        val c = expected.counts
        for (number in listOf(c.processed,c.added,c.alreadyFavorite,c.missing,c.conflict,c.undoProcessed,c.undone,
            c.undoMissing,c.undoConflict)) { require(number >= 0); writeLong(number) }
        for (id in listOf(expected.afterGameId,expected.undoAfterGameId,expected.executionId,
            expected.undoOperationId,expected.undoOwnerId)) writeUTF(id?.toString().orEmpty())
        writeLong(expected.createdAtMillis); writeBoolean(expected.undoAvailable)
    }.also { require(it.toByteArray().size <= LibraryFavoriteRows.MAX_COMMAND_BYTES) }
}

private fun encoded(write: DataOutputStream.() -> Unit): String = ByteArrayOutputStream().let { bytes ->
    DataOutputStream(bytes).use(write)
    Base64.getEncoder().encodeToString(bytes.toByteArray())
}

/** What a bulk Favorite start or action did. */
sealed interface LibraryFavoriteResult {
    data class Recorded(val snapshot: LibraryFavoriteSnapshot, val superseded: Boolean = false) : LibraryFavoriteResult
    data class Unknown(val operationId: UUID) : LibraryFavoriteResult
    data object NotRecorded : LibraryFavoriteResult
    data object Changed : LibraryFavoriteResult
    data object InvalidCommand : LibraryFavoriteResult
    data object OperationIdReused : LibraryFavoriteResult
    data object Capacity : LibraryFavoriteResult
    data object UndoUnavailable : LibraryFavoriteResult
    data object Busy : LibraryFavoriteResult
    /** Exact explicit history retirement; Favorite membership and game content are untouched. */
    data class Retired(val jobId: UUID) : LibraryFavoriteResult
    data object RecoveryProtected : LibraryFavoriteResult
}

/** Purpose-specific durable Favorite jobs. Inspection never grants a background action or reconstructs targets. */
class LibraryFavorites internal constructor(private val store: DurableStore) {
    /** At most48 retained jobs in UUID order. Restart inspection never recovers an execution permit. */
    suspend fun jobs(after: LibraryFavoriteJobsCursor? = null): LibraryFavoriteJobsRead {
        currentCoroutineContext().ensureActive()
        return try { store.assetTransaction { meta -> LibraryFavoriteRows.jobs(this,meta,after,UndoJournal.now(this)) } }
            catch(cancelled: CancellationException) { throw cancelled }
            catch(_:Exception) { LibraryFavoriteJobsRead.Unknown }
    }

    suspend fun inspect(jobId: UUID): LibraryFavoriteResult = observed(jobId) {
        store.assetTransaction { meta -> LibraryFavoriteRows.inspect(this, meta, jobId, UndoJournal.now(this)) }
    }

    /** Complete inverse reservation precedes additions. Starting a job itself remains inspection-only. */
    suspend fun start(command: LibraryFavoriteStart): LibraryFavoriteResult {
        val identity = try { command.identity() } catch (_: IllegalArgumentException) { return LibraryFavoriteResult.InvalidCommand }
        return observed(command.operationId) {
            if (!store.libraryCaptureHeadroom(command.capture.expectedCount)) return@observed LibraryFavoriteResult.Capacity
            store.callerBoundTransaction { meta -> LibraryFavoriteRows.start(this, meta, command, identity, UndoJournal.now(this)) }
        }
    }

    /** Resolve only; an exact uncertain retry never executes another batch. */
    suspend fun resolve(command: LibraryFavoriteStart): LibraryFavoriteResult {
        val identity = try { command.identity() } catch (_: IllegalArgumentException) { return LibraryFavoriteResult.InvalidCommand }
        return observed(command.operationId) {
            store.assetTransaction { meta -> LibraryFavoriteRows.resolveStart(this,meta,command,identity,UndoJournal.now(this)) }
        }
    }

    /** Resolve only; an exact uncertain retry never executes another batch. */
    suspend fun resolve(command: LibraryFavoriteCommand): LibraryFavoriteResult {
        val identity = try { command.identity() } catch (_: IllegalArgumentException) { return LibraryFavoriteResult.InvalidCommand }
        return observed(command.operationId) {
            store.assetTransaction { meta ->
                if (command.action == LibraryFavoriteAction.Retire)
                    LibraryFavoriteRetirement.resolve(this, meta, command, identity)
                else LibraryFavoriteRows.resolve(this, meta, command, identity, UndoJournal.now(this))
            }
        }
    }

    /** Only a newly admitted explicit Resume/Undo owns this run. Cancel can revoke it between admitted batches. */
    suspend fun execute(command: LibraryFavoriteCommand,
        onAdmitted: (LibraryFavoriteSnapshot) -> Unit = {}): LibraryFavoriteResult {
        val identity = try { command.identity() } catch (_: IllegalArgumentException) { return LibraryFavoriteResult.InvalidCommand }
        if (command.action == LibraryFavoriteAction.Retire) {
            if (!store.libraryFavoriteRunGate.tryLock()) return LibraryFavoriteResult.Busy
            return try { observed(command.operationId) {
                store.callerBoundTransaction { meta ->
                    LibraryFavoriteRows.retire(this, meta, command, identity, UndoJournal.now(this))
                }
            } } finally { store.libraryFavoriteRunGate.unlock() }
        }
        val runs = command.action != LibraryFavoriteAction.Cancel
        // Undo must revoke the old add grant before waiting for its run to release this gate.
        val waits = command.action == LibraryFavoriteAction.Undo
        var locked = false
        if(runs && !waits) {
            if(!store.libraryFavoriteRunGate.tryLock()) return LibraryFavoriteResult.Busy
            locked=true
        }
        try {
            return observed(command.operationId) {
                val admission = store.callerBoundTransaction { meta ->
                    LibraryFavoriteRows.control(this, meta, command, identity, UndoJournal.now(this))
                }
                if (!admission.created || !runs) return@observed admission.result
                var result = admission.result as LibraryFavoriteResult.Recorded
                onAdmitted(result.snapshot)
                if(waits) {
                    store.libraryFavoriteRunGate.lock()
                    locked=true
                    val current=store.assetTransaction { meta ->
                        LibraryFavoriteRows.inspect(this,meta,command.expected.jobId,UndoJournal.now(this))
                    }
                    if(current !is LibraryFavoriteResult.Recorded) return@observed current
                    result=current
                    if(result.snapshot.executionId != command.operationId) return@observed LibraryFavoriteResult.Changed
                }
                while (result.snapshot.executionId == command.operationId) {
                    currentCoroutineContext().ensureActive()
                    val remaining = if(result.snapshot.state==LibraryFavoriteState.UndoPaused)
                        result.snapshot.counts.added-result.snapshot.counts.undoProcessed
                        else result.snapshot.expectedCount-result.snapshot.counts.processed
                    if (!store.libraryCaptureHeadroom(remaining))
                        return@observed LibraryFavoriteResult.Capacity
                    val expected = result.snapshot
                    // Charge only the bounded effects. Admission, Cancel and Undo revocation keep their own lane.
                    val step = LibraryBackgroundWork.run {
                        store.callerBoundTransaction { meta ->
                            LibraryFavoriteRows.step(this, meta, expected, command.operationId, UndoJournal.now(this))
                        }
                    }
                    if (step !is LibraryFavoriteResult.Recorded) return@observed step
                    result = step
                    yield() // Release writer admission before foreground work or the next bounded batch.
                }
                result
            }
        } finally { if (locked) store.libraryFavoriteRunGate.unlock() }
    }

    private suspend fun observed(id: UUID, action: suspend () -> LibraryFavoriteResult): LibraryFavoriteResult {
        currentCoroutineContext().ensureActive()
        return try { action() } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { LibraryFavoriteResult.Unknown(id) }
    }
}
