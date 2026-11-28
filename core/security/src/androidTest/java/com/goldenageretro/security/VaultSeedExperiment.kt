/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.persistence.OwnedSqliteDriver

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_FULLMUTEX
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.execSQL
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*

/** Test-only creation experiment. No anchor, key, production owner or replacement authority. */
internal object VaultSeedExperiment {
    data class Seed(val vault: UUID, val epoch: UUID, val key: UUID) {
        override fun toString() = "SyntheticVaultSeed"
        companion object {
            fun fresh() = Seed(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        }
    }

    /** Room owns the creation transaction; these hooks observe actual callback/commit boundaries. */
    suspend fun create(
        f: VaultArchiveFixture,
        seed: Seed,
        mode: RoomDatabase.JournalMode = RoomDatabase.JournalMode.TRUNCATE,
        reached: (String, SQLiteConnection?) -> Unit = { _, _ -> },
    ) {
        val driver = OwnedSqliteDriver()
        val database = Room.databaseBuilder<VaultDatabase>(f.context, path(f).path)
            .setDriver(driver).setJournalMode(mode)
            .setQueryCoroutineContext(Dispatchers.IO)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(connection: SQLiteConnection) {
                    val synchronous = scalar(connection, "PRAGMA synchronous")
                    val journal = connection.prepare("PRAGMA journal_mode").use {
                        assertTrue(it.step()); it.getText(0)
                    }
                    println("SEED_POLICY synchronous=$synchronous journal=$journal")
                    assertEquals(if (mode == RoomDatabase.JournalMode.TRUNCATE) 2L else 1L, synchronous)
                    assertEquals(if (mode == RoomDatabase.JournalMode.TRUNCATE) "truncate" else "wal", journal)
                    assertEquals(0L, scalar(connection, "PRAGMA user_version"))
                    reached("BeforeRows", connection)
                    connection.prepare("INSERT INTO admission_epochs(epoch,ordinal,keyId,state) VALUES(?,1,?,1)").use {
                        it.bindBlob(1, VaultSql.bytes(seed.epoch)); it.bindBlob(2, VaultSql.bytes(seed.key)); it.step()
                    }
                    reached("AfterEpochRow", connection)
                    connection.prepare("INSERT INTO vault_meta(id,schemaVersion,vaultId,admissionEpoch,revision," +
                        "nextOrdinal,retiredThrough,recoveryState) VALUES(1,3,?,?,0,2,0,0)").use {
                        it.bindBlob(1, VaultSql.bytes(seed.vault)); it.bindBlob(2, VaultSql.bytes(seed.epoch)); it.step()
                    }
                    reached("AfterRows", connection)
                }
            }).build()
        try {
            database.useWriterConnection { writer ->
                assertEquals(3L, VaultSql.scalar(writer, "PRAGMA user_version"))
                reached("AfterCommit", null)
            }
        } finally { try { database.close() } finally { driver.close() } }
    }

    /** Existing-only RW permits SQLite hot-journal recovery; this is expressly not a read-only probe. */
    fun inspect(f: VaultArchiveFixture, expected: Seed, initialized: Boolean) {
        existing(f).use { connection ->
            assertEquals(if (initialized) 3L else 0L, scalar(connection, "PRAGMA user_version"))
            if (!initialized) {
                assertEquals(0L, scalar(connection, "SELECT COUNT(*) FROM sqlite_schema"))
            } else {
                assertEquals(1L, scalar(connection, "SELECT COUNT(*) FROM vault_meta"))
                assertEquals(1L, scalar(connection, "SELECT COUNT(*) FROM admission_epochs"))
                connection.prepare("SELECT vaultId,admissionEpoch,revision,nextOrdinal,retiredThrough,recoveryState " +
                    "FROM vault_meta WHERE id=1 AND schemaVersion=3").use {
                    assertTrue(it.step())
                    assertArrayEquals(VaultSql.bytes(expected.vault), it.getBlob(0))
                    assertArrayEquals(VaultSql.bytes(expected.epoch), it.getBlob(1))
                    assertEquals(0L, it.getLong(2)); assertEquals(2L, it.getLong(3))
                    assertEquals(0L, it.getLong(4)); assertEquals(0L, it.getLong(5)); assertFalse(it.step())
                }
                connection.prepare("SELECT epoch,keyId,ordinal,state FROM admission_epochs").use {
                    assertTrue(it.step())
                    assertArrayEquals(VaultSql.bytes(expected.epoch), it.getBlob(0))
                    assertArrayEquals(VaultSql.bytes(expected.key), it.getBlob(1))
                    assertEquals(1L, it.getLong(2)); assertEquals(1L, it.getLong(3)); assertFalse(it.step())
                }
                for (table in listOf("secret_operations", "secret_generations", "secret_bindings", "provider_authority")) {
                    assertEquals(0L, scalar(connection, "SELECT COUNT(*) FROM $table"))
                }
            }
            connection.prepare("PRAGMA quick_check(1)").use {
                assertTrue(it.step()); assertEquals("ok", it.getText(0)); assertFalse(it.step())
            }
        }
        assertArrayEquals(f.retained, f.marker.readBytes())
    }

    fun path(f: VaultArchiveFixture) = File(f.sandbox, "seed.db")

    fun existing(f: VaultArchiveFixture): SQLiteConnection = BundledSQLiteDriver().open(path(f).canonicalPath,
        SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW or SQLITE_OPEN_FULLMUTEX)

    fun scalar(connection: SQLiteConnection, sql: String): Long = connection.prepare(sql).use {
        assertTrue(it.step()); val value = it.getLong(0); assertFalse(it.step()); value
    }
}
