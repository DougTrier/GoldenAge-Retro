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
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

internal enum class GameStateField(val wire: String) { Favorite("favorite"), Hidden("hidden") }

/** A single explicit choice. Null removes the override; false remains an explicit choice. */
internal data class GameStateSet(
    val generation: UUID,
    val epoch: Long,
    val operationId: UUID,
    val gameId: UUID,
    val field: GameStateField,
    val identityLinkRevision: Long,
    val expectedFieldRevision: Long,
    val value: Boolean?,
) {
    fun digest(): String {
        require(epoch > 0 && identityLinkRevision > 0 && expectedFieldRevision >= 0)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(1)
            for (part in listOf(generation.toString(), operationId.toString(), gameId.toString(), field.wire)) {
                val utf8 = part.toByteArray(Charsets.UTF_8)
                out.writeInt(utf8.size)
                out.write(utf8)
            }
            out.writeLong(epoch)
            out.writeLong(identityLinkRevision)
            out.writeLong(expectedFieldRevision)
            out.writeByte(if (value == null) 0 else if (value) 2 else 1)
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/**
 * A hide admitted only under an unchanged [authority] (baseline 193), checked inside the same write transaction. Its
 * own digest version 3 binds every authority part, so it never reinterprets a version 1 [GameStateSet] operation.
 * Its proof covers a local scope only: it keeps the original local-only identity and publication (baseline 300) and
 * never admits a provider-origin identity through an unrelated local head.
 */
internal data class CheckedGameStateSet(val set: GameStateSet, val authority: LibraryScopeAuthority) {
    fun digest(): String {
        require(set.field == GameStateField.Hidden && set.value == true)
        require(set.epoch > 0 && set.identityLinkRevision > 0 && set.expectedFieldRevision >= 0)
        require(authority.browseHeadRevision > 0 && authority.browseClock >= 0 && authority.membershipRevision >= 0)
        require(authority.aliasClock == null || authority.aliasClock >= 0)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            // Historical callers retain their exact version3 receipt identity; newly fenced commands use version4.
            out.writeInt(if (authority.aliasClock == null) CHECKED_DIGEST_VERSION else 4)
            for (part in listOf(set.generation.toString(), set.operationId.toString(), set.gameId.toString(),
                set.field.wire, authority.generation.toString(), authority.browseId.toString())) {
                val utf8 = part.toByteArray(Charsets.UTF_8)
                out.writeInt(utf8.size)
                out.write(utf8)
            }
            for (number in listOf(set.epoch, set.identityLinkRevision, set.expectedFieldRevision,
                authority.browseHeadRevision, authority.browseClock, authority.membershipRevision)) {
                out.writeLong(number)
            }
            authority.aliasClock?.let(out::writeLong)
            out.writeByte(2)
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and BYTE_MASK) }
    }

    private companion object {
        /** Distinct from [GameStateSet]'s 1 and [GameStateUndo]'s 2, so no historical digest is reinterpreted. */
        const val CHECKED_DIGEST_VERSION = 3
        const val BYTE_MASK = 0xFF
    }
}

/** Undo is a new request, bound to one retained inverse and its exact written revision. */
internal data class GameStateUndo(
    val generation: UUID,
    val epoch: Long,
    val operationId: UUID,
    val targetOperationId: UUID,
    val targetRevision: Long,
    val gameId: UUID,
    val field: GameStateField,
    val identityLinkRevision: Long,
) {
    fun digest(): String {
        require(epoch > 0 && targetRevision > 0 && identityLinkRevision > 0 && operationId != targetOperationId)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(2)
            for (part in listOf(generation.toString(), operationId.toString(), targetOperationId.toString(),
                gameId.toString(), field.wire)) {
                val utf8 = part.toByteArray(Charsets.UTF_8)
                out.writeInt(utf8.size)
                out.write(utf8)
            }
            out.writeLong(epoch)
            out.writeLong(targetRevision)
            out.writeLong(identityLinkRevision)
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

internal sealed interface GameStateWrite {
    data class Durable(val revision: Long, val fieldRevision: Long, val stateRevision: Long) : GameStateWrite
    data class Conflict(val actualFieldRevision: Long) : GameStateWrite
    data object IdentityChanged : GameStateWrite
    data object NotPublished : GameStateWrite
    data object WrongGeneration : GameStateWrite
    data object OutcomeExpired : GameStateWrite
    data object OperationIdReused : GameStateWrite
    data object InvalidCommand : GameStateWrite
    data object Busy : GameStateWrite
    data object Closed : GameStateWrite
    data object RecoveryRequired : GameStateWrite
    data object OutcomeUnknown : GameStateWrite
    data object UndoUnavailable : GameStateWrite
    data object RecoveryCapacity : GameStateWrite
    /** A checked hide's scope authority changed since its selection was read (baseline 193); nothing was written. */
    data object ScopeChanged : GameStateWrite
    /** A checked hide's scope authority cannot be trusted now (baseline 193); nothing was written. */
    data object ScopeUnavailable : GameStateWrite
}

/** Transaction core only. The admitted store command and UI reconciliation are separate boundaries. */
internal object LibraryGameStateTransactions {
    private const val RECEIPT_BYTES = 256L
    private const val INVERSE_BYTES = 128L
    private const val LOCAL_KIND = "local_library"
    private const val PROVIDER_KIND = "provider_library"

    private data class Current(val favorite: Boolean?, val hidden: Boolean?, val link: Long,
        val favoriteRevision: Long, val hiddenRevision: Long, val stateRevision: Long) {
        fun value(field: GameStateField) = if (field == GameStateField.Favorite) favorite else hidden
        fun revision(field: GameStateField) = if (field == GameStateField.Favorite) favoriteRevision else hiddenRevision
    }

    private data class Identity(val kind: String, val canonicalGameId: String?,
        val linkRevision: Long, val tombstoned: Long)

    private data class Inverse(val gameId: String, val field: String, val beforeValue: Boolean?,
        val beforeRevision: Long, val afterRevision: Long, val linkRevision: Long)

    private fun nullableBoolean(value: Long?) = value?.let {
        check(it in 0L..1L)
        it == 1L
    }

    private suspend fun current(db: PooledConnection, id: UUID): Current? = db.usePrepared(
        "SELECT favorite,hidden,identityLinkRevision,favoriteRevision,hiddenRevision,stateRevision " +
            "FROM library_game_state WHERE gameId=?",
    ) { sql ->
        sql.bindText(1, id.toString())
        if (!sql.step()) null else Current(
            nullableBoolean(if (sql.isNull(0)) null else sql.getLong(0)),
            nullableBoolean(if (sql.isNull(1)) null else sql.getLong(1)),
            sql.getLong(2), sql.getLong(3), sql.getLong(4), sql.getLong(5),
        )
    }

    private suspend fun identity(db: PooledConnection, gameId: UUID): Identity? = db.usePrepared(
        "SELECT kind,canonicalGameId,linkRevision,tombstoned FROM game_identity WHERE gameId=?",
    ) { sql ->
        sql.bindText(1, gameId.toString())
        if (!sql.step()) null else Identity(sql.getText(0),
            if (sql.isNull(1)) null else sql.getText(1), sql.getLong(2), sql.getLong(3))
    }

    private suspend fun localPublished(db: PooledConnection, meta: StoreMeta, gameId: UUID): Boolean = db.usePrepared(
        "SELECT 1 FROM library_browse_head h JOIN library_browse_build b ON b.browseId=h.browseId " +
            "JOIN library_browse_entry e ON e.browseId=h.browseId " +
            "WHERE h.scopeKind='local_library' AND b.phase='published' AND b.activeSlot IS NULL " +
            "AND b.ownerGeneration=? AND e.gameId=? LIMIT 1",
    ) { sql ->
        sql.bindText(1, meta.generation); sql.bindText(2, gameId.toString()); sql.step()
    }

    /** The original local-only eligibility, unchanged; the checked hide's own route (baselines 193 and 300). */
    private suspend fun localEligible(db: PooledConnection, meta: StoreMeta, gameId: UUID,
        linkRevision: Long): GameStateWrite? {
        val identity = identity(db, gameId) ?: return GameStateWrite.IdentityChanged
        if (identity.kind != LOCAL_KIND || identity.canonicalGameId != null ||
            identity.linkRevision != linkRevision || identity.tombstoned != 0L
        ) return GameStateWrite.IdentityChanged
        return if (localPublished(db, meta, gameId)) null else GameStateWrite.NotPublished
    }

    /**
     * Generic set/undo eligibility (baseline 300): a direct local or provider canonical identity, then the fixed
     * strict link and exact published membership of [UnifiedLibraryGameAdmission]. Corruption the strict decoder finds
     * throws rather than becoming absence. The original direct-identity refusals keep their outcomes, and before the
     * first unified head an unpublished local identity keeps its original NotPublished ahead of the strict decoder;
     * neither admits anything the fixed admission would refuse.
     */
    private suspend fun eligible(db: PooledConnection, meta: StoreMeta, gameId: UUID,
        linkRevision: Long): GameStateWrite? {
        val identity = identity(db, gameId) ?: return GameStateWrite.IdentityChanged
        if ((identity.kind != LOCAL_KIND && identity.kind != PROVIDER_KIND) || identity.canonicalGameId != null ||
            identity.linkRevision != linkRevision || identity.tombstoned != 0L
        ) return GameStateWrite.IdentityChanged
        if (identity.kind == LOCAL_KIND && UnifiedLibraryQueries.head(db) == null &&
            !localPublished(db, meta, gameId)) return GameStateWrite.NotPublished
        if (UnifiedLibraryGameAdmission.canonicalLink(db, gameId) != linkRevision) return GameStateWrite.IdentityChanged
        return if (UnifiedLibraryGameAdmission.published(db, meta, gameId)) null else GameStateWrite.NotPublished
    }

    private suspend fun known(db: PooledConnection, operationId: UUID, gameId: UUID,
        field: GameStateField, linkRevision: Long, expectedRevision: Long, digest: String,
        revision: Long): GameStateWrite = db.usePrepared(
            "SELECT gameId,digest,fieldKind,identityLinkRevision,expectedFieldRevision," +
                "resultFieldRevision,resultStateRevision FROM library_game_state_receipt WHERE operationId=?",
    ) { sql ->
        sql.bindText(1, operationId.toString())
        if (!sql.step()) return@usePrepared GameStateWrite.OperationIdReused
        if (sql.getText(0) != gameId.toString() || sql.getText(1) != digest ||
            sql.getText(2) != field.wire || sql.getLong(3) != linkRevision ||
            sql.getLong(4) != expectedRevision || sql.getLong(5) != revision
        ) return@usePrepared GameStateWrite.OperationIdReused
        GameStateWrite.Durable(revision, sql.getLong(5), sql.getLong(6))
    }

    /** After COMMIT, the exact receipt confirms an acknowledgment even if a later edit changed the field. */
    suspend fun receiptMatches(db: PooledConnection, operationId: UUID, gameId: UUID,
        field: GameStateField, linkRevision: Long, expectedRevision: Long, digest: String,
        result: GameStateWrite.Durable): Boolean {
        val global = OperationReceipts.find(db, operationId) ?: return false
        return global.digest == digest && global.revision == result.revision &&
            known(db, operationId, gameId, field, linkRevision, expectedRevision, digest, result.revision) == result
    }

    suspend fun set(db: PooledConnection, meta: StoreMeta, command: GameStateSet,
        digest: String, now: Long): GameStateWrite {
        check(now > 0 && digest == command.digest())
        if (meta.generation != command.generation.toString()) return GameStateWrite.WrongGeneration
        OperationReceipts.find(db, command.operationId)?.let { receipt ->
            return if (receipt.digest == digest) known(db, command.operationId, command.gameId,
                command.field, command.identityLinkRevision, command.expectedFieldRevision, digest, receipt.revision)
            else GameStateWrite.OperationIdReused
        }
        return admitted(db, meta, command, digest, now, localOnly = false)
    }

    /**
     * A checked hide (baseline 193): the generation, then the exact receipt replay, then the scope authority, all
     * inside the caller's write transaction and before any receipt, inverse, count or choice is touched; only then the
     * same revision-checked path as [set], under the original local-only eligibility (baseline 300). A replay keeps
     * its committed outcome even after a later scope change.
     */
    suspend fun setChecked(db: PooledConnection, meta: StoreMeta, checked: CheckedGameStateSet,
        digest: String, now: Long): GameStateWrite {
        val command = checked.set
        check(now > 0 && digest == checked.digest())
        val receipt = OperationReceipts.find(db, command.operationId)
        return when {
            meta.generation != command.generation.toString() -> GameStateWrite.WrongGeneration
            receipt == null -> LibraryScopeAuthorities.check(db, command.generation, checked.authority)
                ?: admitted(db, meta, command, digest, now, localOnly = true)
            receipt.digest != digest -> GameStateWrite.OperationIdReused
            else -> known(db, command.operationId, command.gameId, command.field, command.identityLinkRevision,
                command.expectedFieldRevision, digest, receipt.revision)
        }
    }

    /**
     * [set]'s admitted path after its generation and replay checks (shared with [setChecked], 193). Only the
     * eligibility differs: [localOnly] keeps the checked hide's original local-only route.
     */
    private suspend fun admitted(db: PooledConnection, meta: StoreMeta, command: GameStateSet,
        digest: String, now: Long, localOnly: Boolean): GameStateWrite {
        val kept = OperationReceipts.admit(db, meta, command.epoch, RECEIPT_BYTES)
        val refusal = when {
            !kept -> GameStateWrite.OutcomeExpired
            localOnly -> localEligible(db, meta, command.gameId, command.identityLinkRevision)
            else -> eligible(db, meta, command.gameId, command.identityLinkRevision)
        }
        if (refusal != null) return refusal
        val before = current(db, command.gameId)
        val fieldRevision = before?.revision(command.field) ?: 0L
        return when {
            before != null && before.link != command.identityLinkRevision -> GameStateWrite.IdentityChanged
            fieldRevision != command.expectedFieldRevision -> GameStateWrite.Conflict(fieldRevision)
            else -> writeChoice(db, meta, command.operationId, command.gameId, command.field,
                command.identityLinkRevision, fieldRevision, command.value, digest, now, before, null)
        }
    }

    suspend fun undo(db: PooledConnection, meta: StoreMeta, command: GameStateUndo,
        digest: String, now: Long): GameStateWrite {
        check(now > 0 && digest == command.digest())
        if (meta.generation != command.generation.toString()) return GameStateWrite.WrongGeneration
        OperationReceipts.find(db, command.operationId)?.let { receipt ->
            return if (receipt.digest == digest) known(db, command.operationId, command.gameId,
                command.field, command.identityLinkRevision, command.targetRevision, digest, receipt.revision)
            else GameStateWrite.OperationIdReused
        }
        if (!OperationReceipts.admit(db, meta, command.epoch, RECEIPT_BYTES)) return GameStateWrite.OutcomeExpired
        UndoJournal.prune(db, now)
        val target = UndoJournal.records(db).singleOrNull {
            it.id == command.targetOperationId && it.revision == command.targetRevision
        } ?: return GameStateWrite.UndoUnavailable
        val inverse = db.usePrepared(
            "SELECT gameId,fieldKind,beforeValue,beforeFieldRevision,afterFieldRevision,identityLinkRevision " +
                "FROM library_game_state_undo WHERE operationId=?",
        ) { sql ->
            sql.bindText(1, target.id.toString())
            if (!sql.step()) null else Inverse(sql.getText(0), sql.getText(1),
                nullableBoolean(if (sql.isNull(2)) null else sql.getLong(2)),
                sql.getLong(3), sql.getLong(4), sql.getLong(5))
        } ?: return GameStateWrite.UndoUnavailable
        if (inverse.gameId != command.gameId.toString() || inverse.field != command.field.wire ||
            inverse.afterRevision != command.targetRevision || inverse.linkRevision != command.identityLinkRevision ||
            inverse.beforeRevision !in 0 until inverse.afterRevision
        ) return GameStateWrite.UndoUnavailable
        val eligibility = eligible(db, meta, command.gameId, command.identityLinkRevision)
        if (eligibility != null) {
            if (!UndoJournal.protect(db, target)) return GameStateWrite.RecoveryCapacity
            return eligibility
        }
        val before = current(db, command.gameId)
        if (before?.link != command.identityLinkRevision) {
            if (!UndoJournal.protect(db, target)) return GameStateWrite.RecoveryCapacity
            return GameStateWrite.IdentityChanged
        }
        val actualRevision = before.revision(command.field)
        if (actualRevision != inverse.afterRevision) {
            if (!UndoJournal.protect(db, target)) return GameStateWrite.RecoveryCapacity
            return GameStateWrite.Conflict(actualRevision)
        }
        return writeChoice(db, meta, command.operationId, command.gameId, command.field,
            command.identityLinkRevision, actualRevision, inverse.beforeValue, digest, now, before, target.id)
    }

    private suspend fun writeChoice(db: PooledConnection, meta: StoreMeta, operationId: UUID,
        gameId: UUID, field: GameStateField, linkRevision: Long, expectedFieldRevision: Long,
        value: Boolean?, digest: String, now: Long, before: Current?, targetOperationId: UUID?): GameStateWrite {
        check((before?.revision(field) ?: 0L) == expectedFieldRevision)
        val beforeClock = checkNotNull(LibraryGameStateEpoch.current(db))
        check(meta.revision < Long.MAX_VALUE)
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        val revision = meta.revision + 1
        val favorite = if (field == GameStateField.Favorite) value else before?.favorite
        val hidden = if (field == GameStateField.Hidden) value else before?.hidden
        val favoriteRevision = if (field == GameStateField.Favorite) revision else before?.favoriteRevision ?: 0L
        val hiddenRevision = if (field == GameStateField.Hidden) revision else before?.hiddenRevision ?: 0L
        db.usePrepared(
            "INSERT INTO library_game_state VALUES (?,?,?,?,?,?,?) ON CONFLICT(gameId) DO UPDATE SET " +
                "favorite=excluded.favorite,hidden=excluded.hidden,identityLinkRevision=excluded.identityLinkRevision," +
                "favoriteRevision=excluded.favoriteRevision,hiddenRevision=excluded.hiddenRevision,stateRevision=excluded.stateRevision",
        ) { sql ->
            sql.bindText(1, gameId.toString())
            if (favorite == null) sql.bindNull(2) else sql.bindLong(2, if (favorite) 1 else 0)
            if (hidden == null) sql.bindNull(3) else sql.bindLong(3, if (hidden) 1 else 0)
            sql.bindLong(4, linkRevision)
            sql.bindLong(5, favoriteRevision)
            sql.bindLong(6, hiddenRevision)
            sql.bindLong(7, revision)
            sql.step()
        }
        TransactionProbe.reached(TransactionStep.AfterFieldWrite)
        LibraryBrowseChoiceCounts.choice(db,gameId.toString(),beforeClock,
            before?.favorite,before?.hidden,favorite,hidden,meta)
        if (targetOperationId != null) UndoJournal.delete(db, targetOperationId)
        db.usePrepared("INSERT INTO undo_operation VALUES (?,?,?, ?,0)") { sql ->
            sql.bindText(1, operationId.toString()); sql.bindLong(2, revision)
            sql.bindLong(3, now); sql.bindLong(4, INVERSE_BYTES); sql.step()
        }
        db.usePrepared("INSERT INTO library_game_state_undo VALUES (?,?,?,?,?,?,?)") { sql ->
            sql.bindText(1, operationId.toString()); sql.bindText(2, gameId.toString())
            sql.bindText(3, field.wire)
            val prior = before?.value(field)
            if (prior == null) sql.bindNull(4) else sql.bindLong(4, if (prior) 1 else 0)
            sql.bindLong(5, expectedFieldRevision); sql.bindLong(6, revision)
            sql.bindLong(7, linkRevision); sql.step()
        }
        UndoJournal.prune(db, now)
        OperationReceipts.record(db, operationId, digest, meta.epoch, revision, RECEIPT_BYTES)
        db.usePrepared("INSERT INTO library_game_state_receipt VALUES (?,?,?,?,?,?,?,?,?,?)") { sql ->
            sql.bindText(1, operationId.toString()); sql.bindText(2, gameId.toString())
            sql.bindText(3, digest); sql.bindText(4, field.wire)
            sql.bindLong(5, linkRevision); sql.bindLong(6, expectedFieldRevision)
            sql.bindLong(7, revision); sql.bindLong(8, revision)
            sql.bindLong(9, now); sql.bindLong(10, RECEIPT_BYTES); sql.step()
        }
        TransactionProbe.reached(TransactionStep.AfterReceiptWrite)
        val after = checkNotNull(current(db, gameId))
        check(after.value(field) == value && after.revision(field) == revision &&
            after.stateRevision == revision && after.link == linkRevision)
        val clock = LibraryGameStateEpoch.current(db)
        check(clock == beforeClock + 1)
        check(known(db, operationId, gameId, field, linkRevision,
            expectedFieldRevision, digest, revision) is GameStateWrite.Durable)
        return GameStateWrite.Durable(revision, revision, revision)
    }
}
