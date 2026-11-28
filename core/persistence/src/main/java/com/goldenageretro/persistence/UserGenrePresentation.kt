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

/** One editor's view of one game's own genres: store [generation] and [epoch], the identity link and the editor. */
internal data class UserGenreScope(val generation: UUID, val epoch: Long, val gameId: UUID,
    val identityLinkRevision: Long, val editorId: UUID)

/** Whether the latest desired choice is the durable one, waiting for its command, or that command failed. */
internal sealed interface UserGenreStatus {
    /** The desired choice is the durable one. */
    data object Kept : UserGenreStatus

    /** Command [operationId] is asked for and not yet acknowledged: not saved. */
    data class Pending(val operationId: UUID) : UserGenreStatus

    /** Command [operationId] failed for [reason]; the desired choice is still shown and not saved. */
    data class Failed(val operationId: UUID, val reason: UserGenreFailure) : UserGenreStatus
}

/** Why the current command did not keep the desired choice; never any message or input. */
internal enum class UserGenreFailure {
    Unknown, InvalidAcknowledgment, Conflict, InvalidCommand, WrongGeneration, Expired, OperationIdReused,
    IdentityChanged, NotPublished, RevisionExhausted
}

/** Why a read or an edit cannot be shown; never any of its input. */
internal enum class UserGenreRefusal {
    InvalidScope, IdentityChanged, Unreadable, InvalidChoice, InvalidRequest, WrongScope, StaleRevision,
    ConflictingRead
}

/** A presentation, or why there is none; [Unavailable.state] is the unchanged earlier one, null when opening. */
internal sealed interface UserGenreProjection {
    /** The new presentation. */
    data class Ready(val state: UserGenrePresentation) : UserGenreProjection

    /** Refused for [reason]; [state] is exactly the presentation asked, or null when opening. */
    data class Unavailable(val state: UserGenrePresentation?, val reason: UserGenreRefusal) : UserGenreProjection
}

/**
 * One game's own genres as an ordinary automatic editor shows them (baseline 131; INV-89/90/91/92/96/166/332): the
 * latest [desired] choice (null is reset, empty is no genre), the last [durable] one, and its [status]. An accepted
 * edit is [UserGenreStatus.Pending] at once and is not saved; only the exact current command's acknowledgment, or its
 * retained receipt, makes it [UserGenreStatus.Kept]. Late, altered, foreign or lost replies never erase newer intent.
 *
 * Immutable and pure: it projects state for a future editor and keeps only bounded copies validated through
 * [UserGameGenreCommands]. It writes, queues and schedules nothing, and claims no durability of its own.
 */
internal class UserGenrePresentation private constructor(
    /** Whose view this is. */
    val scope: UserGenreScope,
    /** The latest choice the user made: null to reset, empty for no genre. */
    val desired: List<String>?,
    /** The last durable choice known, or null when none is known. */
    val durable: UserGenreRead.Choice?,
    /** Whether [desired] is kept, pending or failed. */
    val status: UserGenreStatus,
    private val command: FrozenUserGenres?,
    private val digest: String?,
) {
    /** The durable choice's revision, 0 when none is known. */
    val durableRevision: Long get() = durable?.genreRevision ?: 0

    /**
     * [request] as the latest desired choice, pending, when it is valid, for this exact scope, and expects the known
     * durable revision; otherwise refused with this presentation unchanged. Nothing is written.
     */
    fun pending(request: UserGenreRequest): UserGenreProjection {
        val frozen = UserGameGenreCommands.freeze(request)
        val refusal = when {
            frozen == null -> UserGenreRefusal.InvalidRequest
            !inScope(frozen) -> UserGenreRefusal.WrongScope
            frozen.expectedGenreRevision != durableRevision -> UserGenreRefusal.StaleRevision
            else -> null
        }
        return if (refusal != null || frozen == null) {
            UserGenreProjection.Unavailable(this, refusal ?: UserGenreRefusal.InvalidRequest)
        } else {
            UserGenreProjection.Ready(UserGenrePresentation(scope, frozen.genreIds, durable,
                UserGenreStatus.Pending(frozen.operationId), frozen, frozen.digest()))
        }
    }

    /**
     * The answer to exactly the current pending or failed command; any other request, or none current, leaves this
     * presentation as it is. A null [outcome] is a lost reply: unknown, never presumed saved.
     */
    fun complete(request: UserGenreRequest, outcome: UserGenreWrite?): UserGenrePresentation {
        val frozen = UserGameGenreCommands.freeze(request)
        val current = command
        val exact = frozen != null && current != null && status !is UserGenreStatus.Kept &&
            frozen.operationId == current.operationId && frozen.digest() == digest
        return if (exact) answered(frozen, outcome) else this
    }

    /**
     * A durable read: a newer valid choice becomes the durable one, and the desired one too only while kept. An equal
     * or older one, or absence, changes nothing; equal revision with other content is refused.
     */
    fun observe(read: UserGenreRead): UserGenreProjection = when (read) {
        is UserGenreRead.Absent -> UserGenreProjection.Ready(this)
        is UserGenreRead.Choice -> frozenChoice(scope, read)?.let(::observed)
            ?: UserGenreProjection.Unavailable(this, UserGenreRefusal.InvalidChoice)
        else -> UserGenreProjection.Unavailable(this, unreadable(read))
    }

    private fun observed(choice: UserGenreRead.Choice): UserGenreProjection = when {
        choice.genreRevision > durableRevision -> UserGenreProjection.Ready(UserGenrePresentation(scope,
            if (status is UserGenreStatus.Kept) choice.genreIds else desired, choice, status, command, digest))
        choice.genreRevision < durableRevision || choice == durable -> UserGenreProjection.Ready(this)
        else -> UserGenreProjection.Unavailable(this, UserGenreRefusal.ConflictingRead)
    }

    private fun inScope(frozen: FrozenUserGenres) = frozen.generation == scope.generation &&
        frozen.epoch == scope.epoch && frozen.gameId == scope.gameId &&
        frozen.identityLinkRevision == scope.identityLinkRevision

    private fun answered(frozen: FrozenUserGenres, outcome: UserGenreWrite?): UserGenrePresentation {
        val revision = (outcome as? UserGenreWrite.Durable)?.revision
        val acknowledged = revision != null && revision > 0 && revision > frozen.expectedGenreRevision &&
            revision >= durableRevision
        return if (acknowledged) {
            UserGenrePresentation(scope, frozen.genreIds, UserGenreRead.Choice(frozen.genreIds, frozen.catalogVersion,
                frozen.identityLinkRevision, revision, frozen.committedAtMillis), UserGenreStatus.Kept, null, null)
        } else {
            UserGenrePresentation(scope, desired, durable,
                UserGenreStatus.Failed(frozen.operationId, failure(outcome)), command, digest)
        }
    }

    /** Opening a presentation. */
    companion object {
        /** [read] for [scope]: a valid durable choice, or absence, kept; anything else refused. */
        fun open(scope: UserGenreScope, read: UserGenreRead): UserGenreProjection = when {
            scope.epoch < 1 || scope.identityLinkRevision < 1 ->
                UserGenreProjection.Unavailable(null, UserGenreRefusal.InvalidScope)
            read is UserGenreRead.Absent -> ready(scope, null)
            read is UserGenreRead.Choice -> frozenChoice(scope, read)?.let { ready(scope, it) }
                ?: UserGenreProjection.Unavailable(null, UserGenreRefusal.InvalidChoice)
            else -> UserGenreProjection.Unavailable(null, unreadable(read))
        }

        private fun ready(scope: UserGenreScope, choice: UserGenreRead.Choice?) = UserGenreProjection.Ready(
            UserGenrePresentation(scope, choice?.genreIds, choice, UserGenreStatus.Kept, null, null))
    }
}

/**
 * [choice] validated for [scope] and frozen through the shared genre validator, with the editor as the validation-only
 * operation, or null when it is for another link, below revision one or otherwise malformed.
 */
private fun frozenChoice(scope: UserGenreScope, choice: UserGenreRead.Choice): UserGenreRead.Choice? =
    choice.takeIf { it.identityLinkRevision == scope.identityLinkRevision && it.genreRevision > 0 }
        ?.let {
            UserGameGenreCommands.freeze(UserGenreRequest(scope.generation, scope.epoch, scope.editorId, scope.gameId,
                scope.identityLinkRevision, it.genreRevision, it.catalogVersion, it.genreIds, it.committedAtMillis))
        }
        ?.let {
            UserGenreRead.Choice(it.genreIds, it.catalogVersion, it.identityLinkRevision, choice.genreRevision,
                it.committedAtMillis)
        }

private fun unreadable(read: UserGenreRead): UserGenreRefusal =
    if (read is UserGenreRead.IdentityChanged) UserGenreRefusal.IdentityChanged else UserGenreRefusal.Unreadable

private fun failure(outcome: UserGenreWrite?): UserGenreFailure = when (outcome) {
    null -> UserGenreFailure.Unknown
    is UserGenreWrite.Durable -> UserGenreFailure.InvalidAcknowledgment
    is UserGenreWrite.Conflict -> UserGenreFailure.Conflict
    UserGenreWrite.InvalidCommand -> UserGenreFailure.InvalidCommand
    UserGenreWrite.WrongGeneration -> UserGenreFailure.WrongGeneration
    UserGenreWrite.OutcomeExpired -> UserGenreFailure.Expired
    UserGenreWrite.OperationIdReused -> UserGenreFailure.OperationIdReused
    UserGenreWrite.IdentityChanged -> UserGenreFailure.IdentityChanged
    UserGenreWrite.NotPublished -> UserGenreFailure.NotPublished
    UserGenreWrite.RevisionExhausted -> UserGenreFailure.RevisionExhausted
}
