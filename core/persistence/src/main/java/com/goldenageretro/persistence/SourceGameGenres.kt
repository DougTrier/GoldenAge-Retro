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

/**
 * Durable source genres on the same ordinary writer (434). Pure numeric admission precedes writer admission; exact
 * source/provider/game/link and prior revision are checked again before mutation. No vault, network or user-genre write.
 * Storage, recovery and cancellation exceptions propagate; structural source corruption has a typed refusal.
 */
class SourceGameGenres internal constructor(private val store: DurableStore) {
    /** Current desired state and ordinary authorization metadata; corruption and storage failures propagate. */
    suspend fun state(): SourceGenreState = store.assetTransaction { SourceGenreRows.state(this, it) }

    /** Generation/source/provider-bound preference CAS; only a post-commit reply is Durable. */
    suspend fun control(request: SourceGenreControl): SourceGenreWrite {
        val digest = SourceGenreCommands.controlDigest(request)
            ?: return SourceGenreWrite.Refused(SourceGenreWrite.Reason.INVALID)
        return writing { meta -> SourceGenreTransactions.control(this, meta, request, digest) }
    }

    /** New current scope only; neither a historical receipt nor a previous request can be rebased here. */
    suspend fun scope(gameId: UUID, identityLinkRevision: Long): SourceGenreScope? = store.assetTransaction { meta ->
        val state = SourceGenreRows.state(this, meta)
        if (!state.authorized || UnifiedLibraryGameAdmission.canonicalLink(this, gameId) != identityLinkRevision ||
            !UnifiedLibraryGameAdmission.published(this, meta, gameId)) null
        else SourceGenreScope(state.generation, meta.epoch, state.sourceEpoch, state.providerRevision, gameId,
            identityLinkRevision, SourceGenreRows.current(this, gameId, state.sourceRevision)?.genreRevision ?: 0)
    }

    /** Freeze numeric input, then atomically replace only this game's source observation if its scope is current. */
    suspend fun set(request: SourceGenreRequest): SourceGenreWrite {
        val (command, reason) = SourceGenreCommands.freeze(request)
        if (command == null) return SourceGenreWrite.Refused(checkNotNull(reason))
        return writing { meta -> SourceGenreTransactions.set(this, meta, command) }
    }

    /** Current matching observation; disabled/revoked/absent metadata is null, malformed source rows are Unreadable. */
    suspend fun read(gameId: UUID, identityLinkRevision: Long): SourceGenreRead = try {
        store.assetTransaction { meta ->
            val state = SourceGenreRows.state(this, meta)
            val row = if (state.authorized) SourceGenreRows.current(this, gameId, state.sourceRevision) else null
            val current = row?.takeIf { it.sourceEpoch == state.sourceEpoch &&
                it.identityLinkRevision == identityLinkRevision &&
                UnifiedLibraryGameAdmission.canonicalLink(this, gameId) == identityLinkRevision }
            SourceGenreRead.Ready(state, current?.let { SourceGenreRows.observation(this, it) })
        }
    } catch (_: SourceGenreCorrupt) { SourceGenreRead.Unreadable }

    /** Read-only inspection of exactly this command; it grants no current source or fetch authority. */
    suspend fun receipt(request: SourceGenreRequest): SourceGenreWrite.Durable? {
        val command = SourceGenreCommands.freeze(request).first ?: return null
        return store.assetTransaction { meta ->
            if (meta.generation != command.scope.generation.toString()) null
            else SourceGenreTransactions.retained(this, meta, command.operation, command.scope.receiptEpoch,
                command.digest) as? SourceGenreWrite.Durable
        }
    }

    private suspend fun writing(block: suspend androidx.room.PooledConnection.(StoreMeta) -> SourceGenreWrite):
        SourceGenreWrite = try {
        val result = store.callerBoundTransaction { meta ->
            block(meta).also { TransactionProbe.reached(TransactionStep.BeforeCommit) }
        }
        TransactionProbe.reached(TransactionStep.AfterCommitBeforeReply)
        result
    } catch (_: SourceGenreCorrupt) { SourceGenreWrite.Refused(SourceGenreWrite.Reason.UNREADABLE) }

    /** Known concrete source identity; additional mappings require their own reviewed contract. */
    companion object {
        /** Existing concrete ScreenScraper connection; not a device/model-specific integration. */
        val PROVIDER: UUID = UUID.fromString("e68c570c-302f-418c-b30a-26c54b9d327f")
    }
}
