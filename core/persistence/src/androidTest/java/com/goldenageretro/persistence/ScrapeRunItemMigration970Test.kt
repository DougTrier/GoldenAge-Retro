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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Reconstructs72 in a unique legacy copy, retaining a real admitted synthetic job/capture/receipt. */
@RunWith(AndroidJUnit4::class)
class ScrapeRunItemMigration970Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun copied72KeepsExistingJobBytesAndMatchesFresh73_970() = runBlocking {
        withScrape970(2) { b, _, _, initial ->
            b.store.close()
            val fresh = DatabaseGenerations.activeFile(context, b.f.name)
            val name = "migration-test-scrape-item970-${UUID.randomUUID()}.db"
            val source = context.getDatabasePath(name)
            try {
                check(requireNotNull(source.parentFile).mkdirs() || requireNotNull(source.parentFile).isDirectory)
                fresh.copyTo(source)
                reconstruct72(source)
                val bytes = source.readBytes()
                val fingerprint = DatabaseGenerations.fingerprint(source, 72)
                val store = DurableStore.open(context, name)
                try {
                    store.snapshot()
                    val active = DatabaseGenerations.activeFile(context, name)
                    assertNotEquals(source, active)
                    assertArrayEquals(bytes, source.readBytes())
                    assertEquals(72, DatabaseGenerations.version(source))
                    assertEquals(DatabaseGenerations.VERSION, DatabaseGenerations.version(active))
                    assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 72))
                    assertEquals(listOf(listOf("0")),
                        providerUpgradeRows(active, "SELECT COUNT(*) FROM library_scrape_item"))
                    for (sql in listOf("PRAGMA table_info(library_scrape_item)",
                        "PRAGMA foreign_key_list(library_scrape_item)", "PRAGMA index_list(library_scrape_item)")) {
                        assertEquals(sql, providerUpgradeRows(fresh, sql), providerUpgradeRows(active, sql))
                    }
                    val jobs = store.libraryScrapeRuns()
                    val inspected = jobs.inspect(initial.plan.identity.jobId) as ScrapeRunRead.Recorded
                    assertArrayEquals(ScrapeRunCodec.encode(initial), ScrapeRunCodec.encode(inspected.record))
                    val claim = jobs.claim(inspected.record, UUID.randomUUID())
                    assertTrue(claim is ScrapeRunRead.Claimed && claim.created)
                } finally { store.close() }
                assertArrayEquals(bytes, source.readBytes())
            } finally { deleteTestDatabase(context, name) }
        }
    }

    private fun reconstruct72(source: File) {
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/72.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        BundledSQLiteDriver().open(source.path).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL("DROP TABLE IF EXISTS scan_partition_descriptor_edge")
            db.execSQL("DROP TABLE IF EXISTS scan_partition_game")
            db.execSQL("DROP TABLE IF EXISTS scan_platform_partition")
            db.execSQL("DROP TABLE library_scrape_item")
            db.prepare("UPDATE room_master_table SET identity_hash=? WHERE id=42").use {
                it.bindText(1, schema.getString("identityHash")); it.step()
            }
            db.execSQL("PRAGMA user_version=72")
            db.prepare("PRAGMA foreign_key_check").use { check(!it.step()) }
            db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { check(it.step() && it.getLong(0) == 0L) }
        }
    }
}
