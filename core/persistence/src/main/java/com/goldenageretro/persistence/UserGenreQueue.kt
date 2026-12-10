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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * The store-owned queue of user genre edits (baseline 134; INV-08/09/89–96/166/332). Every edit is validated and
 * its genres frozen before it is admitted to the store's one shared [WriterScheduler], within that worker's 128-item
 * foreground bound; it then runs once, independent of the caller's or any screen's job, and its ticket is finished
 * only by the store's actual reply, refusal or error. A dependent edit uses its predecessor's actual committed
 * revision, or is refused without being written; nothing is coalesced, replayed or guessed from a stored value. Only
 * accepted and running tickets are held, never a history.
 */
internal class UserGenreQueue(
    internal val scheduler: WriterScheduler,
    private val commit: suspend (UserGenreRequest) -> UserGenreWrite,
    private val reader: suspend (UUID) -> UserGenreRead,
    private val receipts: suspend (UserGenreRequest) -> UserGenreWrite.Durable?,
) {
    private val id = UUID.randomUUID()
    private val submission = Any()
    private val active = ConcurrentHashMap<UUID, UserGenreTicket>()

    /** Queues [plan]; [listener] hears its one outcome on the worker and must be a bounded, non-throwing update. */
    suspend fun submit(plan: UserGenrePlan,
        listener: ((UserGenreTicket, UserGenreQueueOutcome) -> Unit)? = null): UserGenreAdmission {
        val caller = coroutineContext
        caller.ensureActive()
        return enqueue(plan, listener, caller)
    }

    /** Queues exactly [request] again, every field unchanged, for an uncertain or refused outcome. */
    suspend fun retry(request: UserGenreRequest, editorId: UUID,
        listener: ((UserGenreTicket, UserGenreQueueOutcome) -> Unit)? = null): UserGenreAdmission {
        val caller = coroutineContext
        caller.ensureActive()
        return enqueueRetry(request, editorId, listener, caller)
    }

    /** The game's stored choice, read directly. */
    suspend fun read(gameId: UUID): UserGenreRead = reader(gameId)

    /** The committed answer to exactly [request] from its retained receipt, or null. */
    suspend fun receipt(request: UserGenreRequest): UserGenreWrite.Durable? = receipts(request)

    /** Accepted or running edits of this queue. */
    fun activeCount(): Int = active.size

    /** [retry] without suspending, for an owner that admits under its own lock. */
    internal fun enqueueRetry(request: UserGenreRequest, editorId: UUID,
        listener: ((UserGenreTicket, UserGenreQueueOutcome) -> Unit)?, caller: CoroutineContext? = null):
        UserGenreAdmission = enqueue(request.plan(editorId), listener, caller)

    /**
     * Validates and freezes [plan], then admits it to the shared worker; never suspends. Reading the caller's genres
     * can take a while, so [caller] is checked again once they are frozen: a caller cancelled by then admits nothing.
     */
    internal fun enqueue(plan: UserGenrePlan, listener: ((UserGenreTicket, UserGenreQueueOutcome) -> Unit)?,
        caller: CoroutineContext? = null): UserGenreAdmission {
        val frozen = UserGameGenreCommands.freeze(plan.request((plan.expected as? GenreRevisionCondition.At)?.revision
            ?: 0, plan.genreIds))
        val refusal = when {
            frozen == null -> UserGenreQueueRefusal.Invalid
            !dependable(plan) -> UserGenreQueueRefusal.Dependency
            else -> null
        }
        return if (refusal != null || frozen == null) {
            UserGenreAdmission.Rejected(refusal ?: UserGenreQueueRefusal.Invalid)
        } else {
            caller?.ensureActive()
            admit(plan, frozen.genreIds, listener)
        }
    }

    private fun admit(plan: UserGenrePlan, ids: List<String>?,
        listener: ((UserGenreTicket, UserGenreQueueOutcome) -> Unit)?): UserGenreAdmission = synchronized(submission) {
        val ticket = UserGenreTicket(id, plan.generation, plan.epoch, plan.operationId, plan.gameId,
            plan.identityLinkRevision, plan.editorId, ids, listener)
        if (active.putIfAbsent(plan.operationId, ticket) != null) {
            return@synchronized UserGenreAdmission.Rejected(UserGenreQueueRefusal.Invalid)
        }
        when (scheduler.submit(Work(plan, ids, ticket))) {
            null -> UserGenreAdmission.Accepted(ticket)
            SchedulerRefusal.Busy -> refused(ticket, UserGenreQueueRefusal.Busy)
            SchedulerRefusal.Closed -> refused(ticket, UserGenreQueueRefusal.Closed)
            else -> refused(ticket, UserGenreQueueRefusal.Invalid)
        }
    }

    private fun refused(ticket: UserGenreTicket, reason: UserGenreQueueRefusal): UserGenreAdmission {
        active.remove(ticket.operationId, ticket)
        return UserGenreAdmission.Rejected(reason)
    }

    /** An [GenreRevisionCondition.After] is only this queue's own ticket for exactly the same authority. */
    private fun dependable(plan: UserGenrePlan): Boolean {
        val ticket = (plan.expected as? GenreRevisionCondition.After)?.ticket ?: return true
        return ticket.queueId == id && ticket.generation == plan.generation && ticket.epoch == plan.epoch &&
            ticket.gameId == plan.gameId && ticket.identityLinkRevision == plan.identityLinkRevision &&
            ticket.editorId == plan.editorId && ticket.operationId != plan.operationId
    }

    /** One accepted edit on the shared worker; it keeps its predecessor only until it has run. */
    private inner class Work(plan: UserGenrePlan, private val ids: List<String>?,
        private val ticket: UserGenreTicket) : WriterWork {
        private val base = plan.copy(expected = GenreRevisionCondition.At(0), genreIds = ids)
        private var expected: GenreRevisionCondition? = plan.expected
        private var outcome: UserGenreQueueOutcome? = null

        override suspend fun execute() {
            val condition = expected
            expected = null
            val revision = when (condition) {
                is GenreRevisionCondition.At -> condition.revision
                is GenreRevisionCondition.After -> condition.ticket.durableRevision()
                null -> null
            }
            val predecessor = (condition as? GenreRevisionCondition.After)?.ticket?.operationId
            outcome = if (revision == null) {
                UserGenreQueueOutcome(UserGenreQueueResult.PredecessorFailed(checkNotNull(predecessor)), null)
            } else {
                write(base.request(revision, ids))
            }
        }

        override fun complete() = finish(checkNotNull(outcome))

        override fun failed(error: Exception) =
            finish(outcome ?: UserGenreQueueOutcome(UserGenreQueueResult.Unknown, null))

        private suspend fun write(request: UserGenreRequest): UserGenreQueueOutcome = try {
            UserGenreQueueOutcome(UserGenreQueueResult.Written(commit(request)), request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed write or lost reply is unknown: never success, never guessed.
            UserGenreQueueOutcome(UserGenreQueueResult.Unknown, request)
        }

        private fun finish(value: UserGenreQueueOutcome) {
            active.remove(ticket.operationId, ticket)
            ticket.finish(value)
        }
    }
}

/** This plan as the store request expecting [revision], with [ids] as its genres. */
private fun UserGenrePlan.request(revision: Long, ids: Collection<String>?) = UserGenreRequest(generation, epoch,
    operationId, gameId, identityLinkRevision, revision, catalogVersion, ids, committedAtMillis)

/** [this] exact request as a plan expecting its own revision. */
private fun UserGenreRequest.plan(editorId: UUID) = UserGenrePlan(generation, epoch, operationId, gameId,
    identityLinkRevision, editorId, GenreRevisionCondition.At(expectedGenreRevision), catalogVersion, genreIds,
    committedAtMillis)
