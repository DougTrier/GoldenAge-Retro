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
 * The schema 66 → 67 migration (baseline 497; INV-41, INV-92, T33): a copied historical generation gains three empty
 * history tables, keeps every older value and its original bytes, and infers no session from earlier launches. Fresh and
 * migrated stores have the same history tables, keys and indexes.
 */
@RunWith(AndroidJUnit4::class)
class PlayHistoryMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val historyTables = listOf("history_session", "history_mark", "history_meta")

    @Test fun copiedSchema66MigrationRetainsEveryOldRowAndInventsNoHistory() = runBlocking {
        val fixture = PlayHistoryUpgradeFixture(context)
        try {
            fixture.seed()
            val bytes = fixture.source.readBytes()
            val fingerprint = DatabaseGenerations.fingerprint(fixture.source, 66)
            val launches = providerUpgradeRows(fixture.source, "SELECT * FROM launch_record ORDER BY sequence")
            assertEquals(2, launches.size)
            val store = DurableStore.open(context, fixture.name)
            try {
                store.snapshot()
                val history = PlayHistory(store)
                assertEquals("a migrated store records by default", PlayRecording(true, false, 0), history.recording())
                assertEquals(MostPlayed(emptyList(), 0, 0, 0), history.mostPlayed(PlayWindow(null, null, null)))
            } finally { store.close() }
            val active = DatabaseGenerations.activeFile(context, fixture.name)
            assertEquals(listOf(listOf("66")), providerUpgradeRows(fixture.source, "PRAGMA user_version"))
            assertEquals(
            listOf(listOf(DatabaseGenerations.VERSION.toString())),
            providerUpgradeRows(active, "PRAGMA user_version"),
        )
            assertArrayEquals("the original generation keeps its bytes", bytes, fixture.source.readBytes())
            assertEquals("every schema 66 value is retained", fingerprint, DatabaseGenerations.fingerprint(active, 66))
            assertEquals(launches, providerUpgradeRows(active, "SELECT * FROM launch_record ORDER BY sequence"))
            for (table in historyTables) {
                assertEquals(table, listOf(listOf("0")), providerUpgradeRows(active, "SELECT COUNT(*) FROM $table"))
            }
        } finally { fixture.clean() }
    }

    @Test fun freshAndCopiedSchema67HaveIdenticalHistoryTablesKeysAndIndexes() = runBlocking {
        val fixture = PlayHistoryUpgradeFixture(context)
        val freshName = "persistence-test-history-schema-${UUID.randomUUID()}.db"
        try {
            fixture.seed()
            for (name in listOf(fixture.name, freshName)) {
                val store = DurableStore.open(context, name)
                try { store.snapshot() } finally { store.close() }
            }
            val migrated = DatabaseGenerations.activeFile(context, fixture.name)
            val fresh = DatabaseGenerations.activeFile(context, freshName)
            for (table in historyTables) {
                val expected = shape(fresh, table)
                assertTrue(table, expected.isNotEmpty())
                assertEquals(table, expected, shape(migrated, table))
            }
            val old = GenerationFingerprintQueries.forVersion(66).entries.toList()
            val current = GenerationFingerprintQueries.forVersion(67).entries.toList()
            assertEquals(old, current.take(old.size))
            assertEquals(historyTables, current.drop(old.size).map { it.key })
            assertEquals(64, DatabaseGenerations.fingerprint(fresh, 67).length)
        } finally { fixture.clean(); deleteTestDatabase(context, freshName) }
    }

    private fun shape(file: File, table: String): List<List<String?>> =
        listOf("PRAGMA table_info($table)", "PRAGMA foreign_key_list($table)", "PRAGMA index_list($table)")
            .flatMap { providerUpgradeRows(file, it) }
}
