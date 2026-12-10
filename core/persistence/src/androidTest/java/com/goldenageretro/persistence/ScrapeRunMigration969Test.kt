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

/** Synthetic schema71 reconstructed from the unchanged prior tables; no real user's database is touched. */
@RunWith(AndroidJUnit4::class)
class ScrapeRunMigration969Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun copiedSchema71PreservesOriginalAndMatchesFresh969() = runBlocking {
        val name = "migration-test-scrape969-${UUID.randomUUID()}.db"
        val freshName = "migration-test-scrape969-fresh-${UUID.randomUUID()}.db"
        try {
            openAndClose(freshName)
            val source = context.getDatabasePath(name)
            check(requireNotNull(source.parentFile).mkdirs() || requireNotNull(source.parentFile).isDirectory)
            DatabaseGenerations.activeFile(context, freshName).copyTo(source)
            reconstruct71(source)
            val bytes = source.readBytes()
            val fingerprint = DatabaseGenerations.fingerprint(source, 71)
            openAndClose(name)
            val migrated = DatabaseGenerations.activeFile(context, name)
            val fresh = DatabaseGenerations.activeFile(context, freshName)
            assertNotEquals("upgrade uses a copied generation", source, migrated)
            assertArrayEquals("the source remains byte-for-byte intact", bytes, source.readBytes())
            assertEquals(71, DatabaseGenerations.version(source))
            assertEquals(DatabaseGenerations.VERSION, DatabaseGenerations.version(migrated))
            assertEquals(fingerprint, DatabaseGenerations.fingerprint(migrated, 71))
            assertEquals(listOf(listOf("0")), providerUpgradeRows(migrated, "SELECT COUNT(*) FROM library_scrape_job"))
            for (query in listOf("PRAGMA table_info(library_scrape_job)",
                "PRAGMA foreign_key_list(library_scrape_job)", "PRAGMA index_list(library_scrape_job)",
                "PRAGMA index_info(index_library_scrape_job_captureId)")) {
                assertEquals(query, providerUpgradeRows(fresh, query), providerUpgradeRows(migrated, query))
            }
            assertEquals(listOf(listOf("0")), providerUpgradeRows(migrated,
                "SELECT value FROM user_field WHERE fieldKey='manual.preference.follow'"))
        } finally {
            deleteTestDatabase(context, name)
            deleteTestDatabase(context, freshName)
        }
    }

    private suspend fun openAndClose(name: String) {
        val store = DurableStore.open(context, name)
        try { store.snapshot() } finally { store.close() }
    }

    private fun reconstruct71(source: File) {
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/71.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        BundledSQLiteDriver().open(source.path).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL("DROP TABLE library_scrape_item")
            db.execSQL("DROP TABLE library_scrape_job")
            db.execSQL("INSERT INTO user_field VALUES('manual.preference.follow','global','boolean','0',1)")
            db.execSQL("UPDATE store_meta SET revision=1 WHERE id=1")
            db.prepare("UPDATE room_master_table SET identity_hash=? WHERE id=42").use {
                it.bindText(1, schema.getString("identityHash")); it.step()
            }
            db.execSQL("PRAGMA user_version=71")
            db.prepare("PRAGMA foreign_key_check").use { check(!it.step()) }
            db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { check(it.step() && it.getLong(0) == 0L) }
        }
    }
}
