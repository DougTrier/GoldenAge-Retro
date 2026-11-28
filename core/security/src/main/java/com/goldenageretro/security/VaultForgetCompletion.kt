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
import com.goldenageretro.persistence.ProviderCredentialInventory
import java.util.UUID

/** Validates retained completion independently of expiring request receipts; never secret-use authority. */
internal object VaultForgetCompletion {
    suspend fun validate(db: PooledConnection, generation: VaultSql.Generation): VaultSql.Binding {
        val binding = VaultSql.binding(db, generation.binding) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        VaultSql.requireState(generation.state == VaultSql.FORGOTTEN && generation.lastError == VaultSql.EXPLICIT_FORGET &&
            binding.purpose == SecretPurpose.ProviderCredential.wire.toInt() && binding.revision > 0 &&
            binding.secretRevision >= generation.revision && (generation.originEpoch == null) == (generation.originOperation == null))
        if (binding.secretRevision == generation.revision) VaultSql.requireState(binding.currentGeneration == null)
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_bindings WHERE currentGeneration=?") {
            bindBlob(1, VaultSql.bytes(generation.id))
        } == 0L)
        return binding
    }

    suspend fun requireLatest(db: PooledConnection, binding: VaultSql.Binding, provider: UUID) {
        VaultSql.requireState(binding.currentGeneration == null && binding.secretRevision > 0 && binding.revision > 0 &&
            binding.purpose == SecretPurpose.ProviderCredential.wire.toInt())
        val ids = db.usePrepared("SELECT generation FROM secret_generations WHERE binding=? AND secretRevision=? AND state=6 AND lastError=4 LIMIT 2") {
            it.bindBlob(1, VaultSql.bytes(provider)); it.bindLong(2, binding.secretRevision)
            buildList { while (it.step()) add(VaultSql.id(it.getBlob(0))) }
        }
        VaultSql.requireState(ids.size == 1)
        validate(db, VaultSql.generation(db, ids.single()))
    }

    fun latest(generation: VaultSql.Generation, binding: VaultSql.Binding): Boolean =
        binding.currentGeneration == null && binding.secretRevision == generation.revision

    suspend fun retained(db: PooledConnection, generation: VaultSql.Generation, binding: VaultSql.Binding,
        inventory: ProviderCredentialInventory): Boolean {
        if (!latest(generation, binding)) return false
        requireLatest(db, binding, generation.binding)
        if (inventory.hasProvider(generation.binding)) return true
        return VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_generations WHERE binding=? AND generation!=?") {
            bindBlob(1, VaultSql.bytes(generation.binding)); bindBlob(2, VaultSql.bytes(generation.id))
        } != 0L || VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_operations WHERE binding=?") {
            bindBlob(1, VaultSql.bytes(generation.binding))
        } != 0L
    }
}
