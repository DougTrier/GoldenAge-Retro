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
import androidx.sqlite.execSQL
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import com.goldenageretro.persistence.ProviderStore

/** Add opaque ownership without inventing it for an existing credential or changing key state. */
internal object VaultSchemaOneToTwo : Migration(1, 2) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS provider_authority (id INTEGER NOT NULL, namespace TEXT NOT NULL, PRIMARY KEY(id))")
        connection.execSQL("UPDATE vault_meta SET schemaVersion=2 WHERE schemaVersion=1")
    }
}

/** One durable ordinary namespace, bound before provider staging; wrong stores cannot prove absence. */
internal object VaultProviderOwnership {
    suspend fun requireOwner(db: PooledConnection, ordinary: ProviderStore) {
        val saved = read(db) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        if (saved != ordinary.authority) VaultAdmission.reject(VaultJournalFailure.Conflict)
    }

    suspend fun bind(writer: Transactor, ordinary: ProviderStore) {
        val saved = read(writer)
        if (saved != null) {
            if (saved != ordinary.authority) VaultAdmission.reject(VaultJournalFailure.Conflict)
            return
        }
        // Existing unbound provider state could belong elsewhere. Preserve it for explicit
        // recovery instead of treating the caller's empty database as its owner.
        if (VaultSql.scalar(writer, "SELECT COUNT(*) FROM secret_bindings WHERE purpose=1") != 0L) {
            VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        }
        ordinary.status() // Actual store must open/validate, not just return a namespace token.
        writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            val meta = VaultSql.meta(this) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            if (meta.revision == Long.MAX_VALUE) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
            VaultSql.execute(this, "INSERT INTO provider_authority VALUES(1,?)") { bindText(1, ordinary.authority) }
            VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
            VaultJournalProbe.reached(VaultJournalStep.BeforeProviderBindingCommit)
        }
        VaultJournalProbe.reached(VaultJournalStep.ProviderBindingCommitted)
    }

    private suspend fun read(db: PooledConnection): String? = db.usePrepared(
        "SELECT id,substr(namespace,1,65),typeof(namespace) FROM provider_authority LIMIT 2",
    ) {
        if (!it.step()) null else {
            VaultSql.requireState(it.getLong(0) == 1L && it.getText(2) == "text")
            val value = it.getText(1)
            VaultSql.requireState(value.matches(Regex("[0-9a-f]{64}")) && !it.step())
            value
        }
    }
}
