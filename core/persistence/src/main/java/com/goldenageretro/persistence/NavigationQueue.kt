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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.coroutines.coroutineContext

internal sealed interface NavigationRevision {
    data class At(val revision: Long) : NavigationRevision
    data class After(val ticket: NavigationTicket) : NavigationRevision
}
internal data class NavigationPlan(val generation: UUID, val epoch: Long, val operationId: UUID,
    val expected: NavigationRevision, val payload: NavigationPayload? = null,
    val action: NavigationAction = NavigationAction.Put, val cadence: CheckpointCadence = CheckpointCadence.Immediate)
internal data class NavigationObservation(val snapshot: NavigationRead, val refreshFailed: Boolean = false)
internal data class NavigationOutcome(val result: NavigationResult, val command: NavigationCommand?, val snapshot: NavigationRead?)
internal sealed interface NavigationTicketState {
    data object Pending : NavigationTicketState
    data class Finished(val outcome: NavigationOutcome) : NavigationTicketState
}
internal class NavigationHandle internal constructor(internal val queueId: UUID, internal val registration: CheckpointRegistration,
    val origin: UUID, initial: NavigationRead) {
    val slot: NavigationSlot get() = registration.slot
    internal val observation = MutableStateFlow(NavigationObservation(initial))
    val current: StateFlow<NavigationObservation> = observation.asStateFlow()
    val restoration: StateFlow<RestorationObservation> = registration.restoration.current
    fun invalidateRestoration() { registration.restoration.invalidate() }
}
internal class NavigationTicket internal constructor(internal val handle: NavigationHandle,
    val generation: UUID, val epoch: Long, val operationId: UUID, val action: NavigationAction,
    val desired: NavigationPayload?) {
    private val completion = CompletableDeferred<NavigationOutcome>()
    private val state = MutableStateFlow<NavigationTicketState>(NavigationTicketState.Pending)
    val current: StateFlow<NavigationTicketState> = state.asStateFlow()
    val outcome: NavigationOutcome? get() = (state.value as? NavigationTicketState.Finished)?.outcome
    suspend fun await(): NavigationOutcome = completion.await()
    internal fun finish(value: NavigationOutcome) { state.value = NavigationTicketState.Finished(value); completion.complete(value) }
    internal fun durableRevision(): Long? = (outcome?.result as? NavigationResult.Durable)
        ?.takeIf { it.operationId == operationId && action == NavigationAction.Put }?.revision
}
internal sealed interface NavigationOpen {
    data class Opened(val handle: NavigationHandle) : NavigationOpen
    data class Rejected(val reason: NavigationResult) : NavigationOpen
}
internal sealed interface NavigationAdmission {
    data class Accepted(val ticket: NavigationTicket) : NavigationAdmission
    data class Rejected(val reason: NavigationResult) : NavigationAdmission
}

/** Typed navigation lane; all I/O uses the same worker as foreground edits. */
internal class NavigationQueue(private val scheduler: WriterScheduler,
    private val commit: suspend (NavigationCommand) -> NavigationResult,
    private val read: suspend (NavigationSlot) -> NavigationRead) {
    /** Whether this captured lane is closing, as observed by its synchronized writer; never write authority. */
    val closing: Boolean get() = scheduler.load().closing

    private val id = UUID.randomUUID()
    private val submission = Any()
    // Only accepted/running work plus at most one serialized admission candidate, never receipt history.
    private val active = ConcurrentHashMap<UUID, NavigationTicket>()

    suspend fun open(slot: NavigationSlot, origin: UUID): NavigationOpen {
        coroutineContext.ensureActive()
        val registered = scheduler.register(slot)
        if (registered is RegistrationResult.Rejected) return NavigationOpen.Rejected(registered.reason.result())
        val registration = (registered as RegistrationResult.Registered).registration
        return try {
            val initial = read(slot)
            if (!registration.restoration.bind(initial) || scheduler.load().closing) {
                scheduler.unregister(registration)
                NavigationOpen.Rejected(NavigationResult.Closed)
            } else NavigationOpen.Opened(NavigationHandle(id, registration, origin, initial))
        } catch (error: Exception) {
            scheduler.unregister(registration)
            coroutineContext.ensureActive()
            NavigationOpen.Rejected(if (error is DatabaseRecoveryRequired) NavigationResult.RecoveryRequired else NavigationResult.OutcomeUnknown)
        }
    }

    fun release(handle: NavigationHandle): NavigationResult? =
        if (handle.queueId != id) NavigationResult.Invalid else scheduler.unregister(handle.registration)?.result()

    /** Captures the bound source and starts its request atomically, without trusting a UI snapshot. */
    suspend fun restore(handle: NavigationHandle, availability: NavigationAvailability,
        usablePanes: Set<NavigationPane> = NavigationPane.entries.toSet(), preferredPane: NavigationPane = NavigationPane.Manual): RestorationOutcome {
        coroutineContext.ensureActive()
        if (handle.queueId != id) return RestorationOutcome.Superseded
        return NavigationResolver.restoreBound(handle.registration.restoration, availability, usablePanes, preferredPane)
    }

    suspend fun submit(handle: NavigationHandle, plan: NavigationPlan): NavigationAdmission {
        coroutineContext.ensureActive()
        if (handle.queueId != id || !valid(handle, plan)) return NavigationAdmission.Rejected(NavigationResult.Invalid)
        return enqueue(handle, plan, false)
    }

    /** Explicit uncertain-outcome reconciliation: never changes any command field or permits coalescing. */
    suspend fun retry(handle: NavigationHandle, command: NavigationCommand): NavigationAdmission {
        coroutineContext.ensureActive()
        if (handle.queueId != id || handle.slot != command.slot) return NavigationAdmission.Rejected(NavigationResult.Invalid)
        try { command.digest() } catch (_: IllegalArgumentException) { return NavigationAdmission.Rejected(NavigationResult.Invalid) }
        return enqueue(handle, NavigationPlan(command.generation, command.epoch, command.operationId,
            NavigationRevision.At(command.expectedRevision), command.payload, command.action), true)
    }

    private fun valid(handle: NavigationHandle, plan: NavigationPlan): Boolean {
        val revision = when (val expected = plan.expected) {
            is NavigationRevision.At -> expected.revision
            is NavigationRevision.After -> {
                val t = expected.ticket
                if (t.handle !== handle || t.generation != plan.generation || t.epoch != plan.epoch ||
                    t.action != NavigationAction.Put || t.operationId == plan.operationId) return false
                1L // Validate payload/action now; the exact successful predecessor revision is bound at execution.
            }
        }
        return try {
            NavigationCommand(plan.generation, plan.epoch, plan.operationId, handle.slot, revision, plan.action, plan.payload).digest()
            true
        } catch (_: IllegalArgumentException) { false }
    }

    private fun enqueue(handle: NavigationHandle, plan: NavigationPlan, replay: Boolean): NavigationAdmission = synchronized(submission) {
        val ticket = NavigationTicket(handle, plan.generation, plan.epoch, plan.operationId, plan.action, plan.payload)
        if (active.putIfAbsent(plan.operationId, ticket) != null) return@synchronized NavigationAdmission.Rejected(NavigationResult.Invalid)
        val work = Work(handle, plan, ticket, replay)
        val refusal = scheduler.submit(handle.registration, work)
        if (refusal != null) {
            active.remove(plan.operationId, ticket)
            NavigationAdmission.Rejected(refusal.result())
        } else NavigationAdmission.Accepted(ticket)
    }

    private inner class Work(val handle: NavigationHandle, val plan: NavigationPlan, val ticket: NavigationTicket,
        val replay: Boolean) : CheckpointWork {
        private var expected = plan.expected
        private var command: NavigationCommand? = null
        private var result: NavigationResult? = null
        private var outcome: NavigationOutcome? = null
        override val cadence = if (plan.action == NavigationAction.Forget || replay) CheckpointCadence.Immediate else plan.cadence
        override fun mayReplace(previous: CheckpointWork): Boolean {
            if (previous !is NavigationQueue.Work || previous.handle !== handle || replay || previous.replay ||
                plan.action != NavigationAction.Put || previous.plan.action != NavigationAction.Put ||
                plan.generation != previous.plan.generation || plan.epoch != previous.plan.epoch ||
                (expected as? NavigationRevision.After)?.ticket !== previous.ticket) return false
            expected = previous.expected // Collapse only the explicitly superseded pending node.
            return true
        }
        override fun superseded(by: CheckpointWork) {
            val replacement = by as NavigationQueue.Work
            finish(NavigationOutcome(NavigationResult.Coalesced(replacement.ticket.operationId), null, null))
        }
        override suspend fun execute() {
            val revision = when (val base = expected) {
                is NavigationRevision.At -> base.revision
                is NavigationRevision.After -> base.ticket.durableRevision() ?: run {
                    result = NavigationResult.PredecessorFailed(base.ticket.operationId)
                    outcome = NavigationOutcome(requireNotNull(result), null, fresh(handle))
                    return
                }
            }
            command = NavigationCommand(plan.generation, plan.epoch, plan.operationId, handle.slot, revision, plan.action, plan.payload)
            result = try {
                commit(requireNotNull(command))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                NavigationResult.OutcomeUnknown
            }
            (result as? NavigationResult.Durable)?.let { handle.registration.restoration.committed(it.revision) }
            outcome = NavigationOutcome(requireNotNull(result), command, fresh(handle))
        }
        override fun complete() { finish(checkNotNull(outcome)) }
        override fun failed(error: Exception) { finish(NavigationOutcome(result ?: NavigationResult.OutcomeUnknown, command, null)) }
        private fun finish(value: NavigationOutcome) {
            active.remove(ticket.operationId, ticket)
            ticket.finish(value)
        }
    }

    private suspend fun fresh(handle: NavigationHandle): NavigationRead? {
        val value = try {
            read(handle.slot)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            handle.observation.value = handle.observation.value.copy(refreshFailed = true)
            return null
        }
        val previous = handle.current.value.snapshot
        if (value.status.generation != previous.status.generation || value.status.revision >= previous.status.revision) {
            handle.registration.restoration.bind(value)
            handle.observation.value = NavigationObservation(value)
        }
        return value
    }

    private fun SchedulerRefusal.result(): NavigationResult = when (this) {
        SchedulerRefusal.Closed -> NavigationResult.Closed
        SchedulerRefusal.Busy -> NavigationResult.Busy
        SchedulerRefusal.CannotReplace -> NavigationResult.CannotReplace
        SchedulerRefusal.InvalidRegistration -> NavigationResult.Invalid
    }
}
