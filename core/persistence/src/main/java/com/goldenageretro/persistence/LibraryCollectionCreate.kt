/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/**
 * App-facing creation of one user collection (baseline 289; INV-08/89–96/332). The store's current generation and
 * epoch are read once, a single CREATE command expecting revision 0 is frozen with one admission timestamp, and it
 * is admitted only to the process store's own collection queue. No screen writes directly; Accepted means queued,
 * never created. Each new desired collection is its own explicit submission.
 */
object LibraryCollectionCreate {
    suspend fun submit(context: Context, name: String, position: Long, collectionId: UUID = UUID.randomUUID(),
        operationId: UUID = UUID.randomUUID(), editorId: UUID = UUID.randomUUID()): CollectionCreateAdmission =
        guarded {
            admitted(DurableStore.open(context.applicationContext, "goldenage-retro.db"), name, position,
                collectionId, operationId, editorId)
        }

    internal suspend fun forTesting(store: DurableStore, name: String, position: Long,
        collectionId: UUID = UUID.randomUUID(), operationId: UUID = UUID.randomUUID(),
        editorId: UUID = UUID.randomUUID()): CollectionCreateAdmission =
        guarded { admitted(store, name, position, collectionId, operationId, editorId) }

    private suspend fun admitted(store: DurableStore, name: String, position: Long, collectionId: UUID,
        operationId: UUID, editorId: UUID): CollectionCreateAdmission {
        coroutineContext.ensureActive()
        val current = store.snapshot()
        val queue = store.collectionEdits()
        return admit(queue, CollectionCommand(current.generation, current.epoch, operationId, collectionId,
            CollectionAction.CREATE, 0, System.currentTimeMillis(), name = name, position = position), editorId)
    }

    /**
     * Admits exactly [request] to [queue]: a well-formed CREATE at revision 0, with no predecessor. The handle exists
     * before admission so the worker's single callback can never precede it.
     */
    internal suspend fun admit(queue: CollectionEditQueue, request: CollectionCommand,
        editorId: UUID): CollectionCreateAdmission {
        if (request.action != CollectionAction.CREATE || LibraryCollectionCommands.freeze(request) == null) {
            return CollectionCreateAdmission.Refused(CollectionCreateRefusal.INVALID)
        }
        val handle = LibraryCollectionCreateHandle(queue, request, editorId)
        return when (val admission = queue.submit(CollectionEditPlan(request, editorId,
            CollectionRevisionCondition.At(0)), handle::finished)) {
            is CollectionQueueAdmission.Accepted -> CollectionCreateAdmission.Accepted(handle)
            is CollectionQueueAdmission.Rejected -> CollectionCreateAdmission.Refused(refusal(admission.reason))
        }
    }

    internal fun refusal(reason: CollectionQueueRefusal): CollectionCreateRefusal = when (reason) {
        CollectionQueueRefusal.Busy -> CollectionCreateRefusal.BUSY
        CollectionQueueRefusal.Closed -> CollectionCreateRefusal.CLOSED
        CollectionQueueRefusal.Invalid, CollectionQueueRefusal.Dependency -> CollectionCreateRefusal.INVALID
    }

    /** Store availability failures are refusals; cancellation is never converted into a product result. */
    private suspend fun guarded(block: suspend () -> CollectionCreateAdmission): CollectionCreateAdmission = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: DatabaseRecoveryRequired) {
        CollectionCreateAdmission.Refused(CollectionCreateRefusal.RECOVERY_REQUIRED)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalStateException) {
        CollectionCreateAdmission.Refused(CollectionCreateRefusal.CLOSED)
    } catch (_: Exception) {
        CollectionCreateAdmission.Refused(CollectionCreateRefusal.STORAGE)
    }
}

/**
 * One admitted CREATE of the exact [request]. The store's worker owns the write: abandoning [await] or the [state]
 * observer never cancels it. A result is Written only with the store's own reply to this command; a Durable reply
 * counts only as this operation's APPLIED revision. Unknown is resolved only by this command's retained [receipt] or
 * an explicit [retry] of the identical command, never by reading the current collection.
 */
class LibraryCollectionCreateHandle internal constructor(private val queue: CollectionEditQueue,
    val request: CollectionCommand, private val editorId: UUID) {
    private val lock = Any()
    private val value = MutableStateFlow<CollectionCreateState>(CollectionCreateState.Pending)
    val state: StateFlow<CollectionCreateState> = value.asStateFlow()

    /** The finished result; cancelling this wait leaves the admitted write running. */
    suspend fun await(): CollectionCreateOutcome =
        (state.first { it is CollectionCreateState.Finished } as CollectionCreateState.Finished).result

    /**
     * This exact command's retained committed receipt, or null when none could be verified (absent, unreadable or
     * not this operation's APPLIED revision); null never proves the CREATE did not commit. A verified receipt settles
     * a pending or uncertain handle as Written.
     */
    suspend fun receipt(): CollectionWrite.Durable? {
        val found = try {
            queue.receipt(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val proven = found?.takeIf(::acknowledges) ?: return null
        synchronized(lock) {
            val current = value.value
            if (current is CollectionCreateState.Pending ||
                current == CollectionCreateState.Finished(CollectionCreateOutcome.Unknown)) {
                value.value = CollectionCreateState.Finished(CollectionCreateOutcome.Written(proven))
            }
        }
        return proven
    }

    /** Admits the identical command again as a new handle; nothing is reconstructed from current data. */
    suspend fun retry(): CollectionCreateAdmission {
        coroutineContext.ensureActive()
        val handle = LibraryCollectionCreateHandle(queue, request, editorId)
        return when (val admission = queue.retry(request, editorId, handle::finished)) {
            is CollectionQueueAdmission.Accepted -> CollectionCreateAdmission.Accepted(handle)
            is CollectionQueueAdmission.Rejected ->
                CollectionCreateAdmission.Refused(LibraryCollectionCreate.refusal(admission.reason))
        }
    }

    /** The worker's one bounded callback; it never replaces a durability already proven by a verified receipt. */
    internal fun finished(@Suppress("UNUSED_PARAMETER") ticket: CollectionEditTicket, done: CollectionQueueOutcome) {
        val result = outcome(done)
        synchronized(lock) {
            val proven = (value.value as? CollectionCreateState.Finished)?.result
            if (proven is CollectionCreateOutcome.Written && proven.write is CollectionWrite.Durable) return
            value.value = CollectionCreateState.Finished(result)
        }
    }

    private fun outcome(done: CollectionQueueOutcome): CollectionCreateOutcome {
        if (done.request != request) return CollectionCreateOutcome.Unknown
        val written = done.result as? CollectionQueueResult.Written ?: return CollectionCreateOutcome.Unknown
        val write = written.write
        if (write is CollectionWrite.Durable && !acknowledges(write)) return CollectionCreateOutcome.Unknown
        return CollectionCreateOutcome.Written(write)
    }

    private fun acknowledges(write: CollectionWrite.Durable): Boolean = write.operationId == request.operationId &&
        write.revision > request.expectedRevision && write.outcome == CollectionOutcome.APPLIED
}
