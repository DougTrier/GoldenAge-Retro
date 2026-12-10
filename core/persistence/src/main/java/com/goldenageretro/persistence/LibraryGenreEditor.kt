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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.coroutines.coroutineContext

/** Whether the latest desired genres are saved, waiting for the store, or not saved. */
enum class LibraryGenreStatus { KEPT, PENDING, FAILED }

/** Why the latest desired genres were not saved; never a message or any stored value. */
enum class LibraryGenreFailure {
    UNKNOWN, CONFLICT, BUSY, CLOSED, DEPENDENCY, INVALID, IDENTITY_CHANGED, WRONG_GENERATION, EXPIRED,
    OPERATION_REUSED, NOT_PUBLISHED, REVISION_EXHAUSTED, INVALID_ACKNOWLEDGMENT,
}

/** Why an editor could not be opened, or a stored choice could not be read. */
enum class LibraryGenreUnavailable { IDENTITY_CHANGED, UNREADABLE, INVALID, CLOSED, RECOVERY_REQUIRED, STORAGE }

/**
 * The exact store and canonical game an editor opened (baseline141; INV-21/90/91/96). Immutable observation for
 * binding a small recovered selection; it grants no write authority. A restored selection must match every field
 * and remains unacknowledged until the existing store reply or receipt confirms its own edit.
 */
data class LibraryGenreIdentity(val generation: UUID, val epoch: Long, val gameId: UUID,
    val identityLinkRevision: Long)

/**
 * What a genre editor shows: the latest [desired] genres (null is reset, empty is no genre), the last [durable] ones
 * known (with [durableKnown] false when the game has never had a choice), their [durableRevision], and whether the
 * desired genres are kept, pending or failed for [failure]. Lists are immutable.
 */
data class LibraryGenreView(val desired: List<String>?, val durable: List<String>?, val durableKnown: Boolean,
    val durableRevision: Long, val status: LibraryGenreStatus, val failure: LibraryGenreFailure?)

/** Opening an editor. */
sealed interface LibraryGenreOpen {
    /** The editor for the game. */
    data class Opened(val editor: LibraryGenreEditor) : LibraryGenreOpen

    /** No editor; nothing was changed. */
    data class Unavailable(val reason: LibraryGenreUnavailable) : LibraryGenreOpen
}

/** What asking for an edit gave. */
sealed interface LibraryGenreEdit {
    /** Submitted to the store; the view shows it pending until the store answers. */
    data object Accepted : LibraryGenreEdit

    /** Not submitted, for [reason]; the view shows what happened. */
    data class Refused(val reason: LibraryGenreFailure) : LibraryGenreEdit
}

/**
 * One game's own genres for one editor (baseline 134; INV-08/89–96/166/332), on the process-shared store. An edit is
 * shown pending at once and submitted to the store-owned queue with no Save step; it is kept only when the store's
 * actual reply, or its exact retained receipt, says so. A newer edit waits for the one before it and keeps showing the
 * latest desired genres; a failure, refusal or lost reply leaves them visible and unsaved. Closing this editor, or
 * cancelling whoever watches it, never cancels an accepted edit. There is no draft kept across process death.
 */
class LibraryGenreEditor private constructor(private val queue: UserGenreQueue, initial: UserGenrePresentation) {
    private val lock = Any()
    private val scope = initial.scope

    /** The frozen scope of this editor; reading it cannot refresh, reopen or write anything. */
    val identity: LibraryGenreIdentity = LibraryGenreIdentity(scope.generation, scope.epoch, scope.gameId,
        scope.identityLinkRevision)

    private var presentation = initial
    private var current: UserGenreRequest? = null
    private var latest: UserGenreTicket? = null
    private var waitingOn: UserGenreTicket? = null
    private var settled: UserGenreTicket? = null
    private var refusal: LibraryGenreFailure? = null
    private var closed = false
    private val view = MutableStateFlow(viewOf(initial, null))

    /** What to show; observing it is optional and never needed for an edit to be written. */
    val state: StateFlow<LibraryGenreView> = view.asStateFlow()

    /** This editor's last accepted edit. */
    internal val lastTicket: UserGenreTicket? get() = synchronized(lock) { latest }

    /** The exact request the shown edit stands for. */
    internal val currentRequest: UserGenreRequest? get() = synchronized(lock) { current }

    /** Shows [genreIds] pending at once and submits them; canonical IDs only, read once and frozen. */
    suspend fun edit(genreIds: Collection<String>?): LibraryGenreEdit {
        val caller = coroutineContext
        caller.ensureActive()
        return synchronized(lock) {
            // Until this editor has applied its latest edit's answer, a new edit waits on that edit's actual revision.
            val predecessor = latest?.takeIf { it !== settled }
            val shown = presentation.durableRevision
            val asked = UserGenreRequest(scope.generation, scope.epoch, UUID.randomUUID(), scope.gameId,
                scope.identityLinkRevision, shown, GenreWords.VERSION, genreIds, System.currentTimeMillis())
            val pending = (presentation.pending(asked) as? UserGenreProjection.Ready)?.state
            if (closed || pending == null) {
                LibraryGenreEdit.Refused(if (closed) LibraryGenreFailure.CLOSED else LibraryGenreFailure.INVALID)
            } else {
                // The caller's genres are frozen now; a caller cancelled meanwhile shows and queues nothing.
                caller.ensureActive()
                val request = asked.copy(genreIds = pending.desired)
                val expected = predecessor?.let { GenreRevisionCondition.After(it) } ?: GenreRevisionCondition.At(shown)
                presentation = pending
                current = request
                admitted(queue.enqueue(UserGenrePlan(request.generation, request.epoch, request.operationId,
                    request.gameId, request.identityLinkRevision, scope.editorId, expected, request.catalogVersion,
                    request.genreIds, request.committedAtMillis), ::finished, caller), predecessor)
            }
        }
    }

    /** Submits exactly the shown failed edit again, at the durable revision it expects. */
    suspend fun retry(): LibraryGenreEdit {
        val caller = coroutineContext
        caller.ensureActive()
        return synchronized(lock) {
            val request = current
            val running = latest != null && latest !== settled && refusal == null
            val pending = request?.let { presentation.pending(it) as? UserGenreProjection.Ready }?.state
            when {
                closed -> LibraryGenreEdit.Refused(LibraryGenreFailure.CLOSED)
                request == null || running -> LibraryGenreEdit.Refused(LibraryGenreFailure.INVALID)
                pending == null -> LibraryGenreEdit.Refused(LibraryGenreFailure.CONFLICT)
                else -> {
                    presentation = pending
                    admitted(queue.enqueueRetry(request, scope.editorId, ::finished, caller), null)
                }
            }
        }
    }

    /** Asks the store for the shown edit's exact retained receipt; only that can repair an unknown outcome. */
    suspend fun reconcile(): LibraryGenreEdit {
        val request = synchronized(lock) { current } ?: return LibraryGenreEdit.Refused(LibraryGenreFailure.INVALID)
        val receipt = try { queue.receipt(request) } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        return synchronized(lock) {
            if (receipt != null && current === request) acknowledge(request, receipt)
            if (presentation.status == UserGenreStatus.Kept && refusal == null) LibraryGenreEdit.Accepted
            else LibraryGenreEdit.Refused(LibraryGenreFailure.UNKNOWN)
        }
    }

    /** Reads the stored choice again as the durable base; the latest desired genres and their status stay. */
    suspend fun refresh(): LibraryGenreUnavailable? {
        val read: Pair<UserGenreRead?, LibraryGenreUnavailable?> = try {
            queue.read(scope.gameId) to null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: DatabaseRecoveryRequired) {
            null to LibraryGenreUnavailable.RECOVERY_REQUIRED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            null to LibraryGenreUnavailable.CLOSED
        } catch (_: Exception) {
            null to LibraryGenreUnavailable.STORAGE
        }
        return synchronized(lock) {
            when (val observed = read.first?.let { presentation.observe(it) }) {
                null -> read.second
                is UserGenreProjection.Ready -> null.also { presentation = observed.state; publish() }
                is UserGenreProjection.Unavailable -> unavailable(observed.reason)
            }
        }
    }

    /** Refuses new edits from this editor; accepted ones still finish on the store, which stays open. */
    fun close() = synchronized(lock) { closed = true }

    /** Applies the store's reply [write] to [request]; only the exact shown command is acknowledged. */
    internal fun acknowledge(request: UserGenreRequest, write: UserGenreWrite?) = synchronized(lock) {
        presentation = presentation.complete(request, write)
        if (presentation.status == UserGenreStatus.Kept) refusal = null
        publish()
    }

    /** Records an admission for the current request; under [lock]. */
    private fun admitted(admission: UserGenreAdmission, predecessor: UserGenreTicket?): LibraryGenreEdit {
        val result = when (admission) {
            is UserGenreAdmission.Accepted -> LibraryGenreEdit.Accepted.also {
                latest = admission.ticket
                waitingOn = predecessor
                refusal = null
            }
            is UserGenreAdmission.Rejected -> LibraryGenreEdit.Refused(refused(admission.reason)).also {
                refusal = it.reason
            }
        }
        publish()
        return result
    }

    /** The store's answer to one of this editor's tickets, on the shared worker: a bounded update, no I/O. */
    private fun finished(ticket: UserGenreTicket, outcome: UserGenreQueueOutcome) = synchronized(lock) {
        if (ticket === latest) settled = ticket
        // Only the shown command's own answer can acknowledge it; any other edit of this editor, even the latest
        // accepted one after a newer edit was refused, only moves the durable base.
        if (ticket === latest && current?.operationId == ticket.operationId) {
            finishedLatest(outcome)
        } else {
            finishedEarlier(ticket, outcome)
        }
        publish()
    }

    private fun finishedLatest(outcome: UserGenreQueueOutcome) {
        val request = outcome.request
        when (val result = outcome.result) {
            is UserGenreQueueResult.PredecessorFailed -> refusal = LibraryGenreFailure.DEPENDENCY
            is UserGenreQueueResult.Written -> request?.let { presentation = presentation.complete(it, result.write) }
            UserGenreQueueResult.Unknown -> request?.let { presentation = presentation.complete(it, null) }
        }
        refusal = when {
            presentation.status == UserGenreStatus.Kept -> null
            presentation.status is UserGenreStatus.Pending -> refusal ?: LibraryGenreFailure.UNKNOWN
            else -> refusal.takeIf { it == LibraryGenreFailure.DEPENDENCY }
        }
    }

    /** An earlier edit committed: its actual revision becomes the base, and the edit waiting on it is now exact. */
    private fun finishedEarlier(ticket: UserGenreTicket, outcome: UserGenreQueueOutcome) {
        val write = (outcome.result as? UserGenreQueueResult.Written)?.write as? UserGenreWrite.Durable
        val request = outcome.request
        if (write != null && request != null) {
            val choice = UserGenreRead.Choice(request.genreIds?.toList(), request.catalogVersion,
                request.identityLinkRevision, write.revision, request.committedAtMillis)
            (presentation.observe(choice) as? UserGenreProjection.Ready)?.let { presentation = it.state }
            val exact = current?.takeIf { ticket === waitingOn }?.copy(expectedGenreRevision = write.revision)
            val pending = exact?.let { presentation.pending(it) as? UserGenreProjection.Ready }
            if (exact != null && pending != null) {
                presentation = pending.state
                current = exact
                waitingOn = null
            }
        }
    }

    /** Under [lock]: shows the current state. */
    private fun publish() {
        view.value = viewOf(presentation, refusal)
    }

    /** Opening editors. */
    companion object {
        private const val STORE_NAME = "goldenage-retro.db"

        /** An editor for [gameId] at [identityLinkRevision] on the app's shared store, for [editorId]. */
        suspend fun open(context: Context, gameId: UUID, identityLinkRevision: Long, editorId: UUID): LibraryGenreOpen =
            guarded {
                opened(DurableStore.open(context.applicationContext, STORE_NAME), null, gameId, identityLinkRevision,
                    editorId)
            }

        internal suspend fun forTesting(store: DurableStore, gameId: UUID, identityLinkRevision: Long, editorId: UUID,
            queue: UserGenreQueue? = null): LibraryGenreOpen =
            guarded { opened(store, queue, gameId, identityLinkRevision, editorId) }

        /** [block], with a store that cannot be opened or read given as a fixed reason; cancellation propagates. */
        private suspend fun guarded(block: suspend () -> LibraryGenreOpen): LibraryGenreOpen = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: DatabaseRecoveryRequired) {
            LibraryGenreOpen.Unavailable(LibraryGenreUnavailable.RECOVERY_REQUIRED)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            LibraryGenreOpen.Unavailable(LibraryGenreUnavailable.CLOSED)
        } catch (_: Exception) {
            LibraryGenreOpen.Unavailable(LibraryGenreUnavailable.STORAGE)
        }

        private suspend fun opened(store: DurableStore, queue: UserGenreQueue?, gameId: UUID, link: Long,
            editorId: UUID): LibraryGenreOpen {
            val edits = queue ?: store.genreEdits()
            val snapshot = store.snapshot()
            val canonical = store.assetTransaction { UserGameGenreStored.canonicalLink(this, "$gameId") }
            val scope = UserGenreScope(snapshot.generation, snapshot.epoch, gameId, link, editorId)
            val presented = if (canonical == link) UserGenrePresentation.open(scope, edits.read(gameId)) else null
            return when (presented) {
                null -> LibraryGenreOpen.Unavailable(LibraryGenreUnavailable.IDENTITY_CHANGED)
                is UserGenreProjection.Ready -> LibraryGenreOpen.Opened(LibraryGenreEditor(edits, presented.state))
                is UserGenreProjection.Unavailable -> LibraryGenreOpen.Unavailable(unavailable(presented.reason))
            }
        }
    }
}

/** What [presentation] shows, with an admission [refusal] shown as a failure over it. */
private fun viewOf(presentation: UserGenrePresentation, refusal: LibraryGenreFailure?): LibraryGenreView {
    val status = when {
        refusal != null -> LibraryGenreStatus.FAILED
        presentation.status == UserGenreStatus.Kept -> LibraryGenreStatus.KEPT
        presentation.status is UserGenreStatus.Pending -> LibraryGenreStatus.PENDING
        else -> LibraryGenreStatus.FAILED
    }
    val failure = refusal ?: (presentation.status as? UserGenreStatus.Failed)?.reason?.let(::failed)
    return LibraryGenreView(presentation.desired, presentation.durable?.genreIds, presentation.durable != null,
        presentation.durableRevision, status, failure)
}

private fun failed(reason: UserGenreFailure): LibraryGenreFailure = when (reason) {
    UserGenreFailure.Unknown -> LibraryGenreFailure.UNKNOWN
    UserGenreFailure.InvalidAcknowledgment -> LibraryGenreFailure.INVALID_ACKNOWLEDGMENT
    UserGenreFailure.Conflict -> LibraryGenreFailure.CONFLICT
    UserGenreFailure.InvalidCommand -> LibraryGenreFailure.INVALID
    UserGenreFailure.WrongGeneration -> LibraryGenreFailure.WRONG_GENERATION
    UserGenreFailure.Expired -> LibraryGenreFailure.EXPIRED
    UserGenreFailure.OperationIdReused -> LibraryGenreFailure.OPERATION_REUSED
    UserGenreFailure.IdentityChanged -> LibraryGenreFailure.IDENTITY_CHANGED
    UserGenreFailure.NotPublished -> LibraryGenreFailure.NOT_PUBLISHED
    UserGenreFailure.RevisionExhausted -> LibraryGenreFailure.REVISION_EXHAUSTED
}

private fun refused(reason: UserGenreQueueRefusal): LibraryGenreFailure = when (reason) {
    UserGenreQueueRefusal.Invalid -> LibraryGenreFailure.INVALID
    UserGenreQueueRefusal.Dependency -> LibraryGenreFailure.DEPENDENCY
    UserGenreQueueRefusal.Busy -> LibraryGenreFailure.BUSY
    UserGenreQueueRefusal.Closed -> LibraryGenreFailure.CLOSED
}

private fun unavailable(reason: UserGenreRefusal): LibraryGenreUnavailable = when (reason) {
    UserGenreRefusal.IdentityChanged -> LibraryGenreUnavailable.IDENTITY_CHANGED
    UserGenreRefusal.Unreadable, UserGenreRefusal.InvalidChoice, UserGenreRefusal.ConflictingRead ->
        LibraryGenreUnavailable.UNREADABLE
    else -> LibraryGenreUnavailable.INVALID
}
