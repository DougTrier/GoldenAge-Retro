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
import com.goldenageretro.persistence.ProviderReferenceProof
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.nio.ByteBuffer
import java.util.UUID

/** Historical commit evidence only; this object cannot authorize secret use. */
internal class ProviderActivationReceipt(val context: VaultContext, val proof: ProviderReferenceProof) {
    override fun toString(): String = "ProviderActivationReceipt"
}

/** Real vault-first/ordinary-second reconciliation, with no ordinary write or plaintext release. */
internal class VaultReferenceActivation(
    private val files: VaultFiles, private val mac: KeystoreRequestMac, private val cipher: KeystoreRecords,
    private val leases: ProviderSecretLeases,
) {
    suspend fun reconcile(writer: Transactor, meta: VaultSql.Meta, epoch: UUID, operation: UUID,
        ordinary: ProviderStore): ProviderActivationReceipt {
        VaultProviderOwnership.requireOwner(writer, ordinary)
        if (meta.epoch != epoch) VaultAdmission.reject(VaultJournalFailure.Expired)
        val admission = VaultSql.epoch(writer, epoch)
        VaultSql.requireState(admission.state == VaultSql.OPEN && admission.ordinal > meta.retiredThrough)
        cryptoValue(mac.inspect(admission.key), VaultJournalFailure.EpochKeyUnavailable)
        return reconcileObserved(writer, meta, epoch, operation, ordinary)
    }

    /** Actual MissingKey replaces only the normal MAC-health gate; original CAS and AES checks remain mandatory. */
    suspend fun recover(writer: Transactor, meta: VaultSql.Meta, epoch: UUID, operation: UUID,
        ordinary: ProviderStore): ProviderActivationReceipt {
        VaultProviderOwnership.requireOwner(writer, ordinary)
        VaultLostAdmission.requireMissing(writer, meta, epoch, mac)
        return reconcileObserved(writer, meta, epoch, operation, ordinary)
    }

    private suspend fun reconcileObserved(writer: Transactor, meta: VaultSql.Meta, epoch: UUID, operation: UUID,
        ordinary: ProviderStore): ProviderActivationReceipt {
        val op = VaultSql.operation(writer, epoch, operation) ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
        if (op.kind != SecretOperationKind.Put.wire.toInt()) VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        val binding = VaultSql.binding(writer, op.binding) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        if (binding.purpose != SecretPurpose.ProviderCredential.wire.toInt()) VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        val generation = VaultSql.generation(writer, op.generation)
        VaultSql.requireState(generation.binding == op.binding && generation.originEpoch == epoch &&
            generation.originOperation == operation && op.expectedSecret < Long.MAX_VALUE && generation.revision == op.expectedSecret + 1)
        val context = VaultContext(meta.vault, op.binding, generation.id, generation.revision, SecretPurpose.ProviderCredential)
        if (op.phase == VaultSql.ACTIVE) {
            val retainedActive = generation.state == VaultSql.ACTIVE && generation.lastError == null
            val replaced = generation.state in VaultSql.REVOKING..VaultSql.FORGOTTEN && generation.lastError in setOf(VaultSql.REPLACED, VaultSql.EXPLICIT_FORGET)
            VaultSql.requireState((retainedActive || replaced) && op.terminal == VaultSql.ACTIVATED)
            val proof = decodeProof(checkNotNull(op.proof))
            VaultSql.requireState(proof.operation == operation && proof.expectedRevision == op.expectedBinding)
            return ProviderActivationReceipt(context, proof)
        }
        if (generation.state in VaultSql.REVOKING..VaultSql.FORGOTTEN) {
            VaultSql.requireState(generation.state == op.phase)
            VaultAdmission.reject(VaultJournalFailure.Revoked)
        }
        VaultSql.requireState(generation.lastError == null)
        if (op.phase !in VaultSql.STAGED..VaultSql.REFERENCED) VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        VaultSql.requireState(generation.state == op.phase && op.terminal == null)
        val previous = if (op.expectedSecret == 0L) {
            VaultSql.requireState(binding.revision == 0L && binding.currentGeneration == null && binding.secretRevision == 0L)
            null
        } else if (binding.currentGeneration == null) {
            VaultSql.requireState(binding.secretRevision == op.expectedSecret && binding.revision <= op.expectedBinding)
            VaultAdmission.requireCompletedForget(writer, binding, op.binding)
            null
        } else {
            val prior = VaultSql.generation(writer, binding.currentGeneration)
            if (prior.revision != op.expectedSecret || prior.state != VaultSql.ACTIVE) VaultAdmission.reject(VaultJournalFailure.Conflict)
            VaultSql.requireState(prior.binding == op.binding && prior.lastError == null && binding.secretRevision == prior.revision &&
                binding.revision > 0 && binding.revision <= op.expectedBinding)
            prior
        }
        return ordinary.withCurrent(op.binding) { actual ->
            val record = actual.record ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
            val reference = ProviderCredentialReference(meta.vault, generation.id, generation.revision)
            val proof = record.proof ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
            if (record.reference != reference || proof.storeGeneration != actual.status.generation ||
                proof.operation != operation || proof.expectedRevision != op.expectedBinding || proof.revision <= op.expectedBinding) VaultAdmission.reject(VaultJournalFailure.Conflict)
            if (op.phase == VaultSql.REFERENCED && decodeProof(checkNotNull(op.proof)) != proof) {
                VaultAdmission.reject(VaultJournalFailure.Conflict)
            }
            val scope = record.configuration.credentialScope() ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
            val envelope = fileValue(files.read(generation.record))
            val decoded = cryptoValue(cipher.decrypt(generation.key, context, envelope), VaultJournalFailure.ReauthenticationRequired)
            try {
                val payload = SecretPayload.decode(decoded) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
                payload.use { if (!it.matchesScope(scope)) VaultAdmission.reject(VaultJournalFailure.Conflict) }
            } finally { decoded.fill(0) }
            VaultJournalProbe.reached(VaultJournalStep.ProviderObserved)
            if (op.phase == VaultSql.STAGED) transition(writer, epoch, operation, generation, proof, previous, binding.revision, active = false)
            VaultJournalProbe.reached(VaultJournalStep.ReferenceCommitted)
            transition(writer, epoch, operation, generation, proof, previous, binding.revision, active = true)
            previous?.let { leases.cancelGeneration(it.id) }
            VaultJournalProbe.reached(VaultJournalStep.ActivationCommitted)
            ProviderActivationReceipt(context, proof)
        }
    }

    private suspend fun transition(writer: Transactor, epoch: UUID, operation: UUID,
        generation: VaultSql.Generation, proof: ProviderReferenceProof, previous: VaultSql.Generation?, bindingRevision: Long, active: Boolean) {
        writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            val meta = VaultSql.meta(this) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            if (meta.revision == Long.MAX_VALUE) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
            val expected = if (active) VaultSql.REFERENCED else VaultSql.STAGED
            val next = if (active) VaultSql.ACTIVE else VaultSql.REFERENCED
            VaultSql.execute(this, "UPDATE secret_generations SET state=? WHERE generation=? AND state=?") {
                bindLong(1, next.toLong()); bindBlob(2, VaultSql.bytes(generation.id)); bindLong(3, expected.toLong())
            }
            changedOne(this)
            VaultSql.execute(this, "UPDATE secret_operations SET phase=?,ordinaryReferenceReceipt=?,terminalResult=? " +
                "WHERE epoch=? AND operation=? AND phase=? AND terminalResult IS NULL") {
                bindLong(1, next.toLong()); bindBlob(2, encodeProof(proof))
                if (active) bindLong(3, VaultSql.ACTIVATED.toLong()) else bindNull(3)
                bindBlob(4, VaultSql.bytes(epoch)); bindBlob(5, VaultSql.bytes(operation)); bindLong(6, expected.toLong())
            }
            changedOne(this)
            if (active) {
                if (previous != null) {
                    VaultSql.execute(this, "UPDATE secret_generations SET state=5,lastError=3 WHERE generation=? AND state=4 AND lastError IS NULL") {
                        bindBlob(1, VaultSql.bytes(previous.id))
                    }
                    changedOne(this)
                }
                VaultSql.execute(this, "UPDATE secret_bindings SET currentGeneration=?,bindingRevision=?,secretRevision=? " +
                    "WHERE binding=? AND currentGeneration IS ? AND bindingRevision=?") {
                    bindBlob(1, VaultSql.bytes(generation.id)); bindLong(2, proof.revision); bindLong(3, generation.revision)
                    bindBlob(4, VaultSql.bytes(generation.binding))
                    if (previous == null) bindNull(5) else bindBlob(5, VaultSql.bytes(previous.id))
                    bindLong(6, bindingRevision)
                }
                changedOne(this)
            }
            VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
            VaultJournalProbe.reached(if (active) VaultJournalStep.BeforeActivationCommit else VaultJournalStep.BeforeReferenceCommit)
        }
    }

    private suspend fun changedOne(db: androidx.room.PooledConnection) =
        VaultSql.requireState(VaultSql.scalar(db, "SELECT changes()") == 1L)

    private fun encodeProof(proof: ProviderReferenceProof): ByteArray = ByteBuffer.allocate(49).apply {
        put(1); put(VaultSql.bytes(proof.storeGeneration)); put(VaultSql.bytes(proof.operation)); putLong(proof.revision); putLong(checkNotNull(proof.expectedRevision))
    }.array()

    companion object {
        fun decodeProof(bytes: ByteArray): ProviderReferenceProof {
            VaultSql.requireState(bytes.size == 49)
            val buffer = ByteBuffer.wrap(bytes)
            VaultSql.requireState(buffer.get() == 1.toByte())
            val store = UUID(buffer.long, buffer.long); val operation = UUID(buffer.long, buffer.long); val revision = buffer.long
            val expected = buffer.long
            VaultSql.requireState(revision > 0 && expected in 0 until revision)
            return ProviderReferenceProof(store, operation, revision, expected)
        }
    }
}
