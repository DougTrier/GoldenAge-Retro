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
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalLibraryBindingGuardsTest {
    @Test fun insertAndUpdateCannotCreateCrossTableSourceOrGameCollisions() {
        for (first in tables) fixture { db ->
            val second=tables.single { it!=first }
            db.execSQL("INSERT INTO $first VALUES ('profile','provider','file','game')")
            rejected { db.execSQL("INSERT INTO $second VALUES ('profile','provider','file','other-game')") }
            rejected { db.execSQL("INSERT INTO $second VALUES ('profile','provider','other-file','game')") }
            db.execSQL("INSERT INTO $second VALUES ('profile','provider','other-file','other-game')")
            rejected { db.execSQL("UPDATE $second SET entryDocumentId='file'") }
            rejected { db.execSQL("UPDATE $second SET gameId='game'") }
            rejected { db.execSQL("UPDATE $first SET entryDocumentId='other-file'") }
            rejected { db.execSQL("UPDATE $first SET gameId='other-game'") }
            assertTrue(LocalLibraryBindingGuards.current(db))
        }
    }

    @Test fun profilesAuthoritiesAndDistinctOpaqueDocumentsDoNotMerge() = fixture { db ->
        db.execSQL("INSERT INTO local_library_identity VALUES ('profile','provider','file','game')")
        db.execSQL("INSERT INTO local_library_source_identity VALUES ('other-profile','provider','file','other-profile-game')")
        db.execSQL("INSERT INTO local_library_source_identity VALUES ('profile','other-provider','file','other-provider-game')")
        db.execSQL("INSERT INTO local_library_source_identity VALUES ('profile','provider','variant','variant-game')")
        assertTrue(LocalLibraryBindingGuards.current(db))
    }

    @Test fun missingChangedExtraAndTemporaryGuardsRefuseWithoutRepair() {
        val changes=listOf(
            "DROP TRIGGER local_library_binding_guard_source_insert",
            "CREATE TRIGGER local_library_binding_guard_extra BEFORE INSERT ON local_library_identity BEGIN SELECT 1; END",
            "CREATE TEMP TRIGGER local_library_binding_guard_temp BEFORE INSERT ON local_library_identity BEGIN SELECT 1; END",
        )
        for (sql in changes) fixture { db ->
            db.execSQL(sql)
            assertFalse(LocalLibraryBindingGuards.current(db)); assertFalse(LocalLibraryBindingGuards.current(db))
        }
        fixture { db ->
            db.execSQL("DROP TRIGGER local_library_binding_guard_source_insert")
            db.execSQL("CREATE TRIGGER local_library_binding_guard_source_insert BEFORE INSERT ON local_library_source_identity BEGIN SELECT 1; END")
            assertFalse(LocalLibraryBindingGuards.current(db))
        }
    }

    @Test fun malformedBirthFormatRemainsConflictAndCannotBeInventedAsMissing() = runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="persistence-test-source-binding-guards-${UUID.randomUUID()}.db"
        val store=DurableStore.open(context,name); val game=UUID.randomUUID()
        try {
            store.assetTransaction {
                execSQL("INSERT INTO game_identity VALUES ('$game','local_library',NULL,1,0)")
                execSQL("INSERT INTO local_library_source_identity VALUES ('profile','provider','file','$game',X'00','not-a-qualified-birth',1)")
            }
            val identities=LocalLibraryIdentities.forStore(store)
            assertEquals(LocalLibraryIdentityResult.Conflict,identities.find(LocalLibrarySourceKey("profile","provider","file")))
            assertEquals(LocalLibraryIdentityResult.Missing,identities.find(LocalLibrarySourceKey("profile","provider","other")))
        } finally { store.close(); deleteTestDatabase(context,name) }
    }

    private fun fixture(test: (SQLiteConnection) -> Unit) {
        BundledSQLiteDriver().open(":memory:").use { db ->
            for (table in tables) db.execSQL("CREATE TABLE $table (androidProfile TEXT NOT NULL,providerAuthority TEXT NOT NULL,entryDocumentId TEXT NOT NULL,gameId TEXT NOT NULL UNIQUE,PRIMARY KEY(androidProfile,providerAuthority,entryDocumentId))")
            LocalLibraryBindingGuards.install(db); assertTrue(LocalLibraryBindingGuards.current(db)); test(db)
        }
    }
    private fun rejected(operation: () -> Unit) {
        var refused=false
        try { operation() } catch (_: android.database.SQLException) { refused=true } catch (_: androidx.sqlite.SQLiteException) { refused=true }
        assertTrue("Expected cross-binding constraint",refused)
    }
    private val tables=listOf("local_library_identity","local_library_source_identity")
}
