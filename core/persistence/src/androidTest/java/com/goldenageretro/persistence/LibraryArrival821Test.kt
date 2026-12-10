/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real store transactions/guards and synthetic copied-schema migration, emulator only in this batch. */
@RunWith(AndroidJUnit4::class)
class LibraryArrival821Test {
    private suspend fun insert821(store: DurableStore, id: UUID, record: Boolean = true) {
        store.assetTransaction {
            usePrepared("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)") {
                it.bindText(1, id.toString()); it.step()
            }
            if (record) GameLibraryArrivals.recordNew(this, id)
        }
    }

    private suspend fun arrivals821(store: DurableStore): List<Pair<String, Long>> = store.assetTransaction {
        usePrepared("SELECT gameId,firstArrivalEpoch FROM game_library_arrival ORDER BY firstArrivalEpoch") {
            buildList { while (it.step()) add(it.getText(0) to it.getLong(1)) }
        }
    }

    @Test fun aAdmissionUsesProtectedOrderAndLegacyReadDoesNotBackfill() = runBlocking {
        withLibraryScanFixture { f ->
            val old = UUID.fromString("ffffffff-ffff-4fff-8fff-ffffffffffff")
            insert821(f.store, old, record = false)
            assertTrue(arrivals821(f.store).isEmpty())
            assertTrue(LibraryRecentGames.read(f.store, "en-US", 5).isEmpty())
            assertTrue(arrivals821(f.store).isEmpty())
            val first = UUID.fromString("eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee")
            val second = UUID.fromString("00000000-0000-4000-8000-000000000001")
            insert821(f.store, first); insert821(f.store, second)
            val arrivals = arrivals821(f.store)
            assertEquals(listOf(first.toString(), second.toString()), arrivals.map { it.first })
            assertTrue(arrivals[0].second > 0 && arrivals[1].second > arrivals[0].second)
        }
    }

    @Test fun bMutationReplacementAndShadowGuardRefuseAndRollBackIdentity() = runBlocking {
        withLibraryScanFixture { f ->
            val id = UUID.randomUUID(); insert821(f.store, id)
            val original = arrivals821(f.store)
            val statements = listOf(
                "UPDATE game_library_arrival SET firstArrivalEpoch=firstArrivalEpoch+1",
                "DELETE FROM game_library_arrival",
                "INSERT OR REPLACE INTO game_library_arrival " +
                    "SELECT gameId,firstArrivalEpoch+1 FROM game_library_arrival",
            )
            for (sql in statements) {
                val refused = try { f.store.assetTransaction { execSQL(sql) }; false } catch (_: Exception) { true }
                assertTrue(refused); assertEquals(original, arrivals821(f.store))
            }
            val other = UUID.randomUUID()
            val rejected = try {
                f.store.assetTransaction {
                    execSQL("CREATE TEMP TRIGGER arrival821_shadow BEFORE INSERT ON game_library_arrival " +
                        "BEGIN SELECT 1; END")
                    assertFalse(GameLibraryArrivalGuards.valid(this))
                    usePrepared("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)") {
                        it.bindText(1, other.toString()); it.step()
                    }
                    GameLibraryArrivals.recordNew(this, other)
                }
                false
            } catch (_: Exception) { true }
            assertTrue(rejected); assertEquals(original, arrivals821(f.store))
            f.store.assetTransaction {
                usePrepared("SELECT 1 FROM game_identity WHERE gameId=?") {
                    it.bindText(1, other.toString()); assertFalse(it.step())
                }
                assertTrue(GameLibraryArrivalGuards.valid(this))
            }
        }
    }

    @Test fun cFingerprintIsAdditiveAndMissingGuardIsNotRepairedByRead() = runBlocking {
        val old = GenerationFingerprintQueries.forVersion(69)
        val current = GenerationFingerprintQueries.forVersion(70)
        assertEquals(old, current.filterKeys { it in old })
        assertEquals(old.keys.toList(), current.keys.filter { it in old })
        assertEquals(setOf("game_library_arrival", GameLibraryArrivalGuards.TRIGGER_TABLE), current.keys - old.keys)
        assertEquals(listOf("gameId", "firstArrivalEpoch"), current.getValue("game_library_arrival").first)
        withLibraryScanFixture { f ->
            insert821(f.store, UUID.randomUUID())
            f.store.assetTransaction { execSQL("DROP TRIGGER game_arrival_guard_game_library_arrival_update") }
            repeat(2) {
                val refused = try { LibraryRecentGames.read(f.store, "en-US", 5); false } catch (_: Exception) { true }
                assertTrue(refused)
            }
            f.store.assetTransaction { assertFalse(GameLibraryArrivalGuards.valid(this)) }
        }
    }

    @Test fun dCopiedSynthetic69PreservesSourceAndMatchesFreshArrivalShape() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withLibraryScanFixture { f ->
            f.store.snapshot(); f.store.close()
            val legacyName = "migration-test-arrival821-${UUID.randomUUID()}.db"
            val source = context.getDatabasePath(legacyName)
            check(requireNotNull(source.parentFile).mkdirs() || requireNotNull(source.parentFile).isDirectory)
            DatabaseGenerations.activeFile(context, f.name).copyTo(source)
            try {
            BundledSQLiteDriver().open(source.absolutePath).use { db ->
                // This copied fixture represents69: remove the subsequently added71 clock before downgrading it.
                val aliases = db.prepare("SELECT name FROM sqlite_master WHERE type='trigger' AND name GLOB 'library_alias_clock_*'").use {
                    buildList { while (it.step()) add(it.getText(0)) }
                }
                check(aliases.size == 9)
                aliases.forEach { db.execSQL("DROP TRIGGER " + it) }
                db.execSQL("DROP TABLE library_alias_epoch")
                db.execSQL("DROP TABLE library_scrape_item")
                db.execSQL("DROP TABLE library_scrape_job")
                for (suffix in listOf("insert", "update", "delete")) {
                    db.execSQL("DROP TRIGGER game_arrival_guard_game_library_arrival_" + suffix)
                }
                db.execSQL("DROP TABLE game_library_arrival"); db.execSQL("PRAGMA user_version=69")
            }
            val bytes = source.readBytes(); val fingerprint = DatabaseGenerations.fingerprint(source, 69)
            val migrated = DurableStore.open(context, legacyName)
            try {
                migrated.snapshot()
                assertTrue(migrated.assetTransaction { GameLibraryArrivalGuards.valid(this) })
                assertTrue(arrivals821(migrated).isEmpty())
            } finally { migrated.close() }
            val active = DatabaseGenerations.activeFile(context, legacyName)
            assertNotEquals(source, active); assertArrayEquals(bytes, source.readBytes())
            assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 69))
            assertEquals(
            listOf(listOf(DatabaseGenerations.VERSION.toString())),
            providerUpgradeRows(active, "PRAGMA user_version"),
        )
            withLibraryScanFixture { fresh ->
                fresh.store.snapshot()
                val freshFile = DatabaseGenerations.activeFile(context, fresh.name)
                for (sql in listOf("PRAGMA table_info(game_library_arrival)",
                    "PRAGMA foreign_key_list(game_library_arrival)", "PRAGMA index_list(game_library_arrival)")) {
                    assertEquals(providerUpgradeRows(freshFile, sql), providerUpgradeRows(active, sql))
                }
            }
            } finally { deleteTestDatabase(context, legacyName) }
        }
    }
}
