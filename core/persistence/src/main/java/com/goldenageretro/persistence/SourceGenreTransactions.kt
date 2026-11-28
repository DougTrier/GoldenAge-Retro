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
import java.util.UUID
import com.goldenageretro.persistence.SourceGenreWrite.Reason

/** Shared exact receipts and current authority are distinct: a retry acknowledgment cannot resurrect observations. */
internal object SourceGenreTransactions {
    private fun refused(reason: Reason) = SourceGenreWrite.Refused(reason)

    /** Raw receipt validation before narrowing; a command digest covers every scope/input and its domain. */
    suspend fun retained(db: PooledConnection, meta: StoreMeta, operation: UUID, epoch: Long,
        digest: String): SourceGenreWrite? = db.usePrepared(
        "SELECT substr(digest,1,65),epoch,revision,typeof(digest)='text' AND length(digest)=64 " +
            "AND typeof(epoch)='integer' AND typeof(revision)='integer' FROM operation_receipt WHERE operationId=?",
    ) {
        it.bindText(1, operation.toString())
        if (!it.step()) null else {
            SourceGenreRows.valid(it.getLong(3) == 1L && it.getLong(1) in 1..meta.epoch &&
                it.getLong(2) in 1..meta.revision && it.getText(0).matches(Regex("[0-9a-f]{64}")))
            if (it.getText(0) == digest && it.getLong(1) == epoch) SourceGenreWrite.Durable(it.getLong(2))
            else refused(Reason.OPERATION_REUSED)
        }
    }

    private suspend fun preconditions(db: PooledConnection, meta: StoreMeta, generation: UUID, epoch: Long,
        operation: UUID, digest: String): SourceGenreWrite? =
        if (generation.toString() != meta.generation) refused(Reason.WRONG_GENERATION)
        else retained(db, meta, operation, epoch, digest)
            ?: if (!OperationReceipts.admit(db, meta, epoch)) refused(Reason.OUTCOME_EXPIRED)
            else if (meta.revision == Long.MAX_VALUE) refused(Reason.CAPACITY) else null

    suspend fun control(db: PooledConnection, meta: StoreMeta, request: SourceGenreControl,
        digest: String): SourceGenreWrite {
        preconditions(db, meta, request.generation, request.receiptEpoch, request.operationId, digest)?.let { return it }
        val state = SourceGenreRows.state(db, meta)
        if (state.sourceEpoch != request.sourceEpoch) return refused(Reason.SOURCE_CHANGED)
        if (state.providerRevision != request.providerRevision) return refused(Reason.PROVIDER_CHANGED)
        if (request.enabled && !state.canEnable) return refused(Reason.UNAUTHORIZED)
        val changed = state.sourceEpoch == 0L || state.enabled != request.enabled
        if (changed && (state.sourceRevision == Long.MAX_VALUE || state.sourceEpoch == Long.MAX_VALUE)) {
            return refused(Reason.CAPACITY)
        }
        if (state.sourceEpoch == 0L) {
            val count = db.usePrepared("SELECT COUNT(*) FROM source_genre_authority") { SourceGenreRows.valid(it.step()); it.getLong(0) }
            if (count >= SourceGenreRows.MAX_AUTHORITIES) return refused(Reason.CAPACITY)
        }
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        if (changed) {
            SourceGenreRows.replaceAuthority(db, request.enabled, state.sourceEpoch + 1,
                state.sourceRevision + 1, state.everConfigured)
            SourceGenreRows.removeObservations(db)
            SourceGenreRows.advance(db, state.sourceRevision + 1)
        }
        TransactionProbe.reached(TransactionStep.AfterRecordWrite)
        return record(db, meta, request.operationId, digest, request.receiptEpoch)
    }

    suspend fun set(db: PooledConnection, meta: StoreMeta, command: SourceGenreCommands.Import): SourceGenreWrite {
        val scope = command.scope
        preconditions(db, meta, scope.generation, scope.receiptEpoch, command.operation, command.digest)?.let { return it }
        val state = SourceGenreRows.state(db, meta)
        if (state.sourceEpoch != scope.sourceEpoch) return refused(Reason.SOURCE_CHANGED)
        if (state.providerRevision != scope.providerRevision) return refused(Reason.PROVIDER_CHANGED)
        if (!state.authorized) return refused(Reason.UNAUTHORIZED)
        if (UnifiedLibraryGameAdmission.canonicalLink(db, scope.gameId) != scope.identityLinkRevision) {
            return refused(Reason.IDENTITY_CHANGED)
        }
        if (!UnifiedLibraryGameAdmission.published(db, meta, scope.gameId)) return refused(Reason.NOT_PUBLISHED)
        val before = SourceGenreRows.current(db, scope.gameId, state.sourceRevision)
        if (before != null) SourceGenreRows.observation(db, before) // Never overwrite unreadable members as absent.
        if ((before?.genreRevision ?: 0) != scope.expectedGenreRevision) return refused(Reason.CONFLICT)
        if (state.sourceRevision == Long.MAX_VALUE) return refused(Reason.CAPACITY)
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        val revision = state.sourceRevision + 1
        val provider = SourceGameGenres.PROVIDER.toString()
        val game = scope.gameId.toString()
        db.usePrepared("INSERT INTO source_game_genre VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(providerId,gameId) " +
            "DO UPDATE SET sourceEpoch=excluded.sourceEpoch,genreRevision=excluded.genreRevision," +
            "identityLinkRevision=excluded.identityLinkRevision,catalogVersion=excluded.catalogVersion," +
            "mappingVersion=excluded.mappingVersion,observedAtMillis=excluded.observedAtMillis") {
            it.bindUserGenreValues(provider, game, scope.sourceEpoch, revision, scope.identityLinkRevision,
                GenreWords.VERSION, ScreenScraperGenreMap.VERSION, command.atMillis); it.step()
        }
        db.usePrepared("DELETE FROM source_game_genre_member WHERE providerId=? AND gameId=?") {
            it.bindUserGenreValues(provider, game); it.step()
        }
        for (id in command.sourceIds) {
            val mapped = ScreenScraperGenreMap.map(listOf(id)) as ScreenScraperGenreMap.Observation.Complete
            val genre = mapped.canonicalIds.single()
            db.usePrepared("INSERT INTO source_game_genre_member VALUES(?,?,?,?)") {
                it.bindUserGenreValues(provider, game, id, genre); it.step()
            }
        }
        SourceGenreRows.advance(db, revision)
        val stored = checkNotNull(SourceGenreRows.current(db, scope.gameId, revision))
        SourceGenreRows.valid(SourceGenreRows.observation(db, stored).genreIds.toSet() == command.genreIds)
        TransactionProbe.reached(TransactionStep.AfterRecordWrite)
        return record(db, meta, command.operation, command.digest, scope.receiptEpoch)
    }

    private suspend fun record(db: PooledConnection, meta: StoreMeta, operation: UUID, digest: String,
        epoch: Long): SourceGenreWrite.Durable {
        val revision = meta.revision + 1
        OperationReceipts.record(db, operation, digest, epoch, revision)
        SourceGenreRows.valid(retained(db, meta.copy(revision = revision), operation, epoch, digest) ==
            SourceGenreWrite.Durable(revision))
        TransactionProbe.reached(TransactionStep.AfterReceiptWrite)
        return SourceGenreWrite.Durable(revision)
    }
}
