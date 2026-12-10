/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies copied-generation Schema 73 -> 74 upgrade preserves all Build 29 data and matches fresh v74. */
@RunWith(AndroidJUnit4::class)
class PartitionedScanMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun copied73PreservesExistingStoreAndMatchesFresh74() = runBlocking {
        val freshName = "migration-test-fresh-v74-${UUID.randomUUID()}.db"
        val legacyName = "migration-test-legacy-v73-${UUID.randomUUID()}.db"
        val legacySource = context.getDatabasePath(legacyName)
        try {
            val freshStore = DurableStore.open(context, freshName)
            try { freshStore.snapshot() } finally { freshStore.close() }
            val freshFile = DatabaseGenerations.activeFile(context, freshName)

            val legacyParent = requireNotNull(legacySource.parentFile)
            check(legacyParent.mkdirs() || legacyParent.isDirectory)
            freshFile.copyTo(legacySource)
            reconstruct73(legacySource)

            val originalBytes = legacySource.readBytes()
            val v73Fingerprint = DatabaseGenerations.fingerprint(legacySource, 73)

            val upgradedStore = DurableStore.open(context, legacyName)
            try {
                upgradedStore.snapshot()
                val active = DatabaseGenerations.activeFile(context, legacyName)
                assertNotEquals(legacySource, active)
                assertArrayEquals(originalBytes, legacySource.readBytes())
                assertEquals(73, DatabaseGenerations.version(legacySource))
                assertEquals(DatabaseGenerations.VERSION, DatabaseGenerations.version(active))
                assertEquals(v73Fingerprint, DatabaseGenerations.fingerprint(active, 73))

                val tables = listOf(
                    "scan_platform_partition",
                    "scan_partition_game",
                    "scan_partition_descriptor_edge",
                )
                for (table in tables) {
                    assertEquals(listOf(listOf("0")), providerUpgradeRows(active, "SELECT COUNT(*) FROM $table"))
                    val pragmas = listOf(
                        "PRAGMA table_info($table)",
                        "PRAGMA foreign_key_list($table)",
                        "PRAGMA index_list($table)",
                    )
                    for (pragma in pragmas) {
                        assertEquals(
                            "$table $pragma",
                            providerUpgradeRows(freshFile, pragma),
                            providerUpgradeRows(active, pragma),
                        )
                    }
                }
            } finally {
                upgradedStore.close()
            }
        } finally {
            deleteTestDatabase(context, freshName)
            deleteTestDatabase(context, legacyName)
        }
    }

    private fun reconstruct73(source: File) {
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/73.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        BundledSQLiteDriver().open(source.path).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL("DROP TABLE IF EXISTS scan_partition_descriptor_edge")
            db.execSQL("DROP TABLE IF EXISTS scan_partition_game")
            db.execSQL("DROP TABLE IF EXISTS scan_platform_partition")
            db.execSQL("UPDATE room_master_table SET identity_hash='${schema.getString("identityHash")}'")
            db.execSQL("PRAGMA user_version=73")
        }
    }
}
