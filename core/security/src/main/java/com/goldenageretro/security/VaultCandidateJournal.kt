/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_FULLMUTEX
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.execSQL
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/** Exact candidate schema checks; never use Room's creating/migrating opener to establish identity. */
internal object VaultCandidateJournal {
    sealed interface Initialization
    data object Uninitialized : Initialization
    enum class Anchor { Absent, Partial, Sealed }

    class Observation(val status: VaultJournalStatus, val key: EpochKey, val preparing: Boolean) : Initialization {
        override fun toString(): String = "VaultCandidateJournalObservation"
    }

    fun inspect(path: String, vault: UUID, coroutine: CoroutineContext): Observation {
        coroutine.ensureActive()
        return BundledSQLiteDriver().open(path,
            SQLITE_OPEN_READONLY or SQLITE_OPEN_NOFOLLOW or SQLITE_OPEN_FULLMUTEX).use { db ->
            db.execSQL("PRAGMA busy_timeout=250")
            db.execSQL("PRAGMA query_only=ON")
            db.execSQL("PRAGMA trusted_schema=OFF")
            db.execSQL("BEGIN")
            val result = initialized(db, vault, coroutine, allowPreparing = false)
            coroutine.ensureActive()
            db.execSQL("ROLLBACK") // Read transaction only; closing on any exception also releases it.
            result
        }
    }

    /**
     * Existing-only recovery may write SQLite's rollback; it never creates/reseeds a database.
     * Caller must hold opening admission, validate pinned ancestry, bounded files and actual anchor,
     * then reobserve after effects. Returned evidence is not a reservation or readiness capability.
     */
    fun recoverInitialization(
        path: String, vault: UUID, anchor: Anchor, coroutine: CoroutineContext,
    ): Initialization {
        coroutine.ensureActive()
        requireState(vault != VaultRootIdentity.ZERO)
        return BundledSQLiteDriver().open(path,
            SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW or SQLITE_OPEN_FULLMUTEX).use { db ->
            db.execSQL("PRAGMA busy_timeout=250")
            db.execSQL("PRAGMA query_only=ON")
            db.execSQL("PRAGMA trusted_schema=OFF")
            db.execSQL("BEGIN")
            val result = if (scalar(db, "PRAGMA user_version") == 0L) {
                requireState(anchor == Anchor.Absent)
                db.prepare("SELECT 1 FROM sqlite_schema LIMIT 1").use { requireState(!it.step()) }
                quickCheck(db, coroutine)
                Uninitialized
            } else {
                initialized(db, vault, coroutine, allowPreparing = true).also {
                    requireState(it.preparing || anchor == Anchor.Sealed)
                }
            }
            coroutine.ensureActive()
            db.execSQL("ROLLBACK")
            result
        }
    }

    private fun initialized(
        db: SQLiteConnection, vault: UUID, coroutine: CoroutineContext, allowPreparing: Boolean,
    ): Observation {
        schema(db, coroutine, allowPreparing)
        for (table in emptyTables) {
            coroutine.ensureActive()
            db.prepare("SELECT 1 FROM $table LIMIT 1").use { requireState(!it.step()) }
        }
        requireState(scalar(db, "SELECT COUNT(*) FROM vault_meta") == 1L)
        requireState(scalar(db, "SELECT COUNT(*) FROM admission_epochs") == 1L)
        return metadata(db, vault, allowPreparing)
    }

    private fun metadata(db: SQLiteConnection, vault: UUID, allowPreparing: Boolean): Observation = db.prepare(
        "SELECT vaultId,admissionEpoch,revision,nextOrdinal,retiredThrough FROM vault_meta WHERE id=1 " +
            "AND schemaVersion=3 AND recoveryState=0 AND typeof(id)='integer' AND typeof(schemaVersion)='integer' " +
            "AND typeof(recoveryState)='integer' AND typeof(vaultId)='blob' AND length(vaultId)=16 " +
            "AND typeof(admissionEpoch)='blob' AND length(admissionEpoch)=16 AND typeof(revision)='integer' " +
            "AND typeof(nextOrdinal)='integer' AND typeof(retiredThrough)='integer' LIMIT 2",
    ).use {
        requireState(it.step())
        requireState(VaultSql.id(it.getBlob(0)) == vault)
        val epoch = VaultSql.id(it.getBlob(1))
        val revision = it.getLong(2)
        val next = it.getLong(3)
        val retired = it.getLong(4)
        requireState(epoch != VaultRootIdentity.ZERO && revision in 0 until Long.MAX_VALUE && !it.step())
        var preparing = false
        val key = db.prepare("SELECT keyId,ordinal,state FROM admission_epochs " +
            "WHERE epoch=? AND typeof(epoch)='blob' " +
            "AND typeof(keyId)='blob' AND length(keyId)=16 AND typeof(ordinal)='integer' " +
            "AND typeof(state)='integer' LIMIT 2").use { row ->
            row.bindBlob(1, VaultSql.bytes(epoch))
            requireState(row.step())
            val keyId = VaultSql.id(row.getBlob(0))
            val ordinal = row.getLong(1)
            val state = row.getLong(2)
            preparing = state == VaultSql.PREPARING.toLong()
            requireState(if (preparing) allowPreparing else state == VaultSql.OPEN.toLong() && revision > 0)
            requireState(keyId != VaultRootIdentity.ZERO && ordinal in 1 until Long.MAX_VALUE)
            requireState(next == ordinal + 1 && retired == ordinal - 1 && !row.step())
            EpochKey(keyId)
        }
        Observation(VaultJournalStatus(vault, epoch, revision), key, preparing)
    }

    private fun schema(db: SQLiteConnection, coroutine: CoroutineContext, allowRollback: Boolean) {
        requireState(scalar(db, "PRAGMA user_version") == SCHEMA_VERSION)
        db.prepare("PRAGMA journal_mode").use {
            requireState(it.step())
            val mode = it.getText(0)
            requireState((mode == "wal" || allowRollback && mode in rollbackModes) && !it.step())
        }
        requireSchemaDigest(db, coroutine)
        val autoIndexes = mutableSetOf<String>()
        db.prepare("SELECT type,substr(name,1,128) FROM sqlite_schema WHERE sql IS NULL LIMIT 5").use { row ->
            while (row.step()) {
                requireState(row.getText(0) == "index" && autoIndexes.add(row.getText(1)))
            }
        }
        requireState(autoIndexes == expectedAutoIndexes)
        db.prepare("SELECT id,substr(identity_hash,1,33),typeof(identity_hash) FROM room_master_table LIMIT 2").use {
            requireState(it.step() && it.getLong(0) == ROOM_ROW_ID && it.getText(1) == ROOM_IDENTITY)
            requireState(it.getText(2) == "text" && !it.step())
        }
        quickCheck(db, coroutine)
    }

    private fun quickCheck(db: SQLiteConnection, coroutine: CoroutineContext) {
        coroutine.ensureActive()
        db.prepare("PRAGMA quick_check(1)").use { requireState(it.step() && it.getText(0) == "ok" && !it.step()) }
    }

    private fun requireSchemaDigest(db: SQLiteConnection, coroutine: CoroutineContext) {
        val digest = MessageDigest.getInstance("SHA-256")
        var rows = 0
        db.prepare("SELECT substr(type,1,16),substr(name,1,128),substr(sql,1,2049) " +
            "FROM sqlite_schema WHERE sql IS NOT NULL ORDER BY type,name LIMIT 19").use { row ->
            while (row.step()) {
                coroutine.ensureActive()
                requireState(++rows <= SCHEMA_OBJECTS)
                for (column in 0..2) {
                    val value = row.getText(column)
                    requireState(value.length <= MAX_DDL_CHARS)
                    digest.update(value.toByteArray(Charsets.UTF_8)); digest.update(0.toByte())
                }
            }
        }
        requireState(rows == SCHEMA_OBJECTS && digest.digest().joinToString("") { "%02x".format(it) } == SCHEMA_DIGEST)
    }

    private fun scalar(db: SQLiteConnection, sql: String): Long = db.prepare(sql).use {
        requireState(it.step()); val value = it.getLong(0); requireState(!it.step()); value
    }
    private fun requireState(value: Boolean) = VaultSql.requireState(value)

    private val emptyTables = listOf("secret_operations", "secret_generations", "secret_bindings", "provider_authority")
    private val rollbackModes = setOf("delete", "truncate")
    private val expectedAutoIndexes = setOf("sqlite_autoindex_admission_epochs_1", "sqlite_autoindex_secret_bindings_1",
        "sqlite_autoindex_secret_generations_1", "sqlite_autoindex_secret_operations_1")
    private const val SCHEMA_OBJECTS = 18
    private const val SCHEMA_VERSION = 3L
    private const val ROOM_ROW_ID = 42L
    private const val MAX_DDL_CHARS = 2048
    private const val ROOM_IDENTITY = "7c0686db99e772410e5a6552447ab4f3"
    // Schema3 export: remove IF NOT EXISTS, substitute table names; ordered type/name/SQL UTF-8 plus NUL per field.
    private const val SCHEMA_DIGEST = "cd899e7052826cec68bfaec3e6ff703eb5346440de53ea3c1f1ec0ea78d7dc23"
}
