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
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.util.UUID

/** Completes only an existing replacement fence; current credentials are never implicit Forget targets. */
internal class VaultReplacedRetirement(private val files: VaultFiles, private val cipher: KeystoreRecords,
    private val leases: ProviderSecretLeases) {
    suspend fun retire(writer: Transactor, meta: VaultSql.Meta, id: UUID, ordinary: ProviderStore) {
        val generation = VaultSql.generation(writer, id)
        validate(writer, generation)
        leases.cancelGeneration(id)
        if (leases.hasGeneration(id)) VaultAdmission.reject(VaultJournalFailure.Busy)
        if (generation.state == VaultSql.FORGOTTEN) return // Historical cleanup completion; never another deletion.
        incrementable(meta)
        ordinary.withCredentialReferences(ProviderCredentialReference(meta.vault, id, generation.revision)) { present ->
            if (present) VaultAdmission.reject(VaultJournalFailure.Conflict)
            cryptoValue(cipher.deleteRevoked(generation.key), VaultJournalFailure.ReauthenticationRequired)
            VaultJournalProbe.reached(VaultJournalStep.ReplacedKeyDeleted)
            fileValue(files.removeRevokedReservation(generation.record))
            VaultJournalProbe.reached(VaultJournalStep.ReplacedFilesRemoved)
            writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                VaultSql.execute(this, "UPDATE secret_generations SET state=6 WHERE generation=? AND state=5 AND lastError=3") {
                    bindBlob(1, VaultSql.bytes(id))
                }
                changedOne(this)
                VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
                VaultJournalProbe.reached(VaultJournalStep.BeforeReplacedCommit)
            }
            VaultJournalProbe.reached(VaultJournalStep.ReplacedCommitted)
        }
    }

    /** Bounded cleanup for replaced generations whose original receipt had already been detached. */
    suspend fun reclaim(writer: Transactor, meta: VaultSql.Meta, ordinary: ProviderStore): VaultGenerationReclamation {
        val ids = writer.usePrepared("SELECT generation FROM secret_generations WHERE state=6 AND lastError=3 " +
            "AND originEpoch IS NULL AND originOperation IS NULL ORDER BY generation LIMIT 32") {
            buildList { while (it.step()) add(VaultSql.id(it.getBlob(0))) }
        }
        if (ids.isEmpty()) return VaultGenerationReclamation(0, false)
        incrementable(meta)
        val generations = ids.map { VaultSql.generation(writer, it).also { generation -> validate(writer, generation) } }
        val references = generations.map { ProviderCredentialReference(meta.vault, it.id, it.revision) }
        return ordinary.withCredentialReferences(references) { present ->
            if (present) VaultAdmission.reject(VaultJournalFailure.Conflict)
            for (generation in generations) {
                if (leases.hasGeneration(generation.id)) VaultAdmission.reject(VaultJournalFailure.Busy)
                val key = cipher.inspect(generation.key)
                if (key !is VaultCryptoResult.Failure || key.reason != CryptoFailure.MissingKey) {
                    if (key is VaultCryptoResult.Failure) cryptoValue(key, VaultJournalFailure.RecoveryRequired)
                    VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
                }
                fileValue(files.requireReservationAbsent(generation.record))
            }
            val more = writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                for (generation in generations) {
                    VaultSql.execute(this, "DELETE FROM secret_generations WHERE generation=? AND state=6 AND lastError=3 " +
                        "AND originEpoch IS NULL AND originOperation IS NULL") { bindBlob(1, VaultSql.bytes(generation.id)) }
                    changedOne(this)
                }
                VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
                VaultJournalProbe.reached(VaultJournalStep.BeforeReplacedReclaimCommit)
                VaultSql.scalar(this, "SELECT EXISTS(SELECT 1 FROM secret_generations WHERE state=6 AND lastError=3 " +
                    "AND originEpoch IS NULL AND originOperation IS NULL)") != 0L
            }
            VaultJournalProbe.reached(VaultJournalStep.ReplacedReclaimed)
            VaultGenerationReclamation(generations.size, more)
        }
    }

    private suspend fun validate(db: PooledConnection, generation: VaultSql.Generation) {
        if (generation.state !in VaultSql.REVOKING..VaultSql.FORGOTTEN || generation.lastError != VaultSql.REPLACED) {
            VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        }
        val binding = VaultSql.binding(db, generation.binding) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        VaultSql.requireState(binding.purpose == SecretPurpose.ProviderCredential.wire.toInt())
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_bindings WHERE currentGeneration=?") {
            bindBlob(1, VaultSql.bytes(generation.id))
        } == 0L)
    }

    private fun incrementable(meta: VaultSql.Meta) {
        if (meta.revision == Long.MAX_VALUE) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
    }

    private suspend fun changedOne(db: PooledConnection) = VaultSql.requireState(VaultSql.scalar(db, "SELECT changes()") == 1L)
}
