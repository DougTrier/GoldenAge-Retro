/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import androidx.room.PooledConnection
import androidx.room.Transactor
import androidx.sqlite.SQLiteStatement
import androidx.room.execSQL
import java.nio.ByteBuffer
import java.util.UUID

/** Schema-specific bounded reads/writes; every decoded opaque identity is length checked. */
internal object VaultSql {
    const val PREPARING = 1
    const val OPEN = 2
    const val RESERVED = 1
    const val STAGED = 2
    const val REFERENCED = 3
    const val ACTIVE = 4
    const val ACTIVATED = 2
    const val REVOKING = 5
    const val FORGOTTEN = 6
    const val ABANDONED_RESERVATION = 1
    const val PROVIDER_ABANDONMENT = 2
    const val ABANDONED_PROVIDER = 3
    const val REPLACED = 3
    const val EXPLICIT_FORGET = 4
    const val FORGOTTEN_PROVIDER = 4
    const val RECEIPT_BYTES = 512L

    /**
     * A saved draft's receipt, as a `secret_operations` condition: a Draft that reached Staged.
     *
     * A draft has no activation step, so Staged is where its save **finishes** (baseline 10 §5),
     * and this receipt stays open only because it names which save is current. It is the person's
     * kept text, not work in flight: it moves to each new epoch with the rotation fence and never
     * counts against the pending-operation budget (INV-383).
     */
    val SAVED_DRAFT = "kind=${SecretOperationKind.Draft.wire} AND phase=$STAGED AND terminalResult IS NULL"

    /** Receipts of work still in flight: every nonterminal receipt except a saved draft (INV-383). */
    val IN_FLIGHT = "terminalResult IS NULL AND NOT ($SAVED_DRAFT)"

    suspend fun execute(db: PooledConnection, sql: String, bind: SQLiteStatement.() -> Unit = {}) {
        db.usePrepared(sql) { it.bind(); it.step() }
    }

    suspend fun scalar(db: PooledConnection, sql: String, bind: SQLiteStatement.() -> Unit = {}): Long =
        db.usePrepared(sql) { it.bind(); requireState(it.step()); it.getLong(0) }

    suspend fun qualify(writer: Transactor): VaultWriterPolicy {
        requireState(!writer.inTransaction())
        writer.execSQL("PRAGMA synchronous = FULL")
        writer.execSQL("PRAGMA foreign_keys = ON")
        writer.execSQL("PRAGMA busy_timeout = 250")
        writer.execSQL("PRAGMA wal_autocheckpoint = 1000")
        val sync = scalar(writer, "PRAGMA synchronous")
        val foreignKeys = scalar(writer, "PRAGMA foreign_keys")
        val journal = writer.usePrepared("PRAGMA journal_mode") { requireState(it.step()); it.getText(0) }
        val sqlite = writer.usePrepared("SELECT sqlite_version()") { requireState(it.step()); it.getText(0) }
        requireState(sync == 2L && foreignKeys == 1L && journal == "wal")
        return VaultWriterPolicy(sync, foreignKeys, journal, sqlite)
    }

    class Meta(val vault: UUID, val epoch: UUID, val revision: Long, val nextOrdinal: Long, val retiredThrough: Long)
    class Epoch(val id: UUID, val ordinal: Long, val key: EpochKey, val state: Int)
    class Generation(val id: UUID, val binding: UUID, val revision: Long, val key: GenerationKey,
        val record: UUID, val state: Int, val bytes: Long, val originEpoch: UUID?, val originOperation: UUID?, val lastError: Int? = null)
    class Operation(val generation: UUID, val mac: ByteArray, val phase: Int, val binding: UUID, val kind: Int,
        val expectedBinding: Long, val expectedSecret: Long, val terminal: Int?, val proof: ByteArray?)
    class Binding(val purpose: Int, val revision: Long, val currentGeneration: UUID?, val secretRevision: Long)

    suspend fun meta(db: PooledConnection): Meta? = db.usePrepared(
        "SELECT schemaVersion,vaultId,admissionEpoch,revision,nextOrdinal,retiredThrough,recoveryState FROM vault_meta WHERE id=1",
    ) {
        if (!it.step()) return@usePrepared null
        requireState(it.getLong(0) == 3L && it.getLong(6) == 0L)
        val result = Meta(id(it.getBlob(1)), id(it.getBlob(2)), it.getLong(3), it.getLong(4), it.getLong(5))
        requireState(result.revision >= 0 && result.nextOrdinal > 0 && result.retiredThrough >= 0 && !it.step())
        result
    }

    suspend fun epoch(db: PooledConnection, id: UUID): Epoch = db.usePrepared(
        "SELECT ordinal,keyId,state FROM admission_epochs WHERE epoch=?",
    ) {
        it.bindBlob(1, bytes(id))
        requireState(it.step())
        val result = Epoch(id, it.getLong(0), EpochKey(id(it.getBlob(1))), enumValue(it.getLong(2), 4))
        requireState(result.ordinal > 0 && result.state in 1..4)
        result
    }

    suspend fun binding(db: PooledConnection, id: UUID): Binding? = db.usePrepared(
        "SELECT purpose,bindingRevision,currentGeneration,secretRevision,typeof(secretRevision) FROM secret_bindings WHERE binding=?",
    ) {
        it.bindBlob(1, bytes(id))
        if (!it.step()) return@usePrepared null
        val result = Binding(enumValue(it.getLong(0), 3), it.getLong(1), if (it.isNull(2)) null else id(it.getBlob(2)), it.getLong(3))
        requireState(result.purpose in 1..3 && result.revision >= 0 && result.secretRevision >= 0 && it.getText(4) == "integer")
        result
    }

    suspend fun operation(db: PooledConnection, epoch: UUID, operation: UUID): Operation? = db.usePrepared(
        "SELECT generation,requestMac,phase,binding,kind,expectedBindingRevision,expectedSecretRevision," +
            "substr(ordinaryReferenceReceipt,1,50),terminalResult,encodedBytes,typeof(ordinaryReferenceReceipt)," +
            "length(ordinaryReferenceReceipt) FROM secret_operations WHERE epoch=? AND operation=?",
    ) {
        it.bindBlob(1, bytes(epoch)); it.bindBlob(2, bytes(operation))
        if (!it.step()) return@usePrepared null
        requireState(!it.isNull(0))
        val result = Operation(id(it.getBlob(0)), it.getBlob(1), enumValue(it.getLong(2), 6),
            id(it.getBlob(3)), enumValue(it.getLong(4), 3), it.getLong(5), it.getLong(6),
            if (it.isNull(8)) null else enumValue(it.getLong(8), 4),
            if (it.isNull(7)) null else {
                requireState(it.getText(10) == "blob" && it.getLong(11) == 49L); it.getBlob(7)
            })
        requireState(result.mac.size == 32 && result.phase in 1..6 && result.kind in 1..3 &&
            result.expectedBinding >= 0 && result.expectedSecret >= 0)
        requireState(it.getLong(9) == RECEIPT_BYTES)
        if (result.phase in RESERVED..STAGED) requireState(it.isNull(7) && it.isNull(8))
        if (result.phase == REFERENCED) requireState(result.proof != null && result.terminal == null)
        if (result.phase == ACTIVE) requireState(result.proof != null && result.terminal == ACTIVATED)
        if (result.phase in REVOKING..FORGOTTEN) requireState(it.isNull(7))
        result
    }

    /**
     * The single staged generation of a binding, or null when there is none **or more than one**.
     *
     * A draft never undergoes provider-style activation, so its binding keeps no current pointer
     * and the staged generation is the draft. Two staged generations mean the product does not
     * know which text is current, and guessing would restore the wrong one; the caller refuses
     * instead.
     */
    suspend fun soleStagedGeneration(db: PooledConnection, binding: UUID): Generation? = db.usePrepared(
        "SELECT generation FROM secret_generations WHERE binding=? AND state=$STAGED LIMIT 2",
    ) {
        it.bindBlob(1, bytes(binding))
        if (!it.step()) return@usePrepared null
        val only = id(it.getBlob(0))
        if (it.step()) null else only
    }?.let { generation(db, it) }

    suspend fun generation(db: PooledConnection, generation: UUID): Generation = db.usePrepared(
        "SELECT binding,secretRevision,keyId,recordId,state,encodedBytes,envelopeVersion,originEpoch,originOperation,lastError " +
            "FROM secret_generations WHERE generation=?",
    ) {
        it.bindBlob(1, bytes(generation))
        requireState(it.step())
        val result = Generation(generation, id(it.getBlob(0)), it.getLong(1), GenerationKey(id(it.getBlob(2))),
            id(it.getBlob(3)), enumValue(it.getLong(4), 6), it.getLong(5),
            if (it.isNull(7)) null else id(it.getBlob(7)), if (it.isNull(8)) null else id(it.getBlob(8)),
            if (it.isNull(9)) null else enumValue(it.getLong(9), 4))
        requireState(result.revision > 0 && result.state in 1..6 &&
            result.bytes in 38..SecretEnvelope.MAX_ENVELOPE.toLong() && it.getLong(6) == 1L)
        result
    }

    fun bytes(id: UUID): ByteArray = ByteBuffer.allocate(16).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).array()
    fun id(bytes: ByteArray): UUID {
        requireState(bytes.size == 16)
        val buffer = ByteBuffer.wrap(bytes)
        return UUID(buffer.long, buffer.long)
    }

    fun requireState(valid: Boolean) {
        if (!valid) throw VaultJournalProblem(VaultJournalFailure.RecoveryRequired)
    }

    private fun enumValue(value: Long, maximum: Int): Int {
        requireState(value in 1..maximum.toLong())
        return value.toInt()
    }
}

/** Controlled rejection at the journal boundary; never serialized with a raw cause. */
internal class VaultJournalProblem(val reason: VaultJournalFailure) : RuntimeException()
