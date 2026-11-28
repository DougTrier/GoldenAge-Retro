/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.providers.GameProviderLocatorCodec
import com.goldenageretro.persistence.providers.MoonlightApplication
import com.goldenageretro.persistence.providers.MoonlightGameLocator
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Actual SQLite schema boundary only; seeded whole56/Room upgrade is a separate required qualification. */
@RunWith(AndroidJUnit4::class)
class GameProviderSchemaTest {
    private val host = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun <T> schema(block: (SQLiteConnection) -> T): T =
        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL("CREATE TABLE game_identity(gameId TEXT NOT NULL PRIMARY KEY)")
            db.execSQL("CREATE TABLE operation_receipt(operationId TEXT NOT NULL PRIMARY KEY)")
            SchemaFiftySixToFiftySeven.migrate(db)
            db.execSQL("INSERT INTO game_identity VALUES ('game-a'),('game-b')")
            db.execSQL("INSERT INTO game_provider_instance VALUES ('source-a','moonlight','PC A',1)")
            db.execSQL("INSERT INTO game_provider_instance VALUES ('source-b','moonlight','PC B',1)")
            block(db)
        }

    private fun target(db: SQLiteConnection, target: String = "target-a", source: String = "source-a") {
        db.prepare("INSERT INTO game_provider_target VALUES (?,'game-a',?,'17','Observed',?,'digest',1,2)").use {
            it.bindText(1, target)
            it.bindText(2, source)
            it.bindBlob(3, locator(17))
            it.step()
        }
    }

    private fun locator(appId: Int): ByteArray = checkNotNull(
        GameProviderLocatorCodec.encode(MoonlightGameLocator(host, MoonlightApplication.VerifiedId(appId))),
    )

    private fun count(db: SQLiteConnection, table: String): Long = db.prepare("SELECT count(*) FROM $table").use {
        check(it.step())
        it.getLong(0)
    }

    @Test fun s01DuplicateInstanceItemCannotCreateAnotherTarget() = schema { db ->
        target(db)
        val failure = runCatching { target(db, "target-b") }.exceptionOrNull()
        assertTrue("one instance/item cannot create a duplicate target", failure is SQLiteException)
        assertEquals(1L, count(db, "game_provider_target"))
    }

    @Test fun s02AnotherHostCanRetainTheSameProviderItem() = schema { db ->
        target(db)
        target(db, "target-b", "source-b")
        assertEquals("the same item on another host retains a separate target", 2L, count(db, "game_provider_target"))
    }

    @Test fun s03PreferenceCannotBelongToAnotherGame() = schema { db ->
        target(db)
        val failure = runCatching {
            db.execSQL("INSERT INTO game_provider_preference VALUES ('game-b','target-a',1,3)")
        }.exceptionOrNull()
        assertTrue("a preference cannot name another game's target", failure is SQLiteException)
        assertEquals(0L, count(db, "game_provider_preference"))
    }

    @Test fun s04ReceiptRetirementRetainsTargetAndPreference() = schema { db ->
        target(db)
        db.execSQL("INSERT INTO game_provider_preference VALUES ('game-a','target-a',1,3)")
        db.execSQL("INSERT INTO operation_receipt VALUES ('operation-a')")
        db.execSQL("INSERT INTO game_provider_receipt VALUES ('operation-a','preference','game-a',NULL,'target-a',3,1)")
        db.execSQL("DELETE FROM operation_receipt")
        assertEquals("retiring the global receipt retires its supplemental outcome", 0L,
            count(db, "game_provider_receipt"))
        assertEquals("receipt retirement preserves launch targets", 1L, count(db, "game_provider_target"))
        assertEquals("receipt retirement preserves desired choices", 1L, count(db, "game_provider_preference"))
    }

    private fun fingerprint(db: SQLiteConnection): String {
        val queries = linkedMapOf<String, FingerprintQuery>()
        GameProviderFingerprint.appendTo(queries, 57)
        val digest = MessageDigest.getInstance("SHA-256")
        for ((table, definition) in queries) GenerationFingerprintEncoding.table(db, digest, table, definition)
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    @Test fun s05BinaryLocatorChangesCannotDisappearAfterNul() = schema { db ->
        target(db)
        val before = fingerprint(db)
        db.prepare("UPDATE game_provider_target SET locator=? WHERE targetId='target-a'").use {
            it.bindBlob(1, locator(18))
            it.step()
        }
        assertNotEquals("a binary locator change after NUL changes the recovery fingerprint", before, fingerprint(db))
    }

    @Test fun s06EveryNewOwnerIsInTheRecoveryInventory() = schema { db ->
        val expected = listOf("game_provider_instance", "game_provider_target",
            "game_provider_preference", "game_provider_receipt")
        val queries = linkedMapOf<String, FingerprintQuery>()
        GameProviderFingerprint.appendTo(queries, 57)
        assertEquals("all four provider owners are fingerprinted", expected, queries.keys.toList())
        assertEquals(2L, count(db, "game_provider_instance"))
        for (table in expected.drop(1)) assertEquals(0L, count(db, table))
        val old = linkedMapOf<String, FingerprintQuery>()
        GameProviderFingerprint.appendTo(old, 56)
        assertTrue("schema56 never reads provider tables", old.isEmpty())
    }
}
