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
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Automatic membership of one canonical game, at one identity link, in one collection (baseline 289;
 * INV-08/89–96/332/370). Every desired change is frozen into one exact MEMBER command and admitted to the store's
 * collection queue; there is no Save step, scheduler or history of its own. A change made while an earlier one is
 * unsettled depends on that exact ticket of this editor, pair and link, so it is never written unless its
 * predecessor's matching committed revision exists. Completions advance only proven durable evidence and never
 * replace a newer desired value. Uncertainty is resolved only by an explicit [retry] of the exact attempted command;
 * [refresh] reads the pair but never acknowledges an intent. [close] detaches this view; admitted work completes.
 */
class LibraryCollectionMemberEditor internal constructor(private val queue: CollectionEditQueue,
    initial: CollectionMemberSnapshot, private val reader: suspend () -> CollectionMemberRead,
    editorId: UUID = UUID.randomUUID(), private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Any()

    val identity = CollectionMemberEditorIdentity(initial.stamp.generation, initial.stamp.epoch,
        initial.collectionId, initial.gameId, initial.identityLinkRevision, editorId)

    private var closed = false
    private var publication = 1L
    private var outstanding = 0L
    private var desired = initial.present
    private var durable = initial.present
    private var pairRevision = initial.pairRevision
    /** The exact command [retry] replays: the latest attempted one, or the failed root its dependents waited on. */
    private var retryable: CollectionCommand? = null
    /** The most recent attempted command that did not commit, in worker order; a dependent's failure inherits it. */
    private var blocker: CollectionCommand? = null
    private var latest: CollectionEditTicket? = null
    private var settled: CollectionEditTicket? = null
    private var failure: CollectionEditorFailure? = null

    private val view = MutableStateFlow(CollectionMemberEditorView(identity, desired, durable, pairRevision,
        CollectionEditorStatus.KEPT, null, publication))
    val state: StateFlow<CollectionMemberEditorView> = view.asStateFlow()

    /** Records [present] as the desired membership and admits its exact MEMBER command. */
    suspend fun setPresent(present: Boolean): CollectionEditorEdit {
        val caller = coroutineContext
        caller.ensureActive()
        return synchronized(lock) {
            caller.ensureActive()
            if (closed) return CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED)
            if (!headroom(2)) return CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED)
            val predecessor = latest?.takeIf { it !== settled }
            val command = command(present, if (predecessor == null) pairRevision else 0L)
            val expected = if (predecessor == null) CollectionRevisionCondition.At(pairRevision)
                else CollectionRevisionCondition.After(predecessor)
            when (val admission = queue.enqueue(CollectionEditPlan(command, identity.editorId, expected),
                ::finished, caller)) {
                is CollectionQueueAdmission.Accepted -> {
                    outstanding++
                    desired = present
                    retryable = command
                    latest = admission.ticket
                    failure = null
                    publish()
                    CollectionEditorEdit.Accepted
                }
                is CollectionQueueAdmission.Rejected -> {
                    desired = present
                    // A placeholder dependent command was never runnable on its own, so it is not kept for retry.
                    retryable = if (predecessor == null) command else null
                    failure = refusal(admission.reason)
                    if (headroom(1)) publish()
                    CollectionEditorEdit.Refused(refusal(admission.reason))
                }
            }
        }
    }

    /** Admits the exact shown failed command again, its expected revision and every field unchanged. */
    suspend fun retry(): CollectionEditorEdit {
        val caller = coroutineContext
        caller.ensureActive()
        return synchronized(lock) {
            caller.ensureActive()
            if (closed) return CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED)
            if (!headroom(2)) return CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED)
            val command = retryable
            when {
                pending() || command == null -> CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID)
                failure == null && desired == durable -> CollectionEditorEdit.Refused(CollectionEditorFailure.CONFLICT)
                else -> when (val admission = queue.enqueueRetry(command, identity.editorId, ::finished, caller)) {
                    is CollectionQueueAdmission.Accepted -> {
                        outstanding++
                        latest = admission.ticket
                        failure = null
                        publish()
                        CollectionEditorEdit.Accepted
                    }
                    is CollectionQueueAdmission.Rejected -> {
                        failure = refusal(admission.reason)
                        if (headroom(1)) publish()
                        CollectionEditorEdit.Refused(refusal(admission.reason))
                    }
                }
            }
        }
    }

    /**
     * Reads the strict current pair and advances the durable base monotonically. It keeps unsaved desired input and
     * every failure: a stored value never acknowledges an uncertain or unexecuted intent. A different generation,
     * epoch, collection, game or link, an older revision or a contradictory equal revision is CHANGED.
     */
    suspend fun refresh(): CollectionMemberUnavailable? {
        val caller = coroutineContext
        caller.ensureActive()
        val read = reader()
        caller.ensureActive()
        return synchronized(lock) {
            if (closed) return CollectionMemberUnavailable.CLOSED
            val current = when (read) {
                is CollectionMemberRead.Refused -> return read.reason
                is CollectionMemberRead.Ready -> read.snapshot
            }
            if (current.stamp.generation != identity.generation || current.stamp.epoch != identity.epoch ||
                current.collectionId != identity.collectionId || current.gameId != identity.gameId ||
                current.identityLinkRevision != identity.identityLinkRevision ||
                current.pairRevision < pairRevision ||
                current.pairRevision == pairRevision && current.present != durable) {
                return CollectionMemberUnavailable.CHANGED
            }
            if (current.pairRevision > pairRevision) {
                if (!headroom(1)) return CollectionMemberUnavailable.STORAGE
                val kept = status() == CollectionEditorStatus.KEPT
                pairRevision = current.pairRevision
                durable = current.present
                if (kept) desired = current.present
                publish()
            }
            null
        }
    }

    /** Refuses further calls and stops publishing; admitted queue work still completes on the store. */
    fun close() = synchronized(lock) { closed = true }

    private fun command(present: Boolean, expected: Long) = CollectionCommand(identity.generation, identity.epoch,
        UUID.randomUUID(), identity.collectionId, CollectionAction.MEMBER, expected, now(),
        gameId = identity.gameId, identityLinkRevision = identity.identityLinkRevision, present = present)

    /** The worker's one bounded callback for each admitted ticket of this editor. */
    private fun finished(ticket: CollectionEditTicket, done: CollectionQueueOutcome) = synchronized(lock) {
        if (outstanding > 0) outstanding--
        val actual = done.request?.takeIf { attempted(ticket.request, it) }
        val write = (done.result as? CollectionQueueResult.Written)?.write
        val proven = (write as? CollectionWrite.Durable)?.takeIf { actual != null && acknowledges(actual, it) }
        when {
            proven != null -> {
                blocker = null
                if (proven.revision > pairRevision) {
                    pairRevision = proven.revision
                    durable = requireNotNull(actual).present == true
                }
            }
            actual != null -> blocker = actual
        }
        if (ticket === latest) {
            settled = ticket
            settleLatest(ticket, done, actual, write, proven)
        }
        publish()
    }

    /** Only the latest ticket decides this editor's failure and retry command; earlier ones add durable evidence. */
    private fun settleLatest(ticket: CollectionEditTicket, done: CollectionQueueOutcome, actual: CollectionCommand?,
        write: CollectionWrite?, proven: CollectionWrite.Durable?) {
        when (done.result) {
            is CollectionQueueResult.PredecessorFailed -> {
                retryable = blocker
                failure = CollectionEditorFailure.DEPENDENCY
            }
            CollectionQueueResult.Unknown -> {
                retryable = actual
                failure = CollectionEditorFailure.UNKNOWN
            }
            is CollectionQueueResult.Written -> {
                retryable = actual
                failure = when {
                    actual == null -> CollectionEditorFailure.INVALID_ACKNOWLEDGMENT
                    write is CollectionWrite.Durable && proven == null -> CollectionEditorFailure.INVALID_ACKNOWLEDGMENT
                    write !is CollectionWrite.Durable -> writeFailure(requireNotNull(write))
                    proven != null && proven.revision == pairRevision && actual.present != durable ->
                        CollectionEditorFailure.CONFLICT
                    // A durable replay of an earlier root leaves this editor's newer desired value unexecuted.
                    actual.present != desired -> CollectionEditorFailure.DEPENDENCY
                    else -> null
                }
            }
        }
    }

    /** The command the writer actually received for [planned]: identical except a resolved dependency revision. */
    private fun attempted(planned: CollectionCommand, actual: CollectionCommand): Boolean =
        actual.copy(expectedRevision = planned.expectedRevision) == planned &&
            (planned.expectedRevision == 0L && actual.expectedRevision >= 0L ||
                actual.expectedRevision == planned.expectedRevision)

    private fun acknowledges(actual: CollectionCommand, write: CollectionWrite.Durable): Boolean =
        write.operationId == actual.operationId && write.revision > actual.expectedRevision &&
            write.outcome == CollectionOutcome.APPLIED

    private fun pending(): Boolean = latest != null && latest !== settled

    private fun status(): CollectionEditorStatus = when {
        failure != null -> CollectionEditorStatus.FAILED
        pending() -> CollectionEditorStatus.PENDING
        desired != durable -> CollectionEditorStatus.FAILED
        else -> CollectionEditorStatus.KEPT
    }

    private fun shownFailure(): CollectionEditorFailure? = failure
        ?: if (status() == CollectionEditorStatus.FAILED) CollectionEditorFailure.UNKNOWN else null

    /** Room for [emissions] more publications beyond every callback still owed one. */
    private fun headroom(emissions: Long): Boolean = Long.MAX_VALUE - publication >= outstanding + emissions

    private fun publish() {
        if (closed || publication == Long.MAX_VALUE) return
        publication++
        view.value = CollectionMemberEditorView(identity, desired, durable, pairRevision, status(), shownFailure(),
            publication)
    }

    private fun refusal(reason: CollectionQueueRefusal): CollectionEditorFailure = when (reason) {
        CollectionQueueRefusal.Invalid -> CollectionEditorFailure.INVALID
        CollectionQueueRefusal.Dependency -> CollectionEditorFailure.DEPENDENCY
        CollectionQueueRefusal.Busy -> CollectionEditorFailure.BUSY
        CollectionQueueRefusal.Closed -> CollectionEditorFailure.CLOSED
    }

    /** The existing metadata editor's mapping of a store refusal, unchanged. */
    private fun writeFailure(write: CollectionWrite): CollectionEditorFailure = when (write) {
        is CollectionWrite.Conflict -> CollectionEditorFailure.CONFLICT
        CollectionWrite.Inactive -> CollectionEditorFailure.INACTIVE
        CollectionWrite.InvalidCommand -> CollectionEditorFailure.INVALID
        CollectionWrite.OperationIdReused -> CollectionEditorFailure.OPERATION_REUSED
        CollectionWrite.WrongGeneration -> CollectionEditorFailure.WRONG_GENERATION
        CollectionWrite.OutcomeExpired -> CollectionEditorFailure.EXPIRED
        CollectionWrite.Capacity -> CollectionEditorFailure.CAPACITY
        CollectionWrite.RevisionExhausted -> CollectionEditorFailure.REVISION_EXHAUSTED
        CollectionWrite.Changed -> CollectionEditorFailure.CONFLICT
        CollectionWrite.IdentityChanged -> CollectionEditorFailure.INVALID
        CollectionWrite.NotPublished -> CollectionEditorFailure.INVALID
        CollectionWrite.NotFound -> CollectionEditorFailure.NOT_FOUND
        is CollectionWrite.Durable -> CollectionEditorFailure.UNKNOWN
    }
}
