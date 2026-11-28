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
import com.goldenageretro.persistence.ProviderCredentialInventory
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.util.UUID

/** Reclaims expired evidence only; active AES authority is independent of its admission receipt. */
internal class VaultReceiptReclamation(private val files: VaultFiles, private val mac: KeystoreRequestMac,
    private val cipher: KeystoreRecords) {
    private class Receipt(val id: UUID, val operation: VaultSql.Operation, val generation: VaultSql.Generation)

    suspend fun reclaim(writer: Transactor, meta: VaultSql.Meta, retired: VaultSql.Epoch,
        ordinary: ProviderStore?): VaultEpochReclamation {
        val batch = receiptBatch(writer, retired)
        val guarded = batch.filter { it.operation.terminal == VaultSql.ABANDONED_PROVIDER ||
            it.generation.lastError in setOf(VaultSql.REPLACED, VaultSql.EXPLICIT_FORGET) }
        if (ordinary == null && guarded.isEmpty()) return removeBatch(writer, retired, batch, null)
        val owner = ordinary ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        VaultProviderOwnership.requireOwner(writer, owner)
        return owner.withCredentialInventory { inventory ->
            if (batch.any { it.generation.state != VaultSql.ACTIVE && inventory.references(meta.vault, it.generation.id) }) {
                VaultAdmission.reject(VaultJournalFailure.Conflict)
            }
            removeBatch(writer, retired, batch, inventory)
        }
    }

    private suspend fun removeBatch(writer: Transactor, retired: VaultSql.Epoch, batch: List<Receipt>,
        inventory: ProviderCredentialInventory?): VaultEpochReclamation {
        for (entry in batch) {
            if (entry.generation.state == VaultSql.ACTIVE) continue // Never inspect/delete an active AES key or file.
            val key = cipher.inspect(entry.generation.key)
            if (key !is VaultCryptoResult.Failure || key.reason != CryptoFailure.MissingKey) {
                if (key is VaultCryptoResult.Failure) cryptoValue(key, VaultJournalFailure.RecoveryRequired)
                VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            }
            fileValue(files.requireReservationAbsent(entry.generation.record))
        }
        cryptoValue(mac.deleteRetired(retired.key), VaultJournalFailure.EpochKeyUnavailable)
        VaultJournalProbe.reached(VaultJournalStep.RetirementKeyDeleted)
        val more = writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            for (entry in batch) deleteReceipt(this, retired.id, entry, inventory)
            val remaining = VaultSql.scalar(this, "SELECT COUNT(*) FROM secret_operations WHERE epoch=?") {
                bindBlob(1, VaultSql.bytes(retired.id))
            }
            if (remaining == 0L) {
                VaultSql.execute(this, "DELETE FROM admission_epochs WHERE epoch=? AND state=3") { bindBlob(1, VaultSql.bytes(retired.id)) }
                changedOne(this)
            }
            VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
            VaultJournalProbe.reached(VaultJournalStep.BeforeRetirementBatchCommit)
            remaining != 0L
        }
        VaultJournalProbe.reached(VaultJournalStep.RetirementBatchCommitted)
        return VaultEpochReclamation(batch.size, more)
    }

    /** Validate every member before platform cleanup; an invalid member cannot partly prune a batch. */
    private suspend fun receiptBatch(db: PooledConnection, epoch: VaultSql.Epoch): List<Receipt> {
        val ids = db.usePrepared("SELECT operation FROM secret_operations WHERE epoch=? ORDER BY ordinal LIMIT 32") {
            it.bindBlob(1, VaultSql.bytes(epoch.id))
            buildList { while (it.step()) add(VaultSql.id(it.getBlob(0))) }
        }
        return ids.map { id ->
            val op = VaultSql.operation(db, epoch.id, id) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            val generation = VaultSql.generation(db, op.generation)
            VaultSql.requireState(generation.binding == op.binding)
            val binding = VaultSql.binding(db, op.binding) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            when (op.kind) {
                SecretOperationKind.Put.wire.toInt() -> validatePut(db, epoch.id, id, op, generation, binding)
                SecretOperationKind.Forget.wire.toInt() -> validateForget(db, op, generation, binding)
                SecretOperationKind.Draft.wire.toInt() -> validateDraft(db, epoch.id, id, op, generation, binding)
                else -> VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
            }
            Receipt(id, op, generation)
        }
    }

    /**
     * A draft receipt reaches a retired epoch only after its save was discarded or never staged: a
     * saved draft moved on with the rotation fence (INV-383). Its generation is then the same
     * abandoned-reservation tombstone a Put leaves, reclaimed the same way; any other draft history
     * is refused rather than collected by inference.
     */
    private suspend fun validateDraft(db: PooledConnection, epoch: UUID, id: UUID, op: VaultSql.Operation,
        generation: VaultSql.Generation, binding: VaultSql.Binding) {
        VaultSql.requireState(binding.purpose == SecretPurpose.SecretDraft.wire.toInt() && binding.currentGeneration == null &&
            generation.originEpoch == epoch && generation.originOperation == id &&
            op.expectedSecret < Long.MAX_VALUE && generation.revision == op.expectedSecret + 1)
        if (op.terminal != VaultSql.ABANDONED_RESERVATION) VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        VaultSql.requireState(op.phase == VaultSql.FORGOTTEN && generation.state == VaultSql.FORGOTTEN &&
            generation.lastError == VaultSql.ABANDONED_RESERVATION)
        requireNotCurrent(db, generation.id)
    }

    private suspend fun validateForget(db: PooledConnection, op: VaultSql.Operation, generation: VaultSql.Generation,
        binding: VaultSql.Binding) {
        VaultForgetCompletion.validate(db, generation)
        VaultSql.requireState(op.phase == VaultSql.FORGOTTEN && op.terminal == VaultSql.FORGOTTEN_PROVIDER && op.proof == null &&
            op.expectedSecret == generation.revision && op.expectedBinding in 1..binding.revision)
        if (binding.secretRevision == generation.revision) VaultSql.requireState(op.expectedBinding == binding.revision)
    }

    private suspend fun validatePut(db: PooledConnection, epoch: UUID, id: UUID, op: VaultSql.Operation,
        generation: VaultSql.Generation, binding: VaultSql.Binding) {
        VaultSql.requireState(generation.originEpoch == epoch && generation.originOperation == id &&
            op.expectedSecret < Long.MAX_VALUE && generation.revision == op.expectedSecret + 1)
        if (op.terminal == VaultSql.ACTIVATED) {
            val proof = VaultReferenceActivation.decodeProof(checkNotNull(op.proof))
            VaultSql.requireState(op.phase == VaultSql.ACTIVE && binding.purpose == SecretPurpose.ProviderCredential.wire.toInt() &&
                proof.operation == id && proof.expectedRevision == op.expectedBinding)
            when (generation.lastError) {
                VaultSql.EXPLICIT_FORGET -> {
                    if (generation.state == VaultSql.REVOKING) VaultAdmission.reject(VaultJournalFailure.Busy)
                    VaultForgetCompletion.validate(db, generation)
                    VaultSql.requireState(proof.revision <= binding.revision)
                    if (binding.secretRevision == generation.revision) VaultSql.requireState(proof.revision == binding.revision)
                }
                VaultSql.REPLACED -> {
                    if (generation.state == VaultSql.REVOKING) VaultAdmission.reject(VaultJournalFailure.Busy)
                    VaultSql.requireState(generation.state == VaultSql.FORGOTTEN && binding.currentGeneration != generation.id)
                    requireNotCurrent(db, generation.id)
                }
                else -> VaultSql.requireState(generation.state == VaultSql.ACTIVE && generation.lastError == null &&
                    binding.currentGeneration == generation.id && binding.revision == proof.revision && binding.secretRevision == generation.revision)
            }
        } else {
            val error = when (op.terminal) {
                VaultSql.ABANDONED_RESERVATION -> VaultSql.ABANDONED_RESERVATION
                VaultSql.ABANDONED_PROVIDER -> VaultSql.PROVIDER_ABANDONMENT
                else -> VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
            }
            VaultSql.requireState(op.phase == VaultSql.FORGOTTEN && generation.state == VaultSql.FORGOTTEN && generation.lastError == error)
            if (op.terminal == VaultSql.ABANDONED_PROVIDER) VaultSql.requireState(binding.purpose == SecretPurpose.ProviderCredential.wire.toInt())
            requireNotCurrent(db, generation.id)
        }
    }

    private suspend fun requireNotCurrent(db: PooledConnection, generation: UUID) = VaultSql.requireState(
        VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_bindings WHERE currentGeneration=?") {
            bindBlob(1, VaultSql.bytes(generation))
        } == 0L)

    private suspend fun deleteReceipt(db: PooledConnection, epoch: UUID, receipt: Receipt, inventory: ProviderCredentialInventory?) {
        VaultSql.execute(db, "DELETE FROM secret_operations WHERE epoch=? AND operation=? AND phase=? AND terminalResult=?") {
            bindBlob(1, VaultSql.bytes(epoch)); bindBlob(2, VaultSql.bytes(receipt.id))
            bindLong(3, receipt.operation.phase.toLong()); bindLong(4, checkNotNull(receipt.operation.terminal).toLong())
        }
        changedOne(db) // Deferred SET NULL detaches provenance without touching independently authenticated active material.
        if (receipt.generation.state == VaultSql.ACTIVE) return
        if (VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_operations WHERE generation=?") {
            bindBlob(1, VaultSql.bytes(receipt.generation.id))
        } != 0L) return // Another Put/Forget receipt, possibly in a different epoch, still owns this generation.
        val binding = VaultSql.binding(db, receipt.generation.binding) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        if (receipt.generation.lastError == VaultSql.EXPLICIT_FORGET &&
            VaultForgetCompletion.retained(db, receipt.generation, binding, checkNotNull(inventory))) return
        VaultSql.execute(db, "DELETE FROM secret_generations WHERE generation=? AND state=6 AND lastError=? AND originEpoch IS NULL AND originOperation IS NULL") {
            bindBlob(1, VaultSql.bytes(receipt.generation.id)); bindLong(2, checkNotNull(receipt.generation.lastError).toLong())
        }
        changedOne(db)
        if (binding.purpose == SecretPurpose.ProviderCredential.wire.toInt() &&
            (inventory == null || inventory.hasProvider(receipt.generation.binding))) return
        VaultSql.execute(db, "DELETE FROM secret_bindings WHERE binding=? AND currentGeneration IS NULL " +
            "AND (bindingRevision=0 OR (?=1 AND secretRevision=?)) " +
            "AND NOT EXISTS(SELECT 1 FROM secret_generations WHERE binding=secret_bindings.binding) " +
            "AND NOT EXISTS(SELECT 1 FROM secret_operations WHERE binding=secret_bindings.binding)") {
            bindBlob(1, VaultSql.bytes(receipt.generation.binding))
            bindLong(2, if (receipt.generation.lastError == VaultSql.EXPLICIT_FORGET) 1 else 0)
            bindLong(3, receipt.generation.revision)
        }
    }

    private suspend fun changedOne(db: PooledConnection) = VaultSql.requireState(VaultSql.scalar(db, "SELECT changes()") == 1L)
}
