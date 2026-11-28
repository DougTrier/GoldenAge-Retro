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
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.security.MessageDigest
import java.util.UUID

/** Exact owned cleanup only for generations that never returned a Staged handle. INV-91/113. */
internal class VaultAbandonment(private val files: VaultFiles, private val cipher: KeystoreRecords) {
    suspend fun inspect(db: PooledConnection, request: SecretRequest, mac: ByteArray): VaultSql.Generation {
        val identity = request.identity
        val operation = VaultSql.operation(db, identity.epoch, identity.operation)
            ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
        if (!MessageDigest.isEqual(operation.mac, mac)) VaultAdmission.reject(VaultJournalFailure.Conflict)
        VaultSql.requireState(operation.binding == identity.binding && operation.kind == identity.kind.wire.toInt() &&
            operation.expectedBinding == identity.expectedBindingRevision && operation.expectedSecret == identity.expectedSecretRevision)
        val binding = VaultSql.binding(db, identity.binding)
        VaultSql.requireState(binding != null && binding.purpose == identity.purpose.wire.toInt())
        return inspectStored(db, identity.epoch, identity.operation)
    }

    /** Explicit lost-admission callers must first prove actual MissingKey under the same admission lock. */
    suspend fun inspectStored(db: PooledConnection, epoch: UUID, id: UUID): VaultSql.Generation {
        val operation = VaultSql.operation(db, epoch, id) ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
        val generation = VaultSql.generation(db, operation.generation)
        val binding = VaultSql.binding(db, operation.binding) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        validateOrigin(epoch, id, operation, generation, binding)
        if (generation.state !in setOf(VaultSql.RESERVED, VaultSql.REVOKING, VaultSql.FORGOTTEN)) {
            VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        }
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_bindings WHERE currentGeneration=?") {
            bindBlob(1, VaultSql.bytes(generation.id))
        } == 0L)
        if (generation.state == VaultSql.RESERVED) VaultSql.requireState(generation.lastError == null && operation.terminal == null)
        else VaultSql.requireState(generation.lastError == VaultSql.ABANDONED_RESERVATION &&
            operation.terminal == if (generation.state == VaultSql.FORGOTTEN) VaultSql.ABANDONED_RESERVATION else null)
        return generation
    }

    private fun validateOrigin(epoch: UUID, id: UUID, operation: VaultSql.Operation,
        generation: VaultSql.Generation, binding: VaultSql.Binding) {
        VaultSql.requireState(operation.kind in SecretOperationKind.Put.wire..SecretOperationKind.Draft.wire)
        VaultSql.requireState((operation.kind == SecretOperationKind.Draft.wire.toInt()) ==
            (binding.purpose == SecretPurpose.SecretDraft.wire.toInt()))
        VaultSql.requireState(operation.expectedBinding > 0 || operation.expectedSecret == 0L)
        VaultSql.requireState(operation.expectedSecret < Long.MAX_VALUE && generation.revision == operation.expectedSecret + 1 &&
            generation.binding == operation.binding && generation.state == operation.phase &&
            generation.originEpoch == epoch && generation.originOperation == id)
    }

    /** Shared normal/recovery protocol: durable fence, exact owned cleanup, then durable terminal evidence. */
    suspend fun cleanup(writer: Transactor, epoch: UUID, operation: UUID, generation: VaultSql.Generation) {
        if (generation.state == VaultSql.FORGOTTEN) return
        if (generation.state == VaultSql.RESERVED) writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            transition(this, epoch, operation, generation, complete = false)
            VaultJournalProbe.reached(VaultJournalStep.BeforeAbandonFenceCommit)
        }
        VaultJournalProbe.reached(VaultJournalStep.AbandonFenced)
        cryptoValue(cipher.deleteRevoked(generation.key), VaultJournalFailure.ReauthenticationRequired)
        VaultJournalProbe.reached(VaultJournalStep.AbandonKeyDeleted)
        fileValue(files.removeRevokedReservation(generation.record))
        VaultJournalProbe.reached(VaultJournalStep.AbandonFilesRemoved)
        writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            transition(this, epoch, operation, generation, complete = true)
            VaultJournalProbe.reached(VaultJournalStep.BeforeAbandonCommit)
        }
        VaultJournalProbe.reached(VaultJournalStep.AbandonCommitted)
    }

    /** Caller holds the writer IMMEDIATE transaction; fence is durable before deletion. */
    private suspend fun transition(db: PooledConnection, epoch: UUID, operation: UUID, generation: VaultSql.Generation, complete: Boolean) {
        val meta = VaultSql.meta(db) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        // Reserve both increments before starting cleanup, including after a lost reply.
        if (meta.revision >= Long.MAX_VALUE - if (complete) 0 else 1) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
        val expected = if (complete) VaultSql.REVOKING else VaultSql.RESERVED
        val next = if (complete) VaultSql.FORGOTTEN else VaultSql.REVOKING
        VaultSql.execute(db, "UPDATE secret_generations SET state=?,lastError=1 WHERE generation=? AND state=?") {
            bindLong(1, next.toLong()); bindBlob(2, VaultSql.bytes(generation.id)); bindLong(3, expected.toLong())
        }
        VaultSql.requireState(VaultSql.scalar(db, "SELECT changes()") == 1L)
        VaultSql.execute(db, "UPDATE secret_operations SET phase=?,terminalResult=? WHERE epoch=? AND operation=? AND phase=?") {
            bindLong(1, next.toLong())
            if (complete) bindLong(2, VaultSql.ABANDONED_RESERVATION.toLong()) else bindNull(2)
            bindBlob(3, VaultSql.bytes(epoch)); bindBlob(4, VaultSql.bytes(operation))
            bindLong(5, expected.toLong())
        }
        VaultSql.requireState(VaultSql.scalar(db, "SELECT changes()") == 1L)
        VaultSql.execute(db, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
    }
}
