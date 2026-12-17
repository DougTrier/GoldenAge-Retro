/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transactor
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.goldenageretro.persistence.OwnedSqliteDriver
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import java.util.UUID
import com.goldenageretro.persistence.CredentialIo

/** Transient, existing-only Room ownership under the preparer's pinned opening admission. */
internal object VaultCandidateDatabase {
    const val PAGE_BYTES = 4096L
    const val MAX_PAGES = 128L
    const val MAX_FILES_BYTES = 2L * 1024 * 1024
    const val WORK_BYTES = VaultReplacementCapacity.PREPARATION_BYTES
    private const val SCHEMA_VERSION = 3L

    /** Live reservation only. Persisted IDs can never reconstruct this object after interruption. */
    class Seed(val vault: UUID, val epoch: UUID, val reservation: EpochKeyReservation) {
        override fun toString(): String = "VaultCandidateSeed"
    }

    suspend fun seed(context: Context, path: String, vault: UUID, pinned: () -> Unit): Seed {
        val seed = Seed(vault, UUID.randomUUID(), EpochKeyReservation.fresh())
        var created = false
        val callback = object : RoomDatabase.Callback() {
            override fun onCreate(connection: SQLiteConnection) {
                pinned()
                requireState(scalar(connection, "PRAGMA synchronous") == 2L)
                connection.prepare("PRAGMA journal_mode").use {
                    requireState(it.step() && it.getText(0) == "truncate" && !it.step())
                }
                bounds(connection)
                VaultPreparationProbe.reached(VaultPreparationStep.BeforeSeedRows,
                    scalar(connection, "PRAGMA page_count"))
                pinned()
                connection.prepare("INSERT INTO admission_epochs(epoch,ordinal,keyId,state) VALUES(?,1,?,1)").use {
                    it.bindBlob(1, VaultSql.bytes(seed.epoch))
                    it.bindBlob(2, VaultSql.bytes(seed.reservation.key.id)); it.step()
                }
                VaultPreparationProbe.reached(VaultPreparationStep.SeedEpochInserted)
                connection.prepare("INSERT INTO vault_meta(id,schemaVersion,vaultId,admissionEpoch,revision," +
                    "nextOrdinal,retiredThrough,recoveryState) VALUES(1,3,?,?,0,2,0,0)").use {
                    it.bindBlob(1, VaultSql.bytes(seed.vault)); it.bindBlob(2, VaultSql.bytes(seed.epoch)); it.step()
                }
                created = true
                VaultPreparationProbe.reached(VaultPreparationStep.SeedRowsInserted)
                pinned()
            }
            override fun onOpen(connection: SQLiteConnection) { pinned(); bounds(connection) }
        }
        withDatabase(context, path, RoomDatabase.JournalMode.TRUNCATE, callback) { db ->
            db.useWriterConnection { writer ->
                requireState(created && VaultSql.scalar(writer, "PRAGMA user_version") == SCHEMA_VERSION)
                VaultPreparationProbe.reached(VaultPreparationStep.SeedCommitted,
                    VaultSql.scalar(writer, "PRAGMA page_count"))
                pinned()
            }
        }
        return seed
    }

    /** Anchor must already be sealed and synchronized; shared R1 performs all existing-key recovery. */
    suspend fun ready(
        context: Context, path: String, observed: VaultCandidateJournal.Observation, seed: Seed?,
        pinned: () -> Unit, preserved: suspend () -> Unit,
    ): VaultJournalStatus {
        val callback = object : RoomDatabase.Callback() {
            override fun onCreate(connection: SQLiteConnection) { requireState(false) }
            override fun onOpen(connection: SQLiteConnection) { pinned(); bounds(connection) }
        }
        return withDatabase(context, path, RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING, callback) { db ->
            db.useWriterConnection { writer ->
                VaultSql.qualify(writer)
                checkpoint(writer)
                VaultPreparationProbe.reached(VaultPreparationStep.WriterQualified,
                    VaultSql.scalar(writer, "PRAGMA page_count"))
                pinned(); preserved()
                val meta = VaultSql.meta(writer) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
                requireState(meta.vault == observed.status.vault && meta.epoch == observed.status.epoch &&
                    meta.revision == observed.status.revision)
                val mac = KeystoreRequestMac(context)
                if (seed != null) {
                    requireState(observed.preparing && meta.vault == seed.vault && meta.epoch == seed.epoch &&
                        meta.revision == 0L && observed.key.id == seed.reservation.key.id)
                    VaultBootstrapRecovery(mac).inspect(writer, meta)
                    VaultPreparationProbe.reached(VaultPreparationStep.BeforeKeyProvision)
                    pinned(); preserved()
                    cryptoValue(mac.provision(seed.reservation), VaultJournalFailure.EpochKeyUnavailable)
                    VaultPreparationProbe.reached(VaultPreparationStep.KeyProvisioned)
                }
                pinned(); preserved()
                val result = VaultBootstrapRecovery(mac, pinned).repair(writer, meta, meta.epoch)
                VaultPreparationProbe.reached(VaultPreparationStep.EpochReady)
                checkpoint(writer)
                pinned(); preserved()
                result
            }
        }
    }

    private suspend fun checkpoint(writer: Transactor) {
        writer.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") {
            requireState(it.step() && it.getLong(0) == 0L && it.getLong(1) == 0L &&
                it.getLong(2) == 0L && !it.step())
        }
    }

    private fun bounds(connection: SQLiteConnection) {
        requireState(scalar(connection, "PRAGMA page_size") == PAGE_BYTES)
        if (scalar(connection, "PRAGMA page_count") > MAX_PAGES ||
            scalar(connection, "PRAGMA max_page_count=$MAX_PAGES") != MAX_PAGES) {
            VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
        }
        requireState(scalar(connection, "PRAGMA journal_size_limit=0") == 0L)
    }

    private suspend fun <T> withDatabase(
        context: Context, path: String, mode: RoomDatabase.JournalMode, callback: RoomDatabase.Callback,
        action: suspend (VaultDatabase) -> T,
    ): T {
        val driver = OwnedSqliteDriver(existingOnly = true)
        var db: VaultDatabase? = null
        try {
            val opened = Room.databaseBuilder<VaultDatabase>(context, path).setDriver(driver)
                .setJournalMode(mode).setQueryCoroutineContext(CredentialIo).addCallback(callback).build()
            db = opened
            return action(opened)
        } finally { try { db?.close() } finally { driver.close() } }
    }

    private fun scalar(db: SQLiteConnection, sql: String): Long = db.prepare(sql).use {
        requireState(it.step()); val result = it.getLong(0); requireState(!it.step()); result
    }
    private fun requireState(value: Boolean) = VaultSql.requireState(value)
}

/** Actual write and recovery boundaries, not equivalent to physical power-loss qualification. */
internal enum class VaultPreparationStep {
    IntentSynced, RecordsCreated, DatabaseCreated, BeforeSeedRows, SeedEpochInserted, SeedRowsInserted,
    SeedCommitted, SeedSynced, AnchorCreated, AnchorPrefixVerified, AnchorFirstAppend, AnchorComplete,
    AnchorSealed, AnchorSynced, AnchorDirectorySynced, WriterQualified, BeforeKeyProvision, KeyProvisioned,
    EpochReady, JournalSynced, Verified,
}
