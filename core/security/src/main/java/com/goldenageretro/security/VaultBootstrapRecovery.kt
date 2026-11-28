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
import java.util.UUID

/** Explicit repair of an existing never-admitted preparation; no ordinary or encrypted-record deletion. */
internal class VaultBootstrapRecovery(
    private val mac: KeystoreRequestMac,
    // The candidate preparer pins its sealed anchor across key and Open boundaries; normal owners validate on entry.
    private val validateStorage: () -> Unit = {},
) {
    suspend fun inspect(db: PooledConnection, meta: VaultSql.Meta): VaultBootstrapPreparation {
        // SQLite affinity alone does not reject fractional counters; never round corrupt state into authority.
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM vault_meta WHERE " +
            "typeof(schemaVersion)='integer' AND typeof(revision)='integer' AND " +
            "typeof(nextOrdinal)='integer' AND typeof(retiredThrough)='integer' AND typeof(recoveryState)='integer'") == 1L)
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM admission_epochs WHERE " +
            "typeof(ordinal)='integer' AND typeof(state)='integer'") == 1L)
        val epoch = VaultSql.epoch(db, meta.epoch)
        VaultSql.requireState(epoch.state == VaultSql.PREPARING && epoch.ordinal > meta.retiredThrough &&
            epoch.ordinal < meta.nextOrdinal && meta.nextOrdinal - epoch.ordinal == 1L)
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM vault_meta") == 1L &&
            VaultSql.scalar(db, "SELECT COUNT(*) FROM admission_epochs") == 1L)
        for (table in listOf("secret_operations", "secret_generations", "secret_bindings", "provider_authority")) {
            VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM $table") == 0L)
        }
        return VaultBootstrapPreparation(meta.vault, meta.epoch, meta.revision)
    }

    suspend fun repair(writer: Transactor, meta: VaultSql.Meta, expected: UUID): VaultJournalStatus {
        if (meta.epoch != expected) VaultAdmission.reject(VaultJournalFailure.Expired)
        validateStorage()
        val epoch = VaultSql.epoch(writer, meta.epoch)
        if (epoch.state == VaultSql.OPEN) {
            cryptoValue(mac.inspect(epoch.key), VaultJournalFailure.EpochKeyUnavailable)
            return VaultJournalStatus(meta.vault, meta.epoch, meta.revision)
        }
        inspect(writer, meta)
        val observed = mac.inspect(epoch.key)
        val pending = if (observed is VaultCryptoResult.Failure && observed.reason == CryptoFailure.MissingKey) {
            replace(writer, meta, epoch)
        } else {
            cryptoValue(observed, VaultJournalFailure.EpochKeyUnavailable)
            epoch
        }
        return finish(writer, pending)
    }

    private suspend fun replace(writer: Transactor, meta: VaultSql.Meta, old: VaultSql.Epoch): VaultSql.Epoch {
        if (meta.revision >= Long.MAX_VALUE - 1 || meta.nextOrdinal == Long.MAX_VALUE) {
            VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
        }
        val reservation = EpochKeyReservation.fresh()
        val replacement = VaultSql.Epoch(UUID.randomUUID(), meta.nextOrdinal, reservation.key, VaultSql.PREPARING)
        writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            VaultSql.execute(this, "DELETE FROM admission_epochs WHERE epoch=? AND state=1") { bindBlob(1, VaultSql.bytes(old.id)) }
            changedOne(this)
            VaultSql.execute(this, "INSERT INTO admission_epochs(epoch,ordinal,keyId,state) VALUES(?,?,?,1)") {
                bindBlob(1, VaultSql.bytes(replacement.id)); bindLong(2, replacement.ordinal); bindBlob(3, VaultSql.bytes(replacement.key.id))
            }
            VaultSql.execute(this, "UPDATE vault_meta SET admissionEpoch=?,retiredThrough=?,nextOrdinal=nextOrdinal+1,revision=revision+1 WHERE id=1") {
                bindBlob(1, VaultSql.bytes(replacement.id)); bindLong(2, old.ordinal)
            }
            VaultJournalProbe.reached(VaultJournalStep.BeforeBootstrapReplacementCommit)
        }
        VaultJournalProbe.reached(VaultJournalStep.BootstrapReplacementReserved)
        validateStorage()
        cryptoValue(mac.provision(reservation), VaultJournalFailure.EpochKeyUnavailable)
        VaultJournalProbe.reached(VaultJournalStep.BootstrapReplacementKeyCreated)
        return replacement
    }

    private suspend fun finish(writer: Transactor, epoch: VaultSql.Epoch): VaultJournalStatus {
        cryptoValue(mac.inspect(epoch.key), VaultJournalFailure.EpochKeyUnavailable)
        val before = VaultSql.meta(writer) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        if (before.revision == Long.MAX_VALUE) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
        VaultSql.requireState(before.epoch == epoch.id)
        writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            VaultSql.execute(this, "UPDATE admission_epochs SET state=2 WHERE epoch=? AND state=1") { bindBlob(1, VaultSql.bytes(epoch.id)) }
            changedOne(this)
            VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
            VaultJournalProbe.reached(VaultJournalStep.BeforeBootstrapRecoveryOpenCommit)
            validateStorage()
        }
        VaultJournalProbe.reached(VaultJournalStep.BootstrapRecoveryOpened)
        return VaultJournalStatus(before.vault, epoch.id, before.revision + 1)
    }

    private suspend fun changedOne(db: PooledConnection) = VaultSql.requireState(VaultSql.scalar(db, "SELECT changes()") == 1L)
}
