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
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real SQLite 62→63 boundary using the retained Room62 export, never a handmade replacement schema.
 * Existing schema definitions and seeded identity/user state must survive; typed receipt retirement must keep
 * collection membership. This does not qualify copied-generation/process-death recovery or device migration.
 */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionMigrationTest {
    private val collection = "00000000-0000-0000-0000-000000000001"
    private val game = "00000000-0000-0000-0000-000000000002"
    private val operation = "00000000-0000-0000-0000-000000000003"

    private fun <T> exported62(block: (SQLiteConnection) -> T): T =
        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            val database = assets.open("com.goldenageretro.persistence.StoreDatabase/62.json")
                .bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()).getJSONObject("database") }
            assertEquals(62, database.getInt("version"))
            val entities = database.getJSONArray("entities")
            for (index in 0 until entities.length()) {
                val entity = entities.getJSONObject(index)
                val name = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\u0024{TABLE_NAME}", name))
                // Older retained exports omit the property only when there are no indexes.
                if (!entity.has("indices")) continue
                val indices = entity.getJSONArray("indices")
                for (position in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(position).getString("createSql")
                        .replace("\u0024{TABLE_NAME}", name))
                }
            }
            val setup = database.getJSONArray("setupQueries")
            for (index in 0 until setup.length()) db.execSQL(setup.getString(index))
            RootRegistryEpoch.install(db)
            ProjectionEvidenceEpoch.install(db, 44)
            LocalLibraryBindingGuards.install(db)
            LibraryProjectionEpoch.install(db, 39)
            LibraryBrowseEpoch.install(db)
            LibraryGameStateEpoch.install(db)
            LibraryMembershipEpoch.install(db)
            LibraryFolderChoiceEpoch.install(db)
            db.execSQL("PRAGMA user_version=62")
            db.execSQL("INSERT INTO game_identity(gameId,kind,canonicalGameId,linkRevision,tombstoned) " +
                "VALUES ('$game','local_library',NULL,7,0)")
            db.execSQL("INSERT INTO library_game_state(gameId,favorite,hidden,identityLinkRevision," +
                "favoriteRevision,hiddenRevision,stateRevision) VALUES ('$game',1,1,7,8,9,10)")
            db.execSQL("INSERT INTO operation_receipt(operationId,digest,epoch,revision,encodedBytes) " +
                "VALUES ('$operation','retained-digest',1,10,256)")
            block(db)
        }

    private fun definitions(db: SQLiteConnection): List<Pair<String, String>> = db.prepare(
        "SELECT name,sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY name",
    ).use { statement ->
        buildList { while (statement.step()) add(statement.getText(0) to statement.getText(1)) }
    }

    private fun values(db: SQLiteConnection, sql: String): List<String?> = db.prepare(sql).use { statement ->
        check(statement.step())
        val result = (0 until statement.getColumnCount()).map { if (statement.isNull(it)) null else statement.getText(it) }
        check(!statement.step())
        result
    }

    private fun collection(db: SQLiteConnection) {
        db.execSQL("INSERT INTO library_collection VALUES ('$collection','Golf','Golf',11,11,11,0,11,1,11,1000)")
        db.execSQL("INSERT INTO library_collection_member VALUES ('$collection','$game',7,1,12)")
        db.execSQL("INSERT INTO library_collection_receipt VALUES " +
            "('$operation','$collection','retained-digest','CREATE',10,'APPLIED')")
    }

    @Test fun additiveMigrationPreservesEveryOldDefinitionAndSeededIdentityUserStateReceipt() = exported62 { db ->
        val before = definitions(db)
        val identity = values(db, "SELECT * FROM game_identity WHERE gameId='$game'")
        val state = values(db, "SELECT * FROM library_game_state WHERE gameId='$game'")
        val receipt = values(db, "SELECT * FROM operation_receipt WHERE operationId='$operation'")
        db.execSQL("BEGIN IMMEDIATE")
        try {
            SchemaSixtyTwoToSixtyThree.migrate(db)
            assertEquals(before, definitions(db).filter { entry -> before.any { it.first == entry.first } })
            assertEquals(identity, values(db, "SELECT * FROM game_identity WHERE gameId='$game'"))
            assertEquals(state, values(db, "SELECT * FROM library_game_state WHERE gameId='$game'"))
            assertEquals(receipt, values(db, "SELECT * FROM operation_receipt WHERE operationId='$operation'"))
            assertEquals(listOf("1", "0"), values(db, "SELECT * FROM library_collection_epoch"))
            assertTrue("all foreign keys are valid", db.prepare("PRAGMA foreign_key_check").use { !it.step() })
        } finally { db.execSQL("ROLLBACK") }
        assertEquals(before, definitions(db))
    }

    @Test fun typedReceiptRetirementCannotDeleteCollectionMembershipOrExistingUserState() = exported62 { db ->
        SchemaSixtyTwoToSixtyThree.migrate(db)
        collection(db)
        val member = values(db, "SELECT * FROM library_collection_member")
        val state = values(db, "SELECT * FROM library_game_state")
        db.execSQL("DELETE FROM operation_receipt WHERE operationId='$operation'")
        assertEquals(listOf("0"), values(db, "SELECT COUNT(*) FROM library_collection_receipt"))
        assertEquals(member, values(db, "SELECT * FROM library_collection_member"))
        assertEquals(state, values(db, "SELECT * FROM library_game_state"))
        val failure = runCatching { db.execSQL("DELETE FROM game_identity WHERE gameId='$game'") }.exceptionOrNull()
        assertTrue("retained membership protects the referenced identity", failure is SQLiteException)
        assertEquals(member, values(db, "SELECT * FROM library_collection_member"))
    }

    @Test fun recoveryInventoryAddsAllCollectionOwnersAndClockWithoutChangingTheSchema62Prefix() {
        val before = GenerationFingerprintQueries.forVersion(62)
        val current = GenerationFingerprintQueries.forVersion(63)
        assertEquals(before.toList(), current.toList().take(before.size))
        assertEquals(listOf("library_collection", "library_collection_member", "library_collection_epoch",
            "library_collection_receipt", "sqlite_master WHERE type='trigger' AND " +
                "(name GLOB 'library_collection_clock_*' OR tbl_name='library_collection_epoch')"),
            current.keys.toList().drop(before.size))
        assertEquals(listOf("collectionId", "gameId", "identityLinkRevision", "present", "revision") to
            "collectionId,gameId", current["library_collection_member"])
        assertNotEquals(before, current)
    }
}
