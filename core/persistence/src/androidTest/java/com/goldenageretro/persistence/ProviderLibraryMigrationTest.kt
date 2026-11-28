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
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderLocatorCodec
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real SQLite 63→64 boundary using the retained Room63 export, never a handmade replacement schema (baseline296).
 * Every existing definition and seeded identity/user/provider/collection value must survive; the two additive owner
 * tables start empty with no inferred legacy first-seen date, and their six persistent guards refuse REPLACE, changed
 * fields and deletion. This does not qualify copied-generation/process-death recovery, a fresh schema64 export or
 * device migration.
 */
@RunWith(AndroidJUnit4::class)
class ProviderLibraryMigrationTest {
    private val collection = "00000000-0000-0000-0000-000000000001"
    private val game = "00000000-0000-0000-0000-000000000002"
    private val operation = "00000000-0000-0000-0000-000000000003"
    private val instance = "00000000-0000-0000-0000-000000000004"
    private val target = "00000000-0000-0000-0000-000000000005"
    private val providerOperation = "00000000-0000-0000-0000-000000000006"
    private val providerGame = "00000000-0000-0000-0000-000000000007"

    private fun <T> exported63(block: (SQLiteConnection) -> T): T =
        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            val database = assets.open("com.goldenageretro.persistence.StoreDatabase/63.json")
                .bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()).getJSONObject("database") }
            assertEquals(63, database.getInt("version"))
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
            LibraryCollectionEpoch.install(db)
            db.execSQL("PRAGMA user_version=63")
            seed(db)
            block(db)
        }

    /** Prior local identity/user state, shared receipt, existing provider rows and a collection with retained membership. */
    private fun seed(db: SQLiteConnection) {
        db.execSQL("INSERT INTO game_identity(gameId,kind,canonicalGameId,linkRevision,tombstoned) " +
            "VALUES ('$game','local_library',NULL,7,0)")
        db.execSQL("INSERT INTO library_game_state(gameId,favorite,hidden,identityLinkRevision," +
            "favoriteRevision,hiddenRevision,stateRevision) VALUES ('$game',1,1,7,8,9,10)")
        db.execSQL("INSERT INTO operation_receipt(operationId,digest,epoch,revision,encodedBytes) " +
            "VALUES ('$operation','retained-digest',1,10,256)")
        db.execSQL("INSERT INTO operation_receipt(operationId,digest,epoch,revision,encodedBytes) " +
            "VALUES ('$providerOperation','retained-provider-digest',1,13,256)")
        db.execSQL("INSERT INTO game_provider_instance(instanceId,kind,label,configurationRevision) " +
            "VALUES ('$instance','android-game','Android profile',11)")
        val locator = checkNotNull(GameProviderLocatorCodec.encode(AndroidGameLocator("games.sample", "games.sample.Main", 0)))
        db.prepare("INSERT INTO game_provider_target(targetId,gameId,instanceId,itemId,observedLabel,locator," +
            "locatorDigest,configurationRevision,observationRevision) VALUES (?,?,?,?,?,?,?,?,?)").use {
            it.bindText(1, target); it.bindText(2, game); it.bindText(3, instance); it.bindText(4, "item-retained")
            it.bindText(5, "Retained label"); it.bindBlob(6, locator); it.bindText(7, "retained-locator-digest")
            it.bindLong(8, 11); it.bindLong(9, 12); it.step()
        }
        db.execSQL("INSERT INTO game_provider_preference(gameId,targetId,identityLinkRevision,choiceRevision) " +
            "VALUES ('$game','$target',7,13)")
        db.execSQL("INSERT INTO game_provider_receipt(operationId,kind,gameId,instanceId,targetId,resultRevision," +
            "committedAtMillis) VALUES ('$providerOperation','choose','$game',NULL,'$target',13,1000)")
        db.execSQL("INSERT INTO library_collection VALUES ('$collection','Golf','Golf',11,11,11,0,11,1,11,1000)")
        db.execSQL("INSERT INTO library_collection_member VALUES ('$collection','$game',7,1,12)")
        db.execSQL("INSERT INTO library_collection_receipt VALUES " +
            "('$operation','$collection','retained-digest','CREATE',10,'APPLIED')")
    }

    private fun definitions(db: SQLiteConnection): List<Pair<String, String>> = db.prepare(
        "SELECT name,sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY name",
    ).use { statement ->
        buildList { while (statement.step()) add(statement.getText(0) to statement.getText(1)) }
    }

    /** Every row of every table, each column through quote() so types, NULLs and blobs compare exactly. */
    private fun contents(db: SQLiteConnection): Map<String, List<String>> {
        val tables = db.prepare("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
            "ORDER BY name").use { buildList { while (it.step()) add(it.getText(0)) } }
        return tables.associateWith { table ->
            val columns = db.prepare("PRAGMA table_info(\"$table\")").use { buildList { while (it.step()) add(it.getText(1)) } }
            db.prepare("SELECT ${columns.joinToString(",") { "quote(\"$it\")" }} FROM \"$table\"").use { s ->
                buildList { while (s.step()) add((0 until s.getColumnCount()).joinToString("|") { s.getText(it) }) }
            }.sorted()
        }
    }

    private fun rows(db: SQLiteConnection, sql: String): List<List<String?>> = db.prepare(sql).use { statement ->
        buildList {
            while (statement.step()) {
                add((0 until statement.getColumnCount()).map { if (statement.isNull(it)) null else statement.getText(it) })
            }
        }
    }

    private fun values(db: SQLiteConnection, sql: String): List<String?> = rows(db, sql).single()

    @Test fun additiveMigrationPreservesEveryOldDefinitionAndValueAndAddsOnlyEmptyGuardedOwners() = exported63 { db ->
        val before = definitions(db)
        val data = contents(db)
        assertEquals(listOf("1"), values(db, "SELECT COUNT(*) FROM game_provider_target WHERE targetId='$target'"))
        db.execSQL("BEGIN IMMEDIATE")
        try {
            SchemaSixtyThreeToSixtyFour.migrate(db)
            val after = definitions(db)
            assertEquals(before, after.filter { entry -> before.any { it.first == entry.first } })
            assertEquals(ADDED_DEFINITIONS.sorted(), after.map { it.first }.filter { name -> before.none { it.first == name } }.sorted())
            val migrated = contents(db)
            assertEquals(data, migrated.filterKeys { it in data.keys })
            assertEquals(setOf("game_library_birth", "game_provider_library_binding"), migrated.keys - data.keys)
            assertEquals(emptyList<String>(), migrated.getValue("game_library_birth"))
            assertEquals(emptyList<String>(), migrated.getValue("game_provider_library_binding"))
            assertEquals(listOf(listOf("gameId", "TEXT", "1", "1"), listOf("firstSeenMillis", "INTEGER", "1", "0"),
                listOf("birthRevision", "INTEGER", "1", "0")), columns(db, "game_library_birth"))
            assertEquals(listOf(listOf("instanceId", "TEXT", "1", "1"), listOf("gameItemId", "TEXT", "1", "2"),
                listOf("gameId", "TEXT", "1", "0"), listOf("bindingRevision", "INTEGER", "1", "0")),
                columns(db, "game_provider_library_binding"))
            assertEquals(listOf(listOf("game_identity", "gameId", "gameId", "NO ACTION", "RESTRICT")),
                foreignKeys(db, "game_library_birth"))
            assertEquals(listOf(listOf("game_identity", "gameId", "gameId", "NO ACTION", "RESTRICT"),
                listOf("game_provider_instance", "instanceId", "instanceId", "NO ACTION", "RESTRICT")),
                foreignKeys(db, "game_provider_library_binding"))
            assertEquals(listOf(listOf("sqlite_autoindex_game_library_birth_1", "1", "pk")),
                rows(db, "SELECT name,\"unique\",origin FROM pragma_index_list('game_library_birth') ORDER BY name"))
            assertEquals(listOf(listOf("index_game_provider_library_binding_gameId", "0", "c"),
                listOf("sqlite_autoindex_game_provider_library_binding_1", "1", "pk")),
                rows(db, "SELECT name,\"unique\",origin FROM pragma_index_list('game_provider_library_binding') ORDER BY name"))
            assertEquals(listOf(listOf("gameId")),
                rows(db, "SELECT name FROM pragma_index_info('index_game_provider_library_binding_gameId') ORDER BY seqno"))
            assertEquals(GUARDS, guards(db))
            assertTrue("all foreign keys are valid", db.prepare("PRAGMA foreign_key_check").use { !it.step() })
        } finally { db.execSQL("ROLLBACK") }
        assertEquals(before, definitions(db))
        assertEquals(data, contents(db))
    }

    @Test fun guardsRefuseReplaceChangeAndDeleteOfSeededOwnersWhileNoOpUpdatesPreserveValues() = exported63 { db ->
        SchemaSixtyThreeToSixtyFour.migrate(db)
        db.execSQL("INSERT INTO game_identity(gameId,kind,canonicalGameId,linkRevision,tombstoned) " +
            "VALUES ('$providerGame','provider_library',NULL,20,0)")
        db.execSQL("INSERT INTO game_library_birth(gameId,firstSeenMillis,birthRevision) " +
            "VALUES ('$providerGame',1700000000000,20)")
        db.execSQL("INSERT INTO game_provider_library_binding(instanceId,gameItemId,gameId,bindingRevision) " +
            "VALUES ('$instance','group-retained','$providerGame',20)")
        val birth = values(db, "SELECT * FROM game_library_birth")
        val binding = values(db, "SELECT * FROM game_provider_library_binding")
        assertEquals(listOf(providerGame, "1700000000000", "20"), birth)
        assertEquals(listOf(instance, "group-retained", providerGame, "20"), binding)
        val otherGame = "'$game'"
        val refused = listOf(
            "INSERT INTO game_library_birth VALUES ('$providerGame',1,21)",
            "INSERT OR REPLACE INTO game_library_birth VALUES ('$providerGame',1,21)",
            "REPLACE INTO game_library_birth VALUES ('$providerGame',1,21)",
            "INSERT OR IGNORE INTO game_library_birth VALUES ('$providerGame',1,21)",
            "UPDATE game_library_birth SET firstSeenMillis=1 WHERE gameId='$providerGame'",
            "UPDATE game_library_birth SET birthRevision=21 WHERE gameId='$providerGame'",
            "UPDATE game_library_birth SET gameId=$otherGame WHERE gameId='$providerGame'",
            "UPDATE OR REPLACE game_library_birth SET birthRevision=21",
            "DELETE FROM game_library_birth WHERE gameId='$providerGame'",
            "DELETE FROM game_library_birth",
            "INSERT INTO game_provider_library_binding VALUES ('$instance','group-retained','$providerGame',21)",
            "INSERT OR REPLACE INTO game_provider_library_binding VALUES ('$instance','group-retained',$otherGame,21)",
            "REPLACE INTO game_provider_library_binding VALUES ('$instance','group-retained','$providerGame',20)",
            "INSERT OR IGNORE INTO game_provider_library_binding VALUES ('$instance','group-retained','$providerGame',21)",
            "UPDATE game_provider_library_binding SET gameId=$otherGame",
            "UPDATE game_provider_library_binding SET bindingRevision=21",
            "UPDATE game_provider_library_binding SET gameItemId='group-moved'",
            "UPDATE game_provider_library_binding SET instanceId='00000000-0000-0000-0000-0000000000ff'",
            "DELETE FROM game_provider_library_binding WHERE gameItemId='group-retained'",
            "DELETE FROM game_provider_library_binding",
            "DELETE FROM game_identity WHERE gameId='$providerGame'",
            "DELETE FROM game_provider_instance WHERE instanceId='$instance'",
        )
        for (sql in refused) {
            val failure = runCatching { db.execSQL(sql) }.exceptionOrNull()
            assertTrue("$sql must be refused", failure is SQLiteException)
            assertEquals(birth, values(db, "SELECT * FROM game_library_birth"))
            assertEquals(binding, values(db, "SELECT * FROM game_provider_library_binding"))
        }
        for (sql in listOf(
            "UPDATE game_library_birth SET gameId=gameId,firstSeenMillis=firstSeenMillis,birthRevision=birthRevision",
            "UPDATE game_library_birth SET firstSeenMillis=1700000000000,birthRevision=20 WHERE gameId='$providerGame'",
            "UPDATE game_provider_library_binding SET instanceId=instanceId,gameItemId=gameItemId,gameId=gameId," +
                "bindingRevision=bindingRevision",
            "UPDATE game_provider_library_binding SET gameId='$providerGame',bindingRevision=20",
        )) {
            db.execSQL(sql)
            assertEquals("$sql addresses the retained row", listOf("1"), values(db, "SELECT changes()"))
            assertEquals(birth, values(db, "SELECT * FROM game_library_birth"))
            assertEquals(binding, values(db, "SELECT * FROM game_provider_library_binding"))
        }
        assertEquals(GUARDS, guards(db))
        assertTrue("all foreign keys are valid", db.prepare("PRAGMA foreign_key_check").use { !it.step() })
    }

    @Test fun recoveryInventoryKeepsTheSchema63PrefixAndAppendsOnlyBothOwnersAndGuardDefinitions() {
        val before = GenerationFingerprintQueries.forVersion(63)
        val current = GenerationFingerprintQueries.forVersion(64)
        assertEquals(before.toList(), current.toList().take(before.size))
        assertEquals(LibraryCollectionEpoch.TRIGGER_TABLE, before.keys.last())
        assertTrue(before.keys.none { it in setOf("game_library_birth", "game_provider_library_binding", TRIGGER_TABLE) })
        assertEquals(TRIGGER_TABLE, ProviderLibraryGuards.TRIGGER_TABLE)
        assertEquals(listOf("game_library_birth", "game_provider_library_binding", TRIGGER_TABLE),
            current.keys.toList().drop(before.size))
        assertEquals(listOf("gameId", "firstSeenMillis", "birthRevision") to "gameId", current["game_library_birth"])
        assertEquals(listOf("instanceId", "gameItemId", "gameId", "bindingRevision") to "instanceId,gameItemId",
            current["game_provider_library_binding"])
        assertEquals(listOf("name", "sql") to "name", current[TRIGGER_TABLE])
        assertNotEquals(before, current)
        exported63 { db ->
            SchemaSixtyThreeToSixtyFour.migrate(db)
            val appended = current.entries.toList().drop(before.size)
            for ((table, query) in appended.dropLast(1)) {
                assertEquals(emptyList<List<String?>>(), rows(db,
                    "SELECT ${query.first.joinToString(",")} FROM $table ORDER BY ${query.second}"))
            }
            val (triggerTable, triggerQuery) = appended.last()
            assertEquals(GUARDS.map { listOf(it.first, it.second) }, rows(db,
                "SELECT ${triggerQuery.first.joinToString(",")} FROM $triggerTable ORDER BY ${triggerQuery.second}"))
        }
    }

    private fun columns(db: SQLiteConnection, table: String): List<List<String?>> =
        rows(db, "SELECT name,type,\"notnull\",pk FROM pragma_table_info('$table') ORDER BY cid")

    private fun foreignKeys(db: SQLiteConnection, table: String): List<List<String?>> =
        rows(db, "SELECT \"table\",\"from\",\"to\",on_update,on_delete FROM pragma_foreign_key_list('$table') " +
            "ORDER BY \"table\",\"from\"")

    private fun guards(db: SQLiteConnection): List<Pair<String, String>> = db.prepare(
        "SELECT name,sql FROM sqlite_master WHERE type='trigger' AND (name GLOB 'provider_library_guard_*' OR " +
            "tbl_name IN ('game_library_birth','game_provider_library_binding')) ORDER BY name",
    ).use { statement -> buildList { while (statement.step()) add(statement.getText(0) to statement.getText(1)) } }

    private companion object {
        const val TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND " +
            "(name GLOB 'provider_library_guard_*' OR tbl_name IN ('game_library_birth','game_provider_library_binding'))"
        const val EXISTS = "provider library ownership already exists"
        const val IMMUTABLE = "provider library ownership immutable"
        const val RETAINED = "provider library ownership retained"

        /** Independently written exact definitions; a changed, missing or extra guard fails the comparison. */
        val GUARDS: List<Pair<String, String>> = listOf(
            "provider_library_guard_game_library_birth_delete" to
                "CREATE TRIGGER provider_library_guard_game_library_birth_delete BEFORE DELETE ON game_library_birth " +
                "BEGIN SELECT RAISE(ABORT,'$RETAINED'); END",
            "provider_library_guard_game_library_birth_insert" to
                "CREATE TRIGGER provider_library_guard_game_library_birth_insert BEFORE INSERT ON game_library_birth " +
                "WHEN EXISTS (SELECT 1 FROM game_library_birth WHERE gameId IS NEW.gameId) " +
                "BEGIN SELECT RAISE(ABORT,'$EXISTS'); END",
            "provider_library_guard_game_library_birth_update" to
                "CREATE TRIGGER provider_library_guard_game_library_birth_update BEFORE UPDATE ON game_library_birth " +
                "WHEN NEW.gameId IS NOT OLD.gameId OR NEW.firstSeenMillis IS NOT OLD.firstSeenMillis OR " +
                "NEW.birthRevision IS NOT OLD.birthRevision BEGIN SELECT RAISE(ABORT,'$IMMUTABLE'); END",
            "provider_library_guard_game_provider_library_binding_delete" to
                "CREATE TRIGGER provider_library_guard_game_provider_library_binding_delete BEFORE DELETE ON " +
                "game_provider_library_binding BEGIN SELECT RAISE(ABORT,'$RETAINED'); END",
            "provider_library_guard_game_provider_library_binding_insert" to
                "CREATE TRIGGER provider_library_guard_game_provider_library_binding_insert BEFORE INSERT ON " +
                "game_provider_library_binding WHEN EXISTS (SELECT 1 FROM game_provider_library_binding WHERE " +
                "instanceId IS NEW.instanceId AND gameItemId IS NEW.gameItemId) BEGIN SELECT RAISE(ABORT,'$EXISTS'); END",
            "provider_library_guard_game_provider_library_binding_update" to
                "CREATE TRIGGER provider_library_guard_game_provider_library_binding_update BEFORE UPDATE ON " +
                "game_provider_library_binding WHEN NEW.instanceId IS NOT OLD.instanceId OR " +
                "NEW.gameItemId IS NOT OLD.gameItemId OR NEW.gameId IS NOT OLD.gameId OR " +
                "NEW.bindingRevision IS NOT OLD.bindingRevision BEGIN SELECT RAISE(ABORT,'$IMMUTABLE'); END",
        )

        val ADDED_DEFINITIONS = listOf("game_library_birth", "game_provider_library_binding",
            "index_game_provider_library_binding_gameId") + GUARDS.map { it.first }
    }
}
