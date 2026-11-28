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
 * The user's own genre choices (`metadata.genre.user`, owner UserGameGenres; baseline 124; INV-89/90/166/332): one
 * game at a time, through the store's one caller-bound writer. A low-level foundation only — no editor, Undo or
 * source data is behind it, and nothing here says a choice is saved before its transaction has committed.
 *
 * Errors are not answers: a storage, commit or recovery failure, and a cancellation, propagate as themselves. When a
 * reply is lost after COMMIT, [receipt] tells from the exact retained receipt whether the command committed.
 */
internal class UserGameGenres internal constructor(private val store: DurableStore) {
    /**
     * Sets one game's own genres. The request is validated and frozen before the writer is asked for; a caller
     * cancelled before the store's final pre-BEGIN check writes nothing. [UserGenreWrite.Durable] only after COMMIT.
     */
    suspend fun set(request: UserGenreRequest): UserGenreWrite {
        val command = UserGameGenreCommands.freeze(request) ?: return UserGenreWrite.InvalidCommand
        val digest = command.digest()
        val result = store.callerBoundTransaction { meta ->
            UserGameGenreTransactions.set(this, meta, command, digest)
                .also { TransactionProbe.reached(TransactionStep.BeforeCommit) }
        }
        TransactionProbe.reached(TransactionStep.AfterCommitBeforeReply)
        return result
    }

    /** One game's own choice as stored, or why it cannot be read; never a guessed value. */
    suspend fun read(gameId: UUID): UserGenreRead =
        store.assetTransaction { UserGameGenreStored.read(this, gameId.toString()) }

    /**
     * The committed answer to exactly [request], from its retained global and typed receipts, or null when none is
     * retained: never inferred from the game's current value. Reads only.
     */
    suspend fun receipt(request: UserGenreRequest): UserGenreWrite.Durable? {
        val command = UserGameGenreCommands.freeze(request) ?: return null
        val digest = command.digest()
        return store.assetTransaction {
            OperationReceipts.find(this, command.operationId)
                ?.let { UserGenreWrite.Durable(it.revision) }
                ?.takeIf { UserGameGenreTransactions.receiptMatches(this, command, digest, it) }
        }
    }

    companion object {
        /** The production instance for [store]: the store-owned genre queue's commit, read and receipt (134). */
        internal fun forStore(store: DurableStore): UserGameGenres = UserGameGenres(store)

        internal fun forTesting(store: DurableStore): UserGameGenres = forStore(store)
    }
}
