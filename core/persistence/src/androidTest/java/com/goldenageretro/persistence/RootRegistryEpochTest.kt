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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootRegistryEpochTest {
    @Test fun rootMutationsAdvanceAtomicallyWhileNoOpAndRolledBackChangesDoNot() = runBlocking {
        fixture { store ->
            assertEquals(0L, epoch(store))
            store.assetTransaction { execSQL("INSERT INTO library_root VALUES ('one',NULL,NULL,'unavailable',1,NULL,NULL,NULL)") }
            assertEquals(1L, epoch(store))
            store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=availabilityRevision WHERE rootId='one'") }
            assertEquals(1L, epoch(store))
            store.assetTransaction { execSQL("INSERT OR IGNORE INTO library_root VALUES ('one',NULL,NULL,'unavailable',1,NULL,NULL,NULL)") }
            assertEquals(1L, epoch(store))
            store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='one'") }
            assertEquals(2L, epoch(store))
            try {
                store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=3 WHERE rootId='one'"); error("rollback") }
            } catch (_: IllegalStateException) { }
            assertEquals(2L, epoch(store))
            store.assetTransaction { execSQL("DELETE FROM library_root WHERE rootId='one'") }
            assertEquals(3L, epoch(store))
        }
    }

    @Test fun epochOverflowAndMissingMetadataRefuseRootWritesWithoutPartialMutation() = runBlocking {
        for (sql in listOf("UPDATE library_root_registry SET revision=9223372036854775807", "DELETE FROM library_root_registry")) fixture { store ->
            store.assetTransaction { execSQL(sql) }
            var refused = false
            try { store.assetTransaction { execSQL("INSERT INTO library_root VALUES ('one',NULL,NULL,'unavailable',1,NULL,NULL,NULL)") } }
            catch (_: Exception) { refused = true }
            assertTrue(refused)
            store.assetTransaction { usePrepared("SELECT COUNT(*) FROM library_root") { check(it.step()); assertEquals(0L, it.getLong(0)) } }
        }
    }

    @Test fun missingTriggerIsNotSilentlyRecreatedAndCannotAuthorizeCapture() = runBlocking {
        fixture { store ->
            store.assetTransaction { execSQL("DROP TRIGGER library_root_registry_insert") }
            assertEquals(null, epoch(store))
            assertEquals(ScanActionMembershipResult.Ineligible, ScanActionMembership.forStore(store).begin(UUID.randomUUID()))
        }
    }

    @Test fun reopeningWithMissingTriggerRefusesWithoutRepairingIt() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-root-epoch-reopen-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            store.snapshot()
            val active = DatabaseGenerations.activeFile(context, name)
            store.assetTransaction { execSQL("DROP TRIGGER library_root_registry_delete") }
            store.close(); store = DurableStore.open(context, name)
            var refused = false
            try { store.snapshot() } catch (_: Exception) { refused = true }
            assertTrue(refused)
            androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(active.path).use { db ->
                db.prepare("SELECT COUNT(*) FROM sqlite_master WHERE name='library_root_registry_delete'").use { check(it.step()); assertEquals(0L, it.getLong(0)) }
            }
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    private suspend fun epoch(store: DurableStore) = store.assetTransaction { RootRegistryEpoch.current(this) }
    private suspend fun fixture(block: suspend (DurableStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-root-epoch-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { store.snapshot(); block(store) } finally { store.close(); deleteTestDatabase(context, name) }
    }
}
