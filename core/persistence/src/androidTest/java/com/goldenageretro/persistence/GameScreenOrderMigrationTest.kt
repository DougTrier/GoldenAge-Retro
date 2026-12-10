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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The schema 67 → 68 migration (baseline 558; INV-41, INV-92): a copied historical generation gains two empty screen
 * order tables, keeps every older value and its original bytes, and swaps no game. Fresh and migrated stores have the same
 * screen order tables, keys and indexes.
 */
@RunWith(AndroidJUnit4::class)
class GameScreenOrderMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val orderTables = listOf("game_screen_order", "game_screen_order_receipt")

    @Test fun copiedSchema67MigrationRetainsEveryOldRowAndSwapsNoGame() = runBlocking {
        val fixture = GameScreenOrderUpgradeFixture(context)
        try {
            fixture.seed()
            val bytes = fixture.source.readBytes()
            val fingerprint = DatabaseGenerations.fingerprint(fixture.source, 67)
            val sessions = providerUpgradeRows(fixture.source, "SELECT * FROM history_session")
            assertEquals(1, sessions.size)
            val store = DurableStore.open(context, fixture.name)
            try {
                store.snapshot()
                val order = GameLaunches.forTesting(store).screenOrders().read(fixture.game)
                assertFalse("a migrated game is not swapped", order.swapped)
                assertEquals(0L, order.revision)
            } finally { store.close() }
            val active = DatabaseGenerations.activeFile(context, fixture.name)
            assertEquals(listOf(listOf("67")), providerUpgradeRows(fixture.source, "PRAGMA user_version"))
            assertEquals(
            listOf(listOf(DatabaseGenerations.VERSION.toString())),
            providerUpgradeRows(active, "PRAGMA user_version"),
        )
            assertArrayEquals("the original generation keeps its bytes", bytes, fixture.source.readBytes())
            assertEquals("every schema 67 value is retained", fingerprint, DatabaseGenerations.fingerprint(active, 67))
            assertEquals(sessions, providerUpgradeRows(active, "SELECT * FROM history_session"))
            for (table in orderTables) {
                assertEquals(table, listOf(listOf("0")), providerUpgradeRows(active, "SELECT COUNT(*) FROM $table"))
            }
        } finally { fixture.clean() }
    }

    @Test fun freshAndCopiedSchema68HaveIdenticalScreenOrderTablesKeysAndIndexes() = runBlocking {
        val fixture = GameScreenOrderUpgradeFixture(context)
        val freshName = "persistence-test-screen-order-schema-${UUID.randomUUID()}.db"
        try {
            fixture.seed()
            for (name in listOf(fixture.name, freshName)) {
                val store = DurableStore.open(context, name)
                try { store.snapshot() } finally { store.close() }
            }
            val migrated = DatabaseGenerations.activeFile(context, fixture.name)
            val fresh = DatabaseGenerations.activeFile(context, freshName)
            for (table in orderTables) {
                val expected = shape(fresh, table)
                assertTrue(table, expected.isNotEmpty())
                assertEquals(table, expected, shape(migrated, table))
            }
            val old = GenerationFingerprintQueries.forVersion(67).entries.toList()
            val current = GenerationFingerprintQueries.forVersion(68).entries.toList()
            assertEquals(old, current.take(old.size))
            assertEquals(orderTables, current.drop(old.size).map { it.key })
            assertEquals(64, DatabaseGenerations.fingerprint(fresh, 68).length)
        } finally { fixture.clean(); deleteTestDatabase(context, freshName) }
    }

    private fun shape(file: File, table: String): List<List<String?>> =
        listOf("PRAGMA table_info($table)", "PRAGMA foreign_key_list($table)", "PRAGMA index_list($table)")
            .flatMap { providerUpgradeRows(file, it) }
}
