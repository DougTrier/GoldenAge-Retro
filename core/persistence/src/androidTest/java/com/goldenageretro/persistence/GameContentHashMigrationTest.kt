/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The schema 68 → 69 migration (baselines 620/621; INV-41, INV-92): a copied historical generation gains empty content
 * hash and alias tables, keeps every older value and its original bytes, and invents no hash or alias. Fresh and
 * migrated stores have the same tables, keys and indexes.
 */
@RunWith(AndroidJUnit4::class)
class GameContentHashMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tables = listOf("game_content_hash", "game_alias")

    @Test fun copiedSchema68MigrationRetainsEveryOldRowAndInventsNoHash() = runBlocking {
        val fixture = GameContentHashUpgradeFixture(context)
        try {
            fixture.seed()
            val bytes = fixture.source.readBytes()
            val fingerprint = DatabaseGenerations.fingerprint(fixture.source, 68)
            val orders = providerUpgradeRows(fixture.source, "SELECT * FROM game_screen_order")
            assertEquals(1, orders.size)
            val store = DurableStore.open(context, fixture.name)
            try { store.snapshot() } finally { store.close() }
            val active = DatabaseGenerations.activeFile(context, fixture.name)
            assertEquals(listOf(listOf("68")), providerUpgradeRows(fixture.source, "PRAGMA user_version"))
            assertEquals(
            listOf(listOf(DatabaseGenerations.VERSION.toString())),
            providerUpgradeRows(active, "PRAGMA user_version"),
        )
            assertArrayEquals("the original generation keeps its bytes", bytes, fixture.source.readBytes())
            assertEquals("every schema 68 value is retained", fingerprint, DatabaseGenerations.fingerprint(active, 68))
            assertEquals(orders, providerUpgradeRows(active, "SELECT * FROM game_screen_order"))
            for (table in tables) {
                assertEquals(table, listOf(listOf("0")), providerUpgradeRows(active, "SELECT COUNT(*) FROM $table"))
            }
        } finally { fixture.clean() }
    }

    @Test fun freshAndCopiedSchema69HaveIdenticalHashAndAliasTables() = runBlocking {
        val fixture = GameContentHashUpgradeFixture(context)
        val freshName = "persistence-test-content-hash-schema-${UUID.randomUUID()}.db"
        try {
            fixture.seed()
            for (name in listOf(fixture.name, freshName)) {
                val store = DurableStore.open(context, name)
                try { store.snapshot() } finally { store.close() }
            }
            val migrated = DatabaseGenerations.activeFile(context, fixture.name)
            val fresh = DatabaseGenerations.activeFile(context, freshName)
            for (table in tables) {
                val expected = shape(fresh, table)
                assertTrue(table, expected.isNotEmpty())
                assertEquals(table, expected, shape(migrated, table))
            }
            val old = GenerationFingerprintQueries.forVersion(68).entries.toList()
            val current = GenerationFingerprintQueries.forVersion(69).entries.toList()
            assertEquals(old, current.take(old.size))
            assertEquals(tables, current.drop(old.size).map { it.key })
            assertEquals(64, DatabaseGenerations.fingerprint(fresh, 69).length)
        } finally { fixture.clean(); deleteTestDatabase(context, freshName) }
    }

    private fun shape(file: File, table: String): List<List<String?>> =
        listOf("PRAGMA table_info($table)", "PRAGMA foreign_key_list($table)", "PRAGMA index_list($table)")
            .flatMap { providerUpgradeRows(file, it) }
}
