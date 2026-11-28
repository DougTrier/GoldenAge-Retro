/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection

/**
 * The transaction core for a user's genre choice (baseline 124), run inside the store's one caller-bound writer.
 * In order: the store generation; an exact retained receipt, which answers a retry with its original revision and
 * refuses a different command under the same operation ID; the shared receipt admission for the epoch; the
 * identity and its publication, as LibraryGameStateTransactions checks them; the expected genre revision; then the
 * choice, its members and both receipts in the same transaction, read back before it is acknowledged.
 */
internal object UserGameGenreTransactions {
    /** A conservative bound on the typed receipt, within the shared receipt admission. */
    private const val RECEIPT_BYTES = 512L

    suspend fun set(db: PooledConnection, meta: StoreMeta, command: FrozenUserGenres, digest: String): UserGenreWrite =
        refusal(db, meta, command, digest) ?: write(db, meta, command, digest)

    /** Why [command] may not be written now, or null when it may. */
    private suspend fun refusal(db: PooledConnection, meta: StoreMeta, command: FrozenUserGenres,
        digest: String): UserGenreWrite? =
        (if (meta.generation != command.generation.toString()) UserGenreWrite.WrongGeneration else null)
            ?: retained(db, command, digest)
            ?: admitted(db, meta, command)
            ?: eligible(db, meta, command)
            ?: revision(db, meta, command)

    /** An existing receipt under [command]'s operation ID: its exact acknowledgment, or a refusal. */
    private suspend fun retained(db: PooledConnection, command: FrozenUserGenres, digest: String): UserGenreWrite? =
        OperationReceipts.find(db, command.operationId)?.let { receipt ->
            if (receipt.digest == digest) known(db, command, digest, receipt.revision)
            else UserGenreWrite.OperationIdReused
        }

    /** The one shared receipt admission for [command]'s epoch, which may itself rotate a full receipt store. */
    private suspend fun admitted(db: PooledConnection, meta: StoreMeta, command: FrozenUserGenres): UserGenreWrite? =
        if (OperationReceipts.admit(db, meta, command.epoch, RECEIPT_BYTES)) null else UserGenreWrite.OutcomeExpired

    /** The game must be a canonical local-library identity at the exact link, published in this generation's browse. */
    private suspend fun eligible(db: PooledConnection, meta: StoreMeta, command: FrozenUserGenres): UserGenreWrite? {
        val gameId = command.gameId.toString()
        return when {
            UserGameGenreStored.canonicalLink(db, gameId) != command.identityLinkRevision ->
                UserGenreWrite.IdentityChanged
            !published(db, meta, gameId) -> UserGenreWrite.NotPublished
            else -> null
        }
    }

    private suspend fun published(db: PooledConnection, meta: StoreMeta, gameId: String): Boolean {
        if (!GameProviderCommands.canonicalUuid(gameId)) return false
        val uuid = try {
            java.util.UUID.fromString(gameId)
        } catch (e: IllegalArgumentException) {
            return false
        }
        return UnifiedLibraryGameAdmission.published(db, meta, uuid)
    }

    /**
     * The stored choice must be at the expected revision and link, and the shared revision able to advance. A
     * malformed stored choice is never compared, overwritten or reset: the transaction fails and rolls back.
     */
    private suspend fun revision(db: PooledConnection, meta: StoreMeta, command: FrozenUserGenres): UserGenreWrite? {
        val gameId = command.gameId.toString()
        val before = UserGameGenreStored.current(db, gameId)
        val readable = before == null || UserGameGenreStored.wellFormed(before, UserGameGenreStored.members(db, gameId))
        check(readable) { "Stored genre choice is malformed" }
        val actual = before?.revision ?: 0L
        return when {
            before != null && before.link != command.identityLinkRevision -> UserGenreWrite.IdentityChanged
            actual != command.expectedGenreRevision -> UserGenreWrite.Conflict(actual)
            meta.revision == Long.MAX_VALUE -> UserGenreWrite.RevisionExhausted
            else -> null
        }
    }

    /** [command]'s exact typed receipt at [revision] as an acknowledgment, or a refusal of any mismatch. */
    private suspend fun known(db: PooledConnection, command: FrozenUserGenres, digest: String,
        revision: Long): UserGenreWrite = db.usePrepared(
        "SELECT 1 FROM user_game_genre_receipt WHERE operationId=? AND gameId=? AND digest=? " +
            "AND identityLinkRevision=? AND expectedGenreRevision=? AND catalogVersion=? AND present=? " +
            "AND resultGenreRevision=? AND committedAtMillis=?",
    ) { sql ->
        sql.bindUserGenreValues(command.operationId.toString(), command.gameId.toString(), digest,
            command.identityLinkRevision, command.expectedGenreRevision, command.catalogVersion,
            command.genreIds != null, revision, command.committedAtMillis)
        if (sql.step()) UserGenreWrite.Durable(revision) else UserGenreWrite.OperationIdReused
    }

    /** True when the global and typed receipts of [command] both record exactly [result]. */
    suspend fun receiptMatches(db: PooledConnection, command: FrozenUserGenres, digest: String,
        result: UserGenreWrite.Durable): Boolean {
        val global = OperationReceipts.find(db, command.operationId)
        return global != null && global.digest == digest && global.revision == result.revision &&
            known(db, command, digest, result.revision) == result
    }

    private suspend fun write(db: PooledConnection, meta: StoreMeta, command: FrozenUserGenres,
        digest: String): UserGenreWrite {
        val gameId = command.gameId.toString()
        val revision = meta.revision + 1
        val present = command.genreIds != null
        val ids = command.genreIds.orEmpty()
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        db.usePrepared("INSERT INTO user_game_genre VALUES (?,?,?,?,?,?) ON CONFLICT(gameId) DO UPDATE SET " +
            "present=excluded.present,catalogVersion=excluded.catalogVersion," +
            "identityLinkRevision=excluded.identityLinkRevision,genreRevision=excluded.genreRevision," +
            "committedAtMillis=excluded.committedAtMillis") { sql ->
            sql.bindUserGenreValues(gameId, present, command.catalogVersion, command.identityLinkRevision, revision,
                command.committedAtMillis)
            sql.step()
        }
        TransactionProbe.reached(TransactionStep.AfterFieldWrite)
        db.usePrepared("DELETE FROM user_game_genre_member WHERE gameId=?") { it.bindText(1, gameId); it.step() }
        ids.forEach { id ->
            db.usePrepared("INSERT INTO user_game_genre_member VALUES (?,?)") { sql ->
                sql.bindUserGenreValues(gameId, id); sql.step()
            }
        }
        // The shared receipt first: the typed one is its child, in the same transaction.
        OperationReceipts.record(db, command.operationId, digest, meta.epoch, revision, RECEIPT_BYTES)
        db.usePrepared("INSERT INTO user_game_genre_receipt VALUES (?,?,?,?,?,?,?,?,?,?)") { sql ->
            sql.bindUserGenreValues(command.operationId.toString(), gameId, digest, command.identityLinkRevision,
                command.expectedGenreRevision, command.catalogVersion, present, revision, command.committedAtMillis,
                RECEIPT_BYTES)
            sql.step()
        }
        TransactionProbe.reached(TransactionStep.AfterReceiptWrite)
        check(UserGameGenreStored.current(db, gameId) == StoredUserGenres(present, command.catalogVersion.toLong(),
            command.identityLinkRevision, revision, command.committedAtMillis, typed = true))
        check(UserGameGenreStored.members(db, gameId) == ids)
        val result = UserGenreWrite.Durable(revision)
        check(receiptMatches(db, command, digest, result))
        return result
    }
}
