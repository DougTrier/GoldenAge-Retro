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
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import java.util.UUID

/** Missing request equality is explicit recovery, never permission to replay a supplied payload. */
internal object VaultLostAdmission {
    /** Revalidated inside every serialized recovery call; no caller-supplied key-health flag. */
    suspend fun requireMissing(db: PooledConnection, meta: VaultSql.Meta, expected: UUID, mac: KeystoreRequestMac) {
        if (meta.epoch != expected) VaultAdmission.reject(VaultJournalFailure.Expired)
        val epoch = VaultSql.epoch(db, expected)
        VaultSql.requireState(epoch.state == VaultSql.OPEN && epoch.ordinal > meta.retiredThrough && epoch.ordinal < meta.nextOrdinal)
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM vault_meta") == 1L &&
            VaultSql.scalar(db, "SELECT COUNT(*) FROM admission_epochs WHERE state=2") == 1L)
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM vault_meta WHERE " +
            "typeof(schemaVersion)='integer' AND typeof(recoveryState)='integer' AND typeof(revision)='integer' " +
            "AND typeof(nextOrdinal)='integer' AND typeof(retiredThrough)='integer'") == 1L)
        VaultSql.requireState(VaultSql.scalar(db,
            "SELECT COUNT(*) FROM admission_epochs WHERE epoch=? AND typeof(ordinal)='integer' AND typeof(state)='integer'",
        ) { bindBlob(1, VaultSql.bytes(expected)) } == 1L)
        val observed = mac.inspect(epoch.key)
        if (observed is VaultCryptoResult.Failure && observed.reason == CryptoFailure.MissingKey) return
        cryptoValue(observed, VaultJournalFailure.EpochKeyUnavailable)
        VaultAdmission.reject(VaultJournalFailure.Conflict) // A healthy alias uses normal exact-request APIs.
    }

    /** Work in flight only: a saved draft needs no resolution and moves to the restored epoch (INV-383). */
    suspend fun inspect(db: PooledConnection, meta: VaultSql.Meta, mac: KeystoreRequestMac): VaultAdmissionRecovery {
        requireMissing(db, meta, meta.epoch, mac)
        val operations = db.usePrepared(
            "SELECT epoch,operation FROM secret_operations WHERE ${VaultSql.IN_FLIGHT} ORDER BY ordinal LIMIT 33",
        ) { statement ->
            buildList {
                while (statement.step()) {
                    VaultSql.requireState(VaultSql.id(statement.getBlob(0)) == meta.epoch)
                    add(VaultSql.id(statement.getBlob(1)))
                }
            }
        }
        VaultSql.requireState(operations.size <= MAX_PENDING)
        val pending = operations.map { pending(db, meta, it) }
        return VaultAdmissionRecovery(meta.vault, meta.epoch, meta.revision, pending)
    }

    /** Validates a stored intent; callers separately establish their current key/owner authority. */
    suspend fun pending(db: PooledConnection, meta: VaultSql.Meta, operation: UUID): VaultPendingRecovery {
        val op = VaultSql.operation(db, meta.epoch, operation) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        val generation = VaultSql.generation(db, op.generation)
        val binding = VaultSql.binding(db, op.binding) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        val purpose = SecretPurpose.entries.single { it.wire.toInt() == binding.purpose }
        val kind = SecretOperationKind.entries.single { it.wire.toInt() == op.kind }
        VaultSql.requireState(op.terminal == null && generation.binding == op.binding && generation.state == op.phase)
        if (kind == SecretOperationKind.Forget) validateForget(op, generation, binding)
        else validatePut(meta.epoch, operation, op, generation, binding)
        val context = VaultContext(meta.vault, op.binding, generation.id, generation.revision, purpose)
        return VaultPendingRecovery(operation, context, kind, op.phase)
    }

    private fun validateForget(op: VaultSql.Operation, generation: VaultSql.Generation, binding: VaultSql.Binding) {
        VaultSql.requireState(binding.purpose == SecretPurpose.ProviderCredential.wire.toInt() &&
            op.phase == VaultSql.REVOKING && generation.lastError == VaultSql.EXPLICIT_FORGET &&
            op.expectedSecret == generation.revision && op.expectedBinding > 0 && binding.currentGeneration == generation.id)
    }

    private fun validatePut(epoch: UUID, operation: UUID, op: VaultSql.Operation,
        generation: VaultSql.Generation, binding: VaultSql.Binding) {
        VaultSql.requireState((op.kind == SecretOperationKind.Draft.wire.toInt()) ==
            (binding.purpose == SecretPurpose.SecretDraft.wire.toInt()))
        VaultSql.requireState(generation.originEpoch == epoch && generation.originOperation == operation &&
            op.expectedSecret < Long.MAX_VALUE && generation.revision == op.expectedSecret + 1)
        VaultSql.requireState(op.expectedBinding > 0 || op.expectedSecret == 0L)
        if (op.phase == VaultSql.REVOKING) {
            VaultSql.requireState(generation.lastError in setOf(VaultSql.ABANDONED_RESERVATION, VaultSql.PROVIDER_ABANDONMENT))
            if (generation.lastError == VaultSql.PROVIDER_ABANDONMENT) {
                VaultSql.requireState(binding.purpose == SecretPurpose.ProviderCredential.wire.toInt())
            }
        } else VaultSql.requireState(op.phase in VaultSql.RESERVED..VaultSql.REFERENCED && generation.lastError == null)
    }

    private const val MAX_PENDING = 32
}
