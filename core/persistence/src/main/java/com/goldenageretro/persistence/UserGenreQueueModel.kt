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

/** The genre revision a queued edit expects: a known one, or whatever its predecessor actually committed. */
internal sealed interface GenreRevisionCondition {
    /** Exactly [revision]; 0 when the game has no choice yet. */
    data class At(val revision: Long) : GenreRevisionCondition

    /** The revision [ticket] actually committed, resolved only when this edit runs; never guessed. */
    data class After(val ticket: UserGenreTicket) : GenreRevisionCondition
}

/** One genre edit as asked: its full authority, the revision it expects, and the caller's genres (read once). */
internal data class UserGenrePlan(val generation: UUID, val epoch: Long, val operationId: UUID, val gameId: UUID,
    val identityLinkRevision: Long, val editorId: UUID, val expected: GenreRevisionCondition, val catalogVersion: Int,
    val genreIds: Collection<String>?, val committedAtMillis: Long)

/** How a queued edit ended. Only [Written] carries the store's own reply. */
internal sealed interface UserGenreQueueResult {
    /** The store's actual reply to the exact request. */
    data class Written(val write: UserGenreWrite) : UserGenreQueueResult

    /** The write failed or its reply was lost: it may or may not have committed. Never success. */
    data object Unknown : UserGenreQueueResult

    /** Predecessor [operationId] did not commit, so this edit was never asked of the store. */
    data class PredecessorFailed(val operationId: UUID) : UserGenreQueueResult
}

/** The result and the exact request it was for; [request] is null when nothing was asked of the store. */
internal data class UserGenreQueueOutcome(val result: UserGenreQueueResult, val request: UserGenreRequest?)

/** Whether a ticket's edit has finished. */
internal sealed interface UserGenreTicketState {
    /** Accepted and not yet finished: not saved. */
    data object Pending : UserGenreTicketState

    /** Finished with [outcome]. */
    data class Finished(val outcome: UserGenreQueueOutcome) : UserGenreTicketState
}

/** Why an edit was not accepted; nothing was queued. */
internal enum class UserGenreQueueRefusal { Invalid, Dependency, Busy, Closed }

/** What submitting an edit gave. */
internal sealed interface UserGenreAdmission {
    /** Queued on the store's shared worker; it will run once. */
    data class Accepted(val ticket: UserGenreTicket) : UserGenreAdmission

    /** Not queued. */
    data class Rejected(val reason: UserGenreQueueRefusal) : UserGenreAdmission
}

/**
 * One accepted genre edit: its authority, its frozen [desired] genres, and its outcome once the store has answered.
 * It holds no other ticket. Stopping a wait on it never cancels the edit, which belongs to the store's worker.
 */
internal class UserGenreTicket internal constructor(
    internal val queueId: UUID,
    val generation: UUID,
    val epoch: Long,
    val operationId: UUID,
    val gameId: UUID,
    val identityLinkRevision: Long,
    val editorId: UUID,
    val desired: List<String>?,
    listener: ((UserGenreTicket, UserGenreQueueOutcome) -> Unit)?,
) {
    @Volatile private var listener = listener
    private val completion = CompletableDeferred<UserGenreQueueOutcome>()
    private val state = MutableStateFlow<UserGenreTicketState>(UserGenreTicketState.Pending)

    /** Pending until the store has answered. */
    val current: StateFlow<UserGenreTicketState> = state.asStateFlow()

    /** The outcome, or null while pending. */
    val outcome: UserGenreQueueOutcome? get() = (state.value as? UserGenreTicketState.Finished)?.outcome

    /** Waits for the outcome; cancelling this wait leaves the edit running. */
    suspend fun await(): UserGenreQueueOutcome = completion.await()

    /** The revision this edit actually committed at, or null when it did not commit. */
    internal fun durableRevision(): Long? =
        ((outcome?.result as? UserGenreQueueResult.Written)?.write as? UserGenreWrite.Durable)?.revision

    /** Records [value], tells the owner once (a bounded update), then wakes waiters. */
    internal fun finish(value: UserGenreQueueOutcome) {
        state.value = UserGenreTicketState.Finished(value)
        val owner = listener
        listener = null
        owner?.invoke(this, value)
        completion.complete(value)
    }
}
