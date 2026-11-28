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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Exact field revision, or the committed result of this queue's preceding edit to that same field. */
internal sealed interface CollectionRevisionCondition {
    data class At(val revision: Long) : CollectionRevisionCondition
    data class After(val ticket: CollectionEditTicket) : CollectionRevisionCondition
}

/** Immutable command intent; an After plan uses expectedRevision=0 until its predecessor really commits. */
internal data class CollectionEditPlan(val request: CollectionCommand, val editorId: UUID,
    val expected: CollectionRevisionCondition)

internal sealed interface CollectionQueueResult {
    data class Written(val write: CollectionWrite) : CollectionQueueResult
    data object Unknown : CollectionQueueResult
    data class PredecessorFailed(val operationId: UUID) : CollectionQueueResult
}

/** The exact command asked of the writer, absent when its prerequisite prevented any submission. */
internal data class CollectionQueueOutcome(val result: CollectionQueueResult, val request: CollectionCommand?)

internal sealed interface CollectionTicketState {
    data object Pending : CollectionTicketState
    data class Finished(val outcome: CollectionQueueOutcome) : CollectionTicketState
}

internal enum class CollectionQueueRefusal { Invalid, Dependency, Busy, Closed }
internal sealed interface CollectionQueueAdmission {
    data class Accepted(val ticket: CollectionEditTicket) : CollectionQueueAdmission
    data class Rejected(val reason: CollectionQueueRefusal) : CollectionQueueAdmission
}

/** Store-owned accepted work; cancelling its observer or waiter does not cancel the write. */
internal class CollectionEditTicket internal constructor(internal val queueId: UUID,
    val editorId: UUID, val request: CollectionCommand,
    listener: ((CollectionEditTicket, CollectionQueueOutcome) -> Unit)?) {
    @Volatile private var listener = listener
    private val completion = CompletableDeferred<CollectionQueueOutcome>()
    private val value = MutableStateFlow<CollectionTicketState>(CollectionTicketState.Pending)
    val state: StateFlow<CollectionTicketState> = value.asStateFlow()
    val outcome: CollectionQueueOutcome? get() = (value.value as? CollectionTicketState.Finished)?.outcome
    suspend fun await(): CollectionQueueOutcome = completion.await()

    /** A predecessor can authorize only its actual matching committed receipt and command field. */
    internal fun durableRevision(): Long? {
        val done = outcome ?: return null
        val actual = done.request ?: return null
        val write = (done.result as? CollectionQueueResult.Written)?.write as? CollectionWrite.Durable ?: return null
        if (actual.copy(expectedRevision = request.expectedRevision) != request ||
            write.operationId != actual.operationId ||
            write.revision <= actual.expectedRevision ||
            write.outcome == CollectionOutcome.DRAFT_RETAINED && actual.action != CollectionAction.NAME) return null
        return write.revision
    }

    /** A bounded nonthrowing owner callback runs once; the queue does not retain completed ticket history. */
    internal fun finish(done: CollectionQueueOutcome) {
        check(value.value is CollectionTicketState.Pending)
        value.value = CollectionTicketState.Finished(done)
        val owner = listener
        listener = null
        owner?.invoke(this, done)
        completion.complete(done)
    }
}
