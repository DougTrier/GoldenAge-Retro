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
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Frozen56 → registered57 migration → current Room generation; external providers are never accessed. */
@RunWith(AndroidJUnit4::class)
class GameProviderUpgradeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tables = listOf("game_provider_instance", "game_provider_target",
        "game_provider_preference", "game_provider_receipt")

    private suspend fun <T> fixture(block: suspend (GameProviderUpgradeFixture) -> T): T {
        val fixture = GameProviderUpgradeFixture(context)
        try {
            fixture.seed()
            return block(fixture)
        } finally { fixture.clean() }
    }

    /** A missing migration produces the named assertion, while retaining the underlying exception as context. */
    private suspend fun upgrade(fixture: GameProviderUpgradeFixture): File {
        val result = runCatching { DatabaseGenerations.prepare(context, fixture.name) }
        assertNotNull("the registered56→57 route upgrades the retained source: ${result.exceptionOrNull()}",
            result.getOrNull())
        return checkNotNull(result.getOrNull())
    }

    @Test fun u01RegisteredUpgradeRetainsEveryOldFingerprintAndSeededOwner() = runBlocking {
        fixture { fixture ->
            val sourceHash = providerUpgradeSha(fixture.source)
            val before = (1..56).associateWith { DatabaseGenerations.fingerprint(fixture.source, it) }
            val active = upgrade(fixture)
            assertEquals("original56 file bytes remain exact", sourceHash, providerUpgradeSha(fixture.source))
            assertEquals(listOf(listOf("56")), providerUpgradeRows(fixture.source, "PRAGMA user_version"))
            assertEquals(listOf(listOf(DatabaseGenerations.VERSION.toString())),
                providerUpgradeRows(active, "PRAGMA user_version"))
            for ((version, fingerprint) in before) {
                assertEquals("schema$version inventory values and trigger definitions are retained", fingerprint,
                    DatabaseGenerations.fingerprint(active, version))
            }
            assertEquals(listOf(listOf("1", "0", "7", "8", "9")), providerUpgradeRows(active,
                "SELECT favorite,hidden,favoriteRevision,hiddenRevision,stateRevision FROM library_game_state"))
            assertEquals(listOf(listOf("retained-route", "4")), providerUpgradeRows(active,
                "SELECT routeId,revision FROM game_emulator_choice"))
            assertEquals(listOf(listOf("gameboy", "offline", "3")), providerUpgradeRows(active,
                "SELECT desiredPlatformId,availability,availabilityRevision FROM library_root"))
            for (table in tables) assertEquals("new provider owners start empty", listOf(listOf("0")),
                providerUpgradeRows(active, "SELECT count(*) FROM $table"))
        }
    }

    private fun shape(file: File, table: String): List<List<String?>> = providerUpgradeRows(file,
        "SELECT name,type,\"notnull\",dflt_value,pk FROM pragma_table_info('$table') ORDER BY cid")

    private fun indexes(file: File, table: String): List<List<String?>> = providerUpgradeRows(file,
        "SELECT l.name,l.\"unique\",i.seqno,i.name FROM pragma_index_list('$table') l " +
            "JOIN pragma_index_info(l.name) i WHERE l.origin='c' ORDER BY l.name,i.seqno")

    private fun foreignKeys(file: File, table: String): List<List<String?>> = providerUpgradeRows(file,
        "SELECT \"table\",\"from\",\"to\",on_update,on_delete,seq FROM pragma_foreign_key_list('$table') " +
            "ORDER BY \"table\",id,seq")

    @Test fun u02MigratedProviderStructureMatchesFreshRoomAndNormativeOwnership() = runBlocking {
        fixture { fixture ->
            val migrated = upgrade(fixture)
            val fresh = File(context.cacheDir, "${fixture.name}.fresh")
            try {
                val db = DatabaseGenerations.room(context, fresh)
                try { db.useWriterConnection { it.execSQL("SELECT 1") } } finally { db.close() }
                for (table in tables) {
                    assertEquals("$table columns match actual fresh Room", shape(fresh, table), shape(migrated, table))
                    assertEquals("$table indexes match actual fresh Room", indexes(fresh, table),
                        indexes(migrated, table))
                    assertEquals("$table FKs match actual fresh Room", foreignKeys(fresh, table),
                        foreignKeys(migrated, table))
                }
                assertEquals(listOf("targetId", "gameId", "instanceId", "itemId", "observedLabel", "locator",
                    "locatorDigest", "configurationRevision", "observationRevision"),
                    shape(migrated, "game_provider_target").map { it.first() })
                val preference = foreignKeys(migrated, "game_provider_preference")
                assertTrue("preferred target belongs to the same game", preference.containsAll(listOf(
                    listOf("game_provider_target", "targetId", "targetId", "NO ACTION", "RESTRICT", "0"),
                    listOf("game_provider_target", "gameId", "gameId", "NO ACTION", "RESTRICT", "1"))))
                assertTrue("receipt retirement is tied to the global operation namespace",
                    foreignKeys(migrated, "game_provider_receipt").contains(
                        listOf("operation_receipt", "operationId", "operationId", "NO ACTION", "CASCADE", "0")))
            } finally {
                for (suffix in listOf("", "-wal", "-shm", "-journal")) File(fresh.path + suffix).delete()
            }
        }
    }

    private fun addProviderOwners(fixture: GameProviderUpgradeFixture, active: File, afterOwner: () -> Unit) {
        BundledSQLiteDriver().open(active.path).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL("INSERT INTO game_provider_instance VALUES ('source-a','moonlight','PC',1)")
            afterOwner()
            db.execSQL("INSERT INTO game_provider_target VALUES " +
                "('target-a','${fixture.game}','source-a','17','Observed',X'000011','digest',1,2)")
            afterOwner()
            db.execSQL("INSERT INTO game_provider_preference VALUES ('${fixture.game}','target-a',1,3)")
            afterOwner()
            db.execSQL("INSERT INTO game_provider_receipt VALUES " +
                "('${fixture.operation}','preference','${fixture.game}',NULL,'target-a',3,1)")
            afterOwner()
            db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { check(it.step() && it.getLong(0) == 0L) }
        }
    }

    @Test fun u03ProviderOwnershipChangesOnlyTheNewFingerprint() = runBlocking {
        fixture { fixture ->
            val active = upgrade(fixture)
            val old = DatabaseGenerations.fingerprint(active, 56)
            var current = DatabaseGenerations.fingerprint(active, 57)
            addProviderOwners(fixture, active) {
                assertEquals("provider owners never rewrite the historical56 inventory", old,
                    DatabaseGenerations.fingerprint(active, 56))
                val next = DatabaseGenerations.fingerprint(active, 57)
                assertNotEquals("each provider owner's values are included in57 recovery", current, next)
                current = next
            }
        }
    }

    @Test fun u04OversizedBinaryLocatorCannotBeAcceptedByRecovery() = runBlocking {
        fixture { fixture ->
            val active = upgrade(fixture)
            addProviderOwners(fixture, active) { }
            val old = DatabaseGenerations.fingerprint(active, 56)
            BundledSQLiteDriver().open(active.path).use { db ->
                db.prepare("UPDATE game_provider_target SET locator=? WHERE targetId='target-a'").use {
                    it.bindBlob(1, ByteArray(4097))
                    it.step()
                }
            }
            val failure = runCatching { DatabaseGenerations.fingerprint(active, 57) }.exceptionOrNull()
            assertTrue("recovery refuses a locator beyond4096 raw bytes", failure is DatabaseRecoveryRequired)
            assertEquals("schema56 never reads the oversized new owner", old,
                DatabaseGenerations.fingerprint(active, 56))
        }
    }
}
