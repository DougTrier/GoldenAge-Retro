/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import androidx.room.Transactor
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.util.UUID

/** Inactive cleanup only, under vault admission and the actual bound ordinary namespace guard. */
internal class VaultProviderAbandonment(private val files: VaultFiles, private val cipher: KeystoreRecords) {
    suspend fun abandon(writer: Transactor, meta: VaultSql.Meta, epoch: UUID, operation: UUID, ordinary: ProviderStore) {
        val op = VaultSql.operation(writer, epoch, operation) ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
        val generation = VaultSql.generation(writer, op.generation)
        val binding = VaultSql.binding(writer, op.binding) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        if (op.kind != SecretOperationKind.Put.wire.toInt() || binding.purpose != SecretPurpose.ProviderCredential.wire.toInt()) {
            VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        }
        VaultSql.requireState(generation.binding == op.binding && generation.originEpoch == epoch &&
            generation.originOperation == operation && generation.state == op.phase &&
            op.expectedSecret < Long.MAX_VALUE && generation.revision == op.expectedSecret + 1)
        if (generation.state !in setOf(VaultSql.STAGED, VaultSql.REFERENCED, VaultSql.REVOKING, VaultSql.FORGOTTEN)) {
            VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        }
        VaultSql.requireState(VaultSql.scalar(writer, "SELECT COUNT(*) FROM secret_bindings WHERE currentGeneration=?") {
            bindBlob(1, VaultSql.bytes(generation.id))
        } == 0L)
        if (generation.state in VaultSql.STAGED..VaultSql.REFERENCED) {
            VaultSql.requireState(generation.lastError == null && op.terminal == null)
        } else {
            VaultSql.requireState(generation.lastError == VaultSql.PROVIDER_ABANDONMENT &&
                op.terminal == if (generation.state == VaultSql.FORGOTTEN) VaultSql.ABANDONED_PROVIDER else null)
        }
        if (generation.state == VaultSql.FORGOTTEN) return // Historical completion, never another deletion.
        val reference = ProviderCredentialReference(meta.vault, generation.id, generation.revision)
        ordinary.withCredentialReferences(reference) { present ->
            if (present) VaultAdmission.reject(VaultJournalFailure.Conflict)
            if (generation.state != VaultSql.REVOKING) {
                transition(writer, epoch, operation, generation, complete = false)
            }
            VaultJournalProbe.reached(VaultJournalStep.ProviderAbandonFenced)
            cryptoValue(cipher.deleteRevoked(generation.key), VaultJournalFailure.ReauthenticationRequired)
            VaultJournalProbe.reached(VaultJournalStep.ProviderAbandonKeyDeleted)
            fileValue(files.removeRevokedReservation(generation.record))
            VaultJournalProbe.reached(VaultJournalStep.ProviderAbandonFilesRemoved)
            transition(writer, epoch, operation, generation, complete = true)
            VaultJournalProbe.reached(VaultJournalStep.ProviderAbandonCommitted)
        }
    }

    private suspend fun transition(writer: Transactor, epoch: UUID, operation: UUID,
        generation: VaultSql.Generation, complete: Boolean) = writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
        val meta = VaultSql.meta(this) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        if (meta.revision >= Long.MAX_VALUE - if (complete) 0 else 1) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
        val expected = if (complete) VaultSql.REVOKING else generation.state
        val next = if (complete) VaultSql.FORGOTTEN else VaultSql.REVOKING
        VaultSql.execute(this, "UPDATE secret_generations SET state=?,lastError=2 WHERE generation=? AND state=?") {
            bindLong(1, next.toLong()); bindBlob(2, VaultSql.bytes(generation.id)); bindLong(3, expected.toLong())
        }
        changedOne(this)
        VaultSql.execute(this, "UPDATE secret_operations SET phase=?,ordinaryReferenceReceipt=NULL,terminalResult=? " +
            "WHERE epoch=? AND operation=? AND phase=? AND terminalResult IS NULL") {
            bindLong(1, next.toLong())
            if (complete) bindLong(2, VaultSql.ABANDONED_PROVIDER.toLong()) else bindNull(2)
            bindBlob(3, VaultSql.bytes(epoch)); bindBlob(4, VaultSql.bytes(operation)); bindLong(5, expected.toLong())
        }
        changedOne(this)
        VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
        VaultJournalProbe.reached(if (complete) VaultJournalStep.BeforeProviderAbandonCommit else VaultJournalStep.BeforeProviderAbandonFenceCommit)
    }

    private suspend fun changedOne(db: androidx.room.PooledConnection) =
        VaultSql.requireState(VaultSql.scalar(db, "SELECT changes()") == 1L)
}
