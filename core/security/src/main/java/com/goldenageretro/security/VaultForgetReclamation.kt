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

/** Explicit bounded metadata cleanup after completed Forget; never performs credential revocation. */
internal class VaultForgetReclamation(private val files: VaultFiles, private val cipher: KeystoreRecords,
    private val leases: ProviderSecretLeases) {
    private class Candidate(val generation: VaultSql.Generation, val removeBinding: Boolean)

    suspend fun generations(writer: Transactor, meta: VaultSql.Meta, ordinary: ProviderStore): VaultGenerationReclamation {
        boundedCatalog(writer)
        return ordinary.withCredentialInventory { inventory ->
            val batch = buildList {
                var rows = 0
                for (candidate in eligible(writer, meta, inventory)) {
                    val cost = if (candidate.removeBinding) 2 else 1
                    if (rows + cost <= BATCH_SIZE) { add(candidate); rows += cost }
                }
            }
            if (batch.isEmpty()) return@withCredentialInventory VaultGenerationReclamation(0, false)
            incrementable(meta)
            for (candidate in batch) {
                if (leases.hasGeneration(candidate.generation.id)) VaultAdmission.reject(VaultJournalFailure.Busy)
                requireAbsent(candidate.generation)
            }
            writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                for (candidate in batch) {
                    val generation = candidate.generation
                    VaultSql.execute(this, "DELETE FROM secret_generations WHERE generation=? AND state=6 AND lastError=4 " +
                        "AND originEpoch IS NULL AND originOperation IS NULL " +
                        "AND NOT EXISTS(SELECT 1 FROM secret_operations WHERE generation=?) " +
                        "AND NOT EXISTS(SELECT 1 FROM secret_bindings WHERE currentGeneration=?)") {
                        bindBlob(1, VaultSql.bytes(generation.id)); bindBlob(2, VaultSql.bytes(generation.id)); bindBlob(3, VaultSql.bytes(generation.id))
                    }
                    changedOne(this)
                    if (candidate.removeBinding) {
                        VaultSql.execute(this, "DELETE FROM secret_bindings WHERE binding=? AND purpose=1 AND currentGeneration IS NULL " +
                            "AND secretRevision=? AND NOT EXISTS(SELECT 1 FROM secret_generations WHERE binding=secret_bindings.binding) " +
                            "AND NOT EXISTS(SELECT 1 FROM secret_operations WHERE binding=secret_bindings.binding)") {
                            bindBlob(1, VaultSql.bytes(generation.binding)); bindLong(2, generation.revision)
                        }
                        changedOne(this)
                    }
                }
                VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
                VaultJournalProbe.reached(VaultJournalStep.BeforeForgottenReclaimCommit)
            }
            VaultJournalProbe.reached(VaultJournalStep.ForgottenReclaimed)
            VaultGenerationReclamation(batch.size, eligible(writer, meta, inventory).isNotEmpty())
        }
    }

    private suspend fun eligible(db: PooledConnection, meta: VaultSql.Meta,
        inventory: ProviderCredentialInventory): List<Candidate> {
        val ids = db.usePrepared("SELECT generation FROM secret_generations WHERE state=6 AND lastError=4 " +
            "AND originEpoch IS NULL AND originOperation IS NULL ORDER BY generation LIMIT 353") {
            buildList { while (it.step()) add(VaultSql.id(it.getBlob(0))) }
        }
        return buildList {
            for (id in ids) {
                val generation = VaultSql.generation(db, id)
                val binding = VaultForgetCompletion.validate(db, generation)
                if (hasOperations(db, id) || VaultForgetCompletion.retained(db, generation, binding, inventory) ||
                    inventory.references(meta.vault, id)) continue
                add(Candidate(generation, VaultForgetCompletion.latest(generation, binding)))
            }
        }
    }

    suspend fun bindings(writer: Transactor, meta: VaultSql.Meta, ordinary: ProviderStore): VaultBindingReclamation {
        boundedCatalog(writer)
        val ids = writer.usePrepared("SELECT binding FROM secret_bindings WHERE purpose=1 AND currentGeneration IS NULL " +
            "AND NOT EXISTS(SELECT 1 FROM secret_generations WHERE binding=secret_bindings.binding) " +
            "AND NOT EXISTS(SELECT 1 FROM secret_operations WHERE binding=secret_bindings.binding) ORDER BY binding LIMIT 161") {
            buildList { while (it.step()) add(VaultSql.id(it.getBlob(0))) }
        }
        return ordinary.withCredentialInventory { inventory ->
            val eligible = ids.filter { id ->
                val binding = VaultSql.binding(writer, id) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
                VaultSql.requireState(binding.purpose == SecretPurpose.ProviderCredential.wire.toInt() && binding.currentGeneration == null &&
                    ((binding.secretRevision == 0L && binding.revision == 0L) || (binding.secretRevision > 0 && binding.revision > 0)))
                !inventory.hasProvider(id)
            }
            val batch = eligible.take(BATCH_SIZE)
            if (batch.isEmpty()) return@withCredentialInventory VaultBindingReclamation(0, false)
            incrementable(meta)
            writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                for (id in batch) {
                    VaultSql.execute(this, "DELETE FROM secret_bindings WHERE binding=? AND purpose=1 AND currentGeneration IS NULL " +
                        "AND NOT EXISTS(SELECT 1 FROM secret_generations WHERE binding=secret_bindings.binding) " +
                        "AND NOT EXISTS(SELECT 1 FROM secret_operations WHERE binding=secret_bindings.binding)") { bindBlob(1, VaultSql.bytes(id)) }
                    changedOne(this)
                }
                VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
                VaultJournalProbe.reached(VaultJournalStep.BeforeEmptyBindingReclaimCommit)
            }
            VaultJournalProbe.reached(VaultJournalStep.EmptyBindingsReclaimed)
            VaultBindingReclamation(batch.size, eligible.size > batch.size)
        }
    }

    private suspend fun boundedCatalog(db: PooledConnection) {
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_generations") <= 352 &&
            VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_bindings") <= 160)
    }

    private suspend fun hasOperations(db: PooledConnection, generation: UUID): Boolean =
        VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_operations WHERE generation=?") { bindBlob(1, VaultSql.bytes(generation)) } != 0L

    private fun requireAbsent(generation: VaultSql.Generation) {
        val key = cipher.inspect(generation.key)
        if (key !is VaultCryptoResult.Failure || key.reason != CryptoFailure.MissingKey) {
            if (key is VaultCryptoResult.Failure) cryptoValue(key, VaultJournalFailure.RecoveryRequired)
            VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        }
        fileValue(files.requireReservationAbsent(generation.record))
    }

    private fun incrementable(meta: VaultSql.Meta) {
        if (meta.revision == Long.MAX_VALUE) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
    }

    private suspend fun changedOne(db: PooledConnection) = VaultSql.requireState(VaultSql.scalar(db, "SELECT changes()") == 1L)

    private companion object { const val BATCH_SIZE = 32 }
}
