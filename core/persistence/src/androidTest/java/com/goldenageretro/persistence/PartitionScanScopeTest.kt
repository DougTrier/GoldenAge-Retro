/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real action and folder metadata on an otherwise empty store. No grants, game files or provider access. */
@RunWith(AndroidJUnit4::class)
class PartitionScanScopeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun stopDuringInitializationCannotBeLostByEitherFlagReset() = withScope { _, _ ->
        val controller = LibraryScanController.forTesting(
            this,
            coverage = { error("The stopped request must not open folders") },
        ) { error("The stopped request must not create a source") }
        var checks = 0
        assertEquals(LibraryScanStatus.Stopped, controller.scanGames(fresh = true) { checks++; false })
        assertEquals(LibraryScanStatus.Stopped, controller.scanPlatform("nds") { checks++; false })
        assertEquals(2, checks)
    }

    @Test fun aReplacementActionOwnsAnOtherwiseUnchangedWalk() = withScope { scope, owner ->
        val replacement = UUID.randomUUID().toString()
        assetTransaction {
            execSQL("UPDATE scan_action SET phase='abandoned', activeSlot=NULL, actionRevision=2 WHERE activeSlot=1")
            claim(replacement, scope.registryRevision)
        }
        bulkScanTransaction { meta ->
            assertFalse(scope.matches(this, meta, owner))
            assertTrue(scope.matches(this, meta, replacement))
        }
    }

    @Test fun aRootChangeInvalidatesTheWalkEvenWhenTheOriginalValueReturns() = withScope { scope, owner ->
        assetTransaction {
            execSQL("UPDATE library_root SET treeDocumentId='moved' WHERE rootId='root'")
            execSQL("UPDATE library_root SET treeDocumentId='tree' WHERE rootId='root'")
        }
        bulkScanTransaction { meta ->
            assertEquals(scope.registryRevision + 2, checkNotNull(RootRegistryEpoch.current(this)))
            assertFalse(scope.matches(this, meta, owner))
        }
    }

    @Test fun switchingOneTickWithoutChangingTheCountRejectsTheOldWalk() = withScope { scope, owner ->
        assetTransaction {
            execSQL("DELETE FROM library_root_include WHERE rootId='root' AND documentId='first'")
            execSQL("INSERT INTO library_root_include(rootId,documentId) VALUES ('root','second')")
        }
        bulkScanTransaction { meta ->
            assertEquals(scope.registryRevision, checkNotNull(RootRegistryEpoch.current(this)))
            assertFalse(scope.matches(this, meta, owner))
            val current = PartitionScanScope.read(this, meta, scope.registryRevision, installPlatforms = false)
            assertEquals(mapOf("root" to setOf("second")), current.includedByRoot)
            assertTrue(current.matches(this, meta, owner))
        }
    }

    @Test fun unrelatedStoreRevisionKeepsTheWalkButIdentityChangesDoNot() = withScope { scope, owner ->
        val prior = assetTransaction { meta ->
            execSQL("UPDATE store_meta SET revision=revision+1 WHERE id=1")
            meta.revision
        }
        bulkScanTransaction { meta ->
            assertEquals(prior + 1, meta.revision)
            assertTrue(scope.matches(this, meta, owner))
            assertFalse(scope.copy(generation = UUID.randomUUID().toString()).matches(this, meta, owner))
            assertFalse(scope.copy(epoch = scope.epoch + 1).matches(this, meta, owner))
        }
    }

    @Test fun validationRefusesAMissingPlatformWithoutReinstallingIt() = withScope { scope, owner ->
        assertTrue("nes" in scope.platforms)
        assetTransaction { execSQL("DELETE FROM platform WHERE platformId='nes'") }
        bulkScanTransaction { meta ->
            val changes = LibraryProjectionQueries.totalChanges(this)
            assertFalse(scope.matches(this, meta, owner))
            assertEquals(changes, LibraryProjectionQueries.totalChanges(this))
            assertFalse(PlatformRegistry.registered(this, "nes"))
        }
    }

    private suspend fun PooledConnection.claim(owner: String, revision: Long) {
        usePrepared(
            "INSERT INTO scan_action(actionId,registryRevision,phase,afterRootId,actionRevision,activeSlot) " +
                "VALUES (?,?,'running',NULL,1,1)"
        ) {
            it.bindText(1, owner)
            it.bindLong(2, revision)
            it.step()
        }
    }

    private fun withScope(exercise: suspend DurableStore.(PartitionScanScope, String) -> Unit) = runBlocking {
        val name = "persistence-test-scan-scope-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        val owner = UUID.randomUUID().toString()
        try {
            val scope = store.callerBoundTransaction { meta ->
                execSQL(
                    "INSERT INTO library_root(rootId,grantUri,availability,availabilityRevision,androidProfile," +
                        "providerAuthority,treeDocumentId) VALUES ('root','content://fixture/tree/tree'," +
                        "'available',1,'personal','fixture','tree')"
                )
                execSQL("INSERT INTO library_root_include(rootId,documentId) VALUES ('root','first')")
                val registry = checkNotNull(RootRegistryEpoch.current(this))
                claim(owner, registry)
                PartitionScanScope.read(this, meta, registry, installPlatforms = true).also {
                    assertTrue(it.matches(this, meta, owner))
                    assertEquals(mapOf("root" to setOf("first")), it.includedByRoot)
                }
            }
            store.exercise(scope, owner)
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }
}
