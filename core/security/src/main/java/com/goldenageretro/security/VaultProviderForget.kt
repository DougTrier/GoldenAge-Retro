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
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.persistence.ProviderReferenceClear
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.security.MessageDigest
import java.util.UUID

/** Durable exact intent precedes cancellation/deletion; completion retains binding revision history. */
internal class VaultProviderForget(private val files: VaultFiles, private val mac: KeystoreRequestMac,
    private val cipher: KeystoreRecords, private val leases: ProviderSecretLeases) {
    suspend fun observe(db: PooledConnection, meta: VaultSql.Meta, provider: UUID,
        ordinary: ProviderStore): ProviderForgetTarget? {
        VaultProviderOwnership.requireOwner(db, ordinary)
        val binding = VaultSql.binding(db, provider) ?: return null
        val id = binding.currentGeneration ?: return null
        val generation = VaultSql.generation(db, id)
        requireCurrent(binding, generation, provider)
        return ordinary.withCurrent(provider) {
            ProviderForgetTarget(meta.vault, meta.epoch, provider, id, binding.revision, binding.secretRevision)
        }
    }

    suspend fun forget(writer: Transactor, meta: VaultSql.Meta, request: SecretRequest,
        ordinary: ProviderStore): ProviderForgetReceipt {
        VaultProviderOwnership.requireOwner(writer, ordinary)
        val identity = request.identity
        if (identity.kind != SecretOperationKind.Forget || identity.purpose != SecretPurpose.ProviderCredential ||
            identity.vault != meta.vault) VaultAdmission.reject(VaultJournalFailure.Invalid)
        val epoch = currentEpoch(writer, meta, identity.epoch)
        val digest = cryptoValue(mac.digest(epoch.key, request), VaultJournalFailure.EpochKeyUnavailable)
        val known = VaultSql.operation(writer, identity.epoch, identity.operation)
        if (known != null) {
            if (!MessageDigest.isEqual(known.mac, digest)) VaultAdmission.reject(VaultJournalFailure.Conflict)
            VaultSql.requireState(known.binding == identity.binding && known.expectedBinding == identity.expectedBindingRevision &&
                known.expectedSecret == identity.expectedSecretRevision && known.kind == SecretOperationKind.Forget.wire.toInt())
        } else {
            val binding = VaultSql.binding(writer, identity.binding) ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
            val target = binding.currentGeneration ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
            val generation = VaultSql.generation(writer, target)
            requireCurrent(binding, generation, identity.binding)
            if (binding.revision != identity.expectedBindingRevision || generation.revision != identity.expectedSecretRevision) {
                VaultAdmission.reject(VaultJournalFailure.Conflict)
            }
            requireTarget(request, target)
            ordinary.withCurrent(identity.binding) {
                writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                    admit(this, meta, request.identity, digest, generation)
                    VaultJournalProbe.reached(VaultJournalStep.BeforeForgetFenceCommit)
                }
            }
            VaultJournalProbe.reached(VaultJournalStep.ForgetFenced)
        }
        return resume(writer, metadata(writer), identity.epoch, identity.operation, ordinary)
    }

    /** Known intent may finish without its equality-MAC key; this path can never admit a request. */
    suspend fun resume(writer: Transactor, meta: VaultSql.Meta, epoch: UUID, operation: UUID,
        ordinary: ProviderStore): ProviderForgetReceipt {
        VaultProviderOwnership.requireOwner(writer, ordinary)
        currentEpoch(writer, meta, epoch)
        val op = VaultSql.operation(writer, epoch, operation) ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
        val generation = VaultSql.generation(writer, op.generation)
        val binding = VaultSql.binding(writer, op.binding) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        validateReceipt(op, generation, binding)
        val context = VaultContext(meta.vault, op.binding, generation.id, generation.revision, SecretPurpose.ProviderCredential)
        val receipt = ProviderForgetReceipt(context, operation)
        if (op.phase == VaultSql.FORGOTTEN) return receipt // No ordinary clear/cancellation on historical replay.
        VaultSql.requireState(binding.currentGeneration == generation.id && binding.secretRevision == generation.revision &&
            binding.revision == op.expectedBinding)
        VaultSql.requireState(VaultSql.scalar(writer, "SELECT COUNT(*) FROM secret_bindings WHERE currentGeneration=?") {
            bindBlob(1, VaultSql.bytes(generation.id))
        } == 1L)
        leases.cancelGeneration(generation.id)
        if (leases.hasGeneration(generation.id)) VaultAdmission.reject(VaultJournalFailure.Busy)
        if (meta.revision == Long.MAX_VALUE) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
        val reference = ProviderCredentialReference(meta.vault, generation.id, generation.revision)
        if (ordinary.clearCredentialReference(op.binding, reference) == ProviderReferenceClear.Capacity) {
            VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
        }
        VaultJournalProbe.reached(VaultJournalStep.ForgetOrdinaryCleared)
        ordinary.withCredentialReferences(reference) { present ->
            if (present) VaultAdmission.reject(VaultJournalFailure.Conflict)
            cryptoValue(cipher.deleteRevoked(generation.key), VaultJournalFailure.ReauthenticationRequired)
            VaultJournalProbe.reached(VaultJournalStep.ForgetKeyDeleted)
            fileValue(files.removeRevokedReservation(generation.record))
            VaultJournalProbe.reached(VaultJournalStep.ForgetFilesRemoved)
            writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                complete(this, epoch, operation, op, generation)
                VaultJournalProbe.reached(VaultJournalStep.BeforeForgetCommit)
            }
            VaultJournalProbe.reached(VaultJournalStep.ForgetCommitted)
        }
        return receipt
    }

    private fun requireCurrent(binding: VaultSql.Binding, generation: VaultSql.Generation, provider: UUID) {
        if (binding.purpose != SecretPurpose.ProviderCredential.wire.toInt()) VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        if (generation.state != VaultSql.ACTIVE) VaultAdmission.reject(VaultJournalFailure.Busy)
        VaultSql.requireState(generation.binding == provider && generation.lastError == null && binding.revision > 0 &&
            binding.secretRevision == generation.revision && binding.currentGeneration == generation.id)
    }

    private fun requireTarget(request: SecretRequest, generation: UUID) {
        val bytes = request.copyPayload() ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
        try {
            val payload = SecretPayload.decode(bytes) ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
            payload.use { if (!it.matchesScope(ProviderForgetTarget.scope(generation))) VaultAdmission.reject(VaultJournalFailure.Conflict) }
        } finally { bytes.fill(0) }
    }

    private suspend fun admit(db: PooledConnection, meta: VaultSql.Meta, identity: SecretRequestIdentity,
        digest: ByteArray, generation: VaultSql.Generation) {
        if (VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_operations WHERE binding=? AND terminalResult IS NULL") {
            bindBlob(1, VaultSql.bytes(identity.binding))
        } != 0L || VaultSql.scalar(db, "SELECT COUNT(*) FROM admission_epochs WHERE state IN (1,4)") != 0L) {
            VaultAdmission.reject(VaultJournalFailure.Busy)
        }
        VaultAdmission.checkReceiptCapacity(db, meta, identity.epoch, revocation = true)
        VaultSql.execute(db, "INSERT INTO secret_operations(epoch,operation,ordinal,kind,binding,expectedBindingRevision," +
            "expectedSecretRevision,requestMac,generation,phase,ordinaryReferenceReceipt,terminalResult,encodedBytes) " +
            "VALUES(?,?,?,3,?,?,?,?,?,5,NULL,NULL,512)") {
            bindBlob(1, VaultSql.bytes(identity.epoch)); bindBlob(2, VaultSql.bytes(identity.operation)); bindLong(3, meta.nextOrdinal)
            bindBlob(4, VaultSql.bytes(identity.binding)); bindLong(5, identity.expectedBindingRevision)
            bindLong(6, identity.expectedSecretRevision); bindBlob(7, digest); bindBlob(8, VaultSql.bytes(generation.id))
        }
        VaultSql.execute(db, "UPDATE secret_generations SET state=5,lastError=4 WHERE generation=? AND state=4 AND lastError IS NULL") {
            bindBlob(1, VaultSql.bytes(generation.id))
        }
        changedOne(db)
        VaultSql.execute(db, "UPDATE vault_meta SET revision=revision+1,nextOrdinal=nextOrdinal+1 WHERE id=1")
    }

    private fun validateReceipt(op: VaultSql.Operation, generation: VaultSql.Generation, binding: VaultSql.Binding) {
        VaultSql.requireState(op.kind == SecretOperationKind.Forget.wire.toInt() && op.proof == null &&
            op.expectedBinding > 0 && op.expectedSecret == generation.revision && op.binding == generation.binding &&
            binding.purpose == SecretPurpose.ProviderCredential.wire.toInt() && generation.lastError == VaultSql.EXPLICIT_FORGET)
        VaultSql.requireState(op.phase == generation.state && (op.phase == VaultSql.REVOKING && op.terminal == null ||
            op.phase == VaultSql.FORGOTTEN && op.terminal == VaultSql.FORGOTTEN_PROVIDER))
        if (op.phase == VaultSql.FORGOTTEN) VaultSql.requireState(binding.currentGeneration != generation.id &&
            binding.secretRevision >= generation.revision)
    }

    private suspend fun complete(db: PooledConnection, epoch: UUID, operation: UUID,
        op: VaultSql.Operation, generation: VaultSql.Generation) {
        VaultSql.execute(db, "UPDATE secret_generations SET state=6 WHERE generation=? AND state=5 AND lastError=4") {
            bindBlob(1, VaultSql.bytes(generation.id))
        }
        changedOne(db)
        VaultSql.execute(db, "UPDATE secret_operations SET phase=6,terminalResult=4 WHERE epoch=? AND operation=? " +
            "AND kind=3 AND phase=5 AND terminalResult IS NULL") {
            bindBlob(1, VaultSql.bytes(epoch)); bindBlob(2, VaultSql.bytes(operation))
        }
        changedOne(db)
        VaultSql.execute(db, "UPDATE secret_bindings SET currentGeneration=NULL WHERE binding=? AND currentGeneration=? " +
            "AND secretRevision=? AND bindingRevision=?") {
            bindBlob(1, VaultSql.bytes(op.binding)); bindBlob(2, VaultSql.bytes(generation.id))
            bindLong(3, generation.revision); bindLong(4, op.expectedBinding)
        }
        changedOne(db)
        VaultSql.execute(db, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
    }

    private suspend fun currentEpoch(db: PooledConnection, meta: VaultSql.Meta, epoch: UUID): VaultSql.Epoch {
        if (meta.epoch != epoch) VaultAdmission.reject(VaultJournalFailure.Expired)
        return VaultSql.epoch(db, epoch).also { VaultSql.requireState(it.state == VaultSql.OPEN && it.ordinal > meta.retiredThrough) }
    }
    private suspend fun metadata(db: PooledConnection): VaultSql.Meta =
        VaultSql.meta(db) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
    private suspend fun changedOne(db: PooledConnection) = VaultSql.requireState(VaultSql.scalar(db, "SELECT changes()") == 1L)
}
