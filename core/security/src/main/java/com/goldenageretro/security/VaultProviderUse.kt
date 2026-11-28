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
import com.goldenageretro.persistence.ProviderWatchLimitReached
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

/** Short vault-first/ordinary-second acquisition; no consumer work or SQL transaction here. */
internal class VaultProviderUse(private val files: VaultFiles, private val cipher: KeystoreRecords) {
    suspend fun acquire(writer: Transactor, meta: VaultSql.Meta, ordinary: ProviderStore, provider: UUID,
        expected: ProviderCredentialReference, client: Job, leases: ProviderSecretLeases,
        capture: (ProviderSecretLease) -> Unit): ProviderSecretLease {
        client.ensureActive()
        leases.requireCapacity()
        VaultProviderOwnership.requireOwner(writer, ordinary)
        if (expected.vault != meta.vault) VaultAdmission.reject(VaultJournalFailure.Conflict)
        val binding = VaultSql.binding(writer, provider) ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
        if (binding.purpose != SecretPurpose.ProviderCredential.wire.toInt()) VaultAdmission.reject(VaultJournalFailure.Conflict)
        val generation = VaultSql.generation(writer, expected.generation)
        if (generation.state in VaultSql.REVOKING..VaultSql.FORGOTTEN) VaultAdmission.reject(VaultJournalFailure.Revoked)
        if (generation.state != VaultSql.ACTIVE) VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        if (generation.binding != provider || generation.revision != expected.secretRevision ||
            binding.currentGeneration != generation.id) VaultAdmission.reject(VaultJournalFailure.Conflict)
        VaultSql.requireState(generation.lastError == null && binding.revision > 0 && binding.secretRevision == generation.revision)
        val context = VaultContext(meta.vault, provider, generation.id, generation.revision, SecretPurpose.ProviderCredential)
        try {
            return ordinary.withWatchedCurrent(provider, client) { actual, watch ->
                client.ensureActive()
                val record = actual.record ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
                val proof = record.proof ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
                val originalExpected = proof.expectedRevision
                if (!record.configuration.enabled || record.reference != expected ||
                    proof.storeGeneration != actual.status.generation || proof.revision != binding.revision ||
                    originalExpected == null || originalExpected !in 0 until proof.revision) {
                    VaultAdmission.reject(VaultJournalFailure.Conflict)
                }
                verifyProvenance(writer, generation, proof)
                val scope = record.configuration.credentialScope() ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
                val secret = plaintext(generation, context, scope)
                val lease = ProviderSecretLease(leases, context, record.configuration, secret, watch, client)
                try {
                    leases.add(lease)
                    capture(lease) // Capture before any suspension/return can lose the acquired resource.
                    lease.ensureCurrent()
                    VaultJournalProbe.reached(VaultJournalStep.ProviderLeaseAcquired)
                    lease
                } catch (error: Throwable) {
                    lease.close()
                    throw error
                }
            }
        } catch (_: ProviderWatchLimitReached) {
            VaultAdmission.reject(VaultJournalFailure.Busy)
        }
    }

    private suspend fun verifyProvenance(writer: Transactor, generation: VaultSql.Generation, proof: ProviderReferenceProof) {
        val epoch = generation.originEpoch
        val operation = generation.originOperation
        if (epoch == null || operation == null) {
            VaultSql.requireState(epoch == null && operation == null)
            return // Qualified receipt reclamation detaches provenance, never independent active authority.
        }
        val op = VaultSql.operation(writer, epoch, operation) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        VaultSql.requireState(op.generation == generation.id && op.binding == generation.binding &&
            op.phase == VaultSql.ACTIVE && op.terminal == VaultSql.ACTIVATED && op.kind == SecretOperationKind.Put.wire.toInt() &&
            op.expectedSecret < Long.MAX_VALUE && op.expectedSecret + 1 == generation.revision &&
            op.expectedBinding == proof.expectedRevision && operation == proof.operation &&
            VaultReferenceActivation.decodeProof(checkNotNull(op.proof)) == proof)
    }

    private fun plaintext(generation: VaultSql.Generation, context: VaultContext, scope: ByteArray): ByteArray {
        val envelope = fileValue(files.read(generation.record))
        VaultSql.requireState(envelope.size.toLong() == generation.bytes)
        val decoded = cryptoValue(cipher.decrypt(generation.key, context, envelope), VaultJournalFailure.ReauthenticationRequired)
        return try {
            val payload = SecretPayload.decode(decoded) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            payload.use { it.copySecretForScope(scope) ?: VaultAdmission.reject(VaultJournalFailure.Conflict) }
        } finally { decoded.fill(0) }
    }
}
