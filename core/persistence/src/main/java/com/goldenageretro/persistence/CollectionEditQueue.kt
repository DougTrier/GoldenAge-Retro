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
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * The store-owned queue of automatic collection edits (baseline 287; INV-08/89–96/332). Every command is frozen
 * through [LibraryCollectionCommands] before it is admitted to the store's one shared [WriterScheduler], within that
 * worker's 128-item foreground bound; it then runs once, independent of the caller's, an editor's or any screen's
 * job, and its ticket is finished only by the store's actual reply, or as Unknown with the exact attempted command
 * when the write fails or its Durable reply does not acknowledge that command. A dependent edit uses its own field predecessor's actual matching committed revision, or is
 * never asked of the store; nothing is coalesced, replayed, timed or inferred from a later read. Only admitted
 * pending and running tickets are held, never a history.
 */
internal class CollectionEditQueue(
    internal val scheduler: WriterScheduler,
    private val commit: suspend (CollectionCommand) -> CollectionWrite,
    private val reader: suspend (UUID) -> CollectionOneRead,
    private val receipts: suspend (CollectionCommand) -> CollectionWrite.Durable?,
) {
    private val id = UUID.randomUUID()
    private val submission = Any()
    private val active = ConcurrentHashMap<UUID, CollectionEditTicket>()

    /** Queues [plan]; [listener] hears its one outcome on the worker and must be a bounded, non-throwing update. */
    suspend fun submit(plan: CollectionEditPlan,
        listener: ((CollectionEditTicket, CollectionQueueOutcome) -> Unit)? = null): CollectionQueueAdmission {
        val caller = coroutineContext
        caller.ensureActive()
        return enqueue(plan, listener, caller)
    }

    /** Queues exactly [request] again, every field unchanged, for an uncertain or refused outcome. */
    suspend fun retry(request: CollectionCommand, editorId: UUID,
        listener: ((CollectionEditTicket, CollectionQueueOutcome) -> Unit)? = null): CollectionQueueAdmission {
        val caller = coroutineContext
        caller.ensureActive()
        return enqueueRetry(request, editorId, listener, caller)
    }

    /** The collection's stored metadata, read directly; never an acknowledgment. */
    suspend fun read(id: UUID): CollectionOneRead = reader(id)

    /** The committed answer to exactly [request] from its retained receipt, or null. */
    suspend fun receipt(request: CollectionCommand): CollectionWrite.Durable? = receipts(request)

    /** Admitted pending or running edits of this queue. */
    fun activeCount(): Int = active.size

    /** [retry] without suspending, for an owner that admits under its own lock. */
    internal fun enqueueRetry(request: CollectionCommand, editorId: UUID,
        listener: ((CollectionEditTicket, CollectionQueueOutcome) -> Unit)?, caller: CoroutineContext? = null):
        CollectionQueueAdmission = enqueue(CollectionEditPlan(request, editorId,
            CollectionRevisionCondition.At(request.expectedRevision)), listener, caller)

    /**
     * Freezes and checks [plan], then admits it to the shared worker; never suspends. [caller] is checked before
     * freezing and again under the admission lock, immediately before the ticket is owned and handed to the
     * scheduler: a caller cancelled by then admits nothing.
     */
    internal fun enqueue(plan: CollectionEditPlan, listener: ((CollectionEditTicket, CollectionQueueOutcome) -> Unit)?,
        caller: CoroutineContext? = null): CollectionQueueAdmission {
        caller?.ensureActive()
        val refusal = when {
            !shaped(plan) -> CollectionQueueRefusal.Invalid
            !dependable(plan) -> CollectionQueueRefusal.Dependency
            else -> null
        }
        if (refusal != null) return CollectionQueueAdmission.Rejected(refusal)
        return admit(plan, listener, caller)
    }

    /**
     * A valid scalar command whose condition names its own expected revision: At exactly that revision, or After a
     * predecessor with the 0 placeholder. A new collection has no predecessor, so CREATE is only ever At 0.
     */
    private fun shaped(plan: CollectionEditPlan): Boolean {
        val request = plan.request
        if (LibraryCollectionCommands.freeze(request) == null) return false
        return when (val expected = plan.expected) {
            is CollectionRevisionCondition.At -> expected.revision == request.expectedRevision
            is CollectionRevisionCondition.After ->
                request.expectedRevision == 0L && request.action != CollectionAction.CREATE
        }
    }

    /**
     * An After is only this queue's own ticket from the same editor for exactly the same generation, epoch,
     * collection, field and, for membership, game and identity link, under a different operation.
     */
    private fun dependable(plan: CollectionEditPlan): Boolean {
        val ticket = (plan.expected as? CollectionRevisionCondition.After)?.ticket ?: return true
        val before = ticket.request
        val next = plan.request
        val pair = next.action != CollectionAction.MEMBER ||
            before.gameId == next.gameId && before.identityLinkRevision == next.identityLinkRevision
        return ticket.queueId == id && ticket.editorId == plan.editorId && before.generation == next.generation &&
            before.epoch == next.epoch && before.collectionId == next.collectionId && before.action == next.action &&
            before.operationId != next.operationId && pair
    }

    private fun admit(plan: CollectionEditPlan, listener: ((CollectionEditTicket, CollectionQueueOutcome) -> Unit)?,
        caller: CoroutineContext?): CollectionQueueAdmission =
        synchronized(submission) {
            caller?.ensureActive()
            val ticket = CollectionEditTicket(id, plan.editorId, plan.request, listener)
            if (active.putIfAbsent(plan.request.operationId, ticket) != null) {
                return@synchronized CollectionQueueAdmission.Rejected(CollectionQueueRefusal.Invalid)
            }
            when (scheduler.submit(Work(plan.expected, ticket))) {
                null -> CollectionQueueAdmission.Accepted(ticket)
                SchedulerRefusal.Busy -> refused(ticket, CollectionQueueRefusal.Busy)
                SchedulerRefusal.Closed -> refused(ticket, CollectionQueueRefusal.Closed)
                else -> refused(ticket, CollectionQueueRefusal.Invalid)
            }
        }

    private fun refused(ticket: CollectionEditTicket, reason: CollectionQueueRefusal): CollectionQueueAdmission {
        active.remove(ticket.request.operationId, ticket)
        return CollectionQueueAdmission.Rejected(reason)
    }

    /** One admitted edit on the shared worker; it keeps its predecessor only until it has run. */
    private inner class Work(expected: CollectionRevisionCondition,
        private val ticket: CollectionEditTicket) : WriterWork {
        private var expected: CollectionRevisionCondition? = expected
        private var outcome: CollectionQueueOutcome? = null
        private var released = false

        override suspend fun execute() {
            val condition = expected
            expected = null
            outcome = when (condition) {
                is CollectionRevisionCondition.At -> write(ticket.request)
                is CollectionRevisionCondition.After -> condition.ticket.durableRevision()
                    ?.let { write(ticket.request.copy(expectedRevision = it)) }
                    ?: CollectionQueueOutcome(
                        CollectionQueueResult.PredecessorFailed(condition.ticket.request.operationId), null)
                null -> null
            }
        }

        override fun complete() = release(outcome ?: CollectionQueueOutcome(CollectionQueueResult.Unknown, null))

        override fun failed(error: Exception) =
            release(outcome ?: CollectionQueueOutcome(CollectionQueueResult.Unknown, null))

        /**
         * The store's own reply to exactly [request]. A failure, or a Durable reply that does not acknowledge exactly
         * [request], is Unknown for that request: never success and never a dependency grant.
         */
        private suspend fun write(request: CollectionCommand): CollectionQueueOutcome {
            val reply = try {
                commit(request)
            } catch (cancelled: CancellationException) {
                // Keep request for receipt reconciliation while propagating cancellation so WriterScheduler drains.
                outcome = CollectionQueueOutcome(CollectionQueueResult.Unknown, request)
                throw cancelled
            } catch (_: Exception) {
                // A failed write or lost reply is unknown: kept for exact receipt reconciliation.
                return CollectionQueueOutcome(CollectionQueueResult.Unknown, request)
            }
            if (reply is CollectionWrite.Durable && !acknowledges(request, reply)) {
                return CollectionQueueOutcome(CollectionQueueResult.Unknown, request)
            }
            return CollectionQueueOutcome(CollectionQueueResult.Written(reply), request)
        }

        /** Its own operation, a revision past the one it expected, and a retained draft only for a NAME. */
        private fun acknowledges(request: CollectionCommand, reply: CollectionWrite.Durable): Boolean =
            reply.operationId == request.operationId && reply.revision > request.expectedRevision &&
                (reply.outcome != CollectionOutcome.DRAFT_RETAINED || request.action == CollectionAction.NAME)

        /** Gives up this queue's hold on the ticket once, then finishes it for its owner and waiters. */
        private fun release(value: CollectionQueueOutcome) {
            if (released) return
            released = true
            active.remove(ticket.request.operationId, ticket)
            ticket.finish(value)
        }
    }
}
