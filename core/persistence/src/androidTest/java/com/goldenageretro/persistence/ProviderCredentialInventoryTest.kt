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
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** Actual ordinary admission and complete-row validation; retained snapshots grant no authority. */
class ProviderCredentialInventoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var facade: ProviderStore
    private val provider = UUID.randomUUID()
    private val reference = ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1)

    @get:Rule val preserveFailures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
    }
    @Before fun setup() {
        name = "persistence-test-provider-${UUID.randomUUID()}.db"
        facade = ProviderStore.open(context, name)
    }
    @After fun close() = runBlocking { facade.close() }

    private fun config(id: UUID = provider) = checkNotNull(ProviderConnection.create(id, "Synthetic inventory", true,
        "https://example.com", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Bearer))
    private suspend fun command(id: UUID = provider, ref: ProviderCredentialReference? = reference): ProviderCommand {
        val before = facade.read(id)
        return ProviderCommand(before.status.generation, before.status.epoch, UUID.randomUUID(), before.record?.revision ?: 0,
            ProviderMutation.Put(config(id), ref))
    }
    private suspend fun put(id: UUID = provider, ref: ProviderCredentialReference? = reference) {
        assertTrue(facade.change(command(id, ref)) is ProviderResult.Durable)
    }
    private suspend fun mutate(sql: String) {
        val file = DatabaseGenerations.activeFile(context, name)
        facade.close()
        BundledSQLiteDriver().open(file.path).use { it.execSQL(sql) }
        facade = ProviderStore.open(context, name)
    }
    private suspend fun refusesInventory() {
        var called = false
        var failed = false
        try { facade.withCredentialInventory { called = true } } catch (_: Exception) { failed = true }
        assertTrue(failed)
        assertFalse(called)
    }

    @Test fun emptyConfiguredClearedAndRemovedProvidersRemainDistinct() = runBlocking {
        val empty = facade.withCredentialInventory { it }
        assertFalse(empty.hasProvider(provider)); assertFalse(empty.references(reference.vault, reference.generation))
        put()
        val active = facade.withCredentialInventory { it }
        assertTrue(active.hasProvider(provider)); assertTrue(active.references(reference.vault, reference.generation))
        assertEquals(ProviderReferenceClear.Cleared, facade.clearCredentialReference(provider, reference))
        facade.withCredentialInventory {
            assertTrue(it.hasProvider(provider)); assertFalse(it.references(reference.vault, reference.generation))
        }
        val row = facade.read(provider)
        assertTrue(facade.change(ProviderCommand(row.status.generation, row.status.epoch, UUID.randomUUID(),
            checkNotNull(row.record).revision, ProviderMutation.Remove(provider))) is ProviderResult.Durable)
        facade.withCredentialInventory { assertFalse(it.hasProvider(provider)) }
        // Old observations remain immutable history, never a current cleanup decision.
        assertFalse(empty.hasProvider(provider)); assertTrue(active.hasProvider(provider))
        assertTrue(active.references(reference.vault, reference.generation))
    }

    @Test fun aliasesPinGenerationRegardlessOfClaimedRevisionWithoutCrossingVaults() = runBlocking {
        put(); val alias = UUID.randomUUID(); put(alias, reference.copy(secretRevision = 99))
        assertEquals(ProviderReferenceClear.Cleared, facade.clearCredentialReference(provider, reference))
        facade.withCredentialInventory {
            assertTrue(it.hasProvider(provider)); assertTrue(it.hasProvider(alias))
            assertTrue(it.references(reference.vault, reference.generation))
            assertFalse(it.references(UUID.randomUUID(), reference.generation))
            assertFalse(it.references(reference.vault, UUID.randomUUID()))
        }
        assertTrue(facade.withCredentialReferences(reference) { it })
    }

    @Test fun all128ProvidersAreObservedAndOverfullNamespaceNeverBecomesAbsence() = runBlocking {
        val ids = List(128) { UUID.randomUUID() }
        for ((index, id) in ids.withIndex()) put(id, if (index == 127) reference else null)
        facade.withCredentialInventory {
            assertTrue(ids.all(it::hasProvider)); assertTrue(it.references(reference.vault, reference.generation))
        }
        val extra = UUID.randomUUID()
        assertEquals(ProviderResult.Capacity, facade.change(command(extra, null)))
        val encoded = config(extra).encode().joinToString("") { "%02x".format(it.toInt() and 255) }
        mutate("INSERT INTO provider_connection(providerId,revision,configuration) VALUES('$extra',1,X'$encoded')")
        refusesInventory()
    }

    @Test fun malformedUnrelatedConfigurationPreventsCallbackEvenWhenReferenceMatches() = runBlocking {
        put(); val unrelated = UUID.randomUUID(); put(unrelated, null)
        mutate("UPDATE provider_connection SET configuration=zeroblob(1025) WHERE providerId='$unrelated'")
        refusesInventory()
        var called = false; var failed = false
        try { facade.withCredentialReferences(reference) { called = true } } catch (_: Exception) { failed = true }
        assertTrue(failed); assertFalse(called)
    }

    @Test fun malformedReferenceProofPreventsInventoryPublication() = runBlocking {
        put()
        mutate("UPDATE provider_connection SET referenceStoreGeneration='${UUID.randomUUID()}'")
        refusesInventory()
    }

    @Test fun callbackHasNoSqlTransactionButOwnsAdmissionAndFailureReleasesIt() = runBlocking {
        put(); val update = command(ref = null); val file = DatabaseGenerations.activeFile(context, name)
        var failed = false
        try {
            facade.withCredentialInventory {
                assertTrue(it.references(reference.vault, reference.generation))
                BundledSQLiteDriver().open(file.path).use { db ->
                    db.execSQL("PRAGMA busy_timeout=2000"); db.execSQL("BEGIN IMMEDIATE"); db.execSQL("ROLLBACK")
                }
                assertEquals(ProviderResult.Busy, facade.change(update))
                throw IOException("Synthetic inventory callback failure")
            }
        } catch (_: IOException) { failed = true }
        assertTrue(failed); assertTrue(facade.change(update) is ProviderResult.Durable)
        facade.withCredentialInventory { assertFalse(it.references(reference.vault, reference.generation)) }
    }

    @Test fun cancellationBeforeCallNeverEntersCallbackOrMutatesLane() = runBlocking {
        put(); val before = facade.status(); var called = false; var cancelled = false
        launch {
            cancel()
            try { facade.withCredentialInventory { called = true } } catch (_: CancellationException) { cancelled = true }
        }.join()
        assertTrue(cancelled); assertFalse(called); assertEquals(before, facade.status())
    }

    @Test fun admittedCancellationFinishesCallbackBeforeReleasingGuard() = runBlocking {
        put(); val update = command(ref = null)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); var finished = false
        val worker = launch {
            facade.withCredentialInventory {
                entered.complete(Unit); release.await()
                assertTrue(it.references(reference.vault, reference.generation)); finished = true
            }
        }
        try {
            entered.await(); worker.cancel()
            assertEquals(ProviderResult.Busy, facade.change(update)); assertFalse(finished)
        } finally { release.complete(Unit); worker.join() }
        assertTrue(finished); assertTrue(facade.change(update) is ProviderResult.Durable)
    }

    @Test fun recoveryAndClosedOwnerRefuseRatherThanInventEmptyInventory() = runBlocking {
        put(); val owner = DurableStore.open(context, name)
        val source = DatabaseGenerations.activeFile(context, name)
        val candidate = owner.inspectRecovery().candidates.single {
            it.physicalGeneration.toString() == source.parentFile!!.name.removePrefix("g-")
        }
        refusesInventory(); owner.recover(candidate, UUID.randomUUID())
        facade.withCredentialInventory {
            assertTrue(it.hasProvider(provider)); assertFalse(it.references(reference.vault, reference.generation))
        }
        facade.close(); refusesInventory()
    }

    @Test fun inventoryOwnsItsInputAndRedactsIdentityInDiagnostics() {
        val entries = mutableMapOf<UUID, ProviderCredentialReference?>(provider to reference)
        val observed = ProviderCredentialInventory(entries); entries.clear()
        assertTrue(observed.hasProvider(provider)); assertTrue(observed.references(reference.vault, reference.generation))
        assertEquals("ProviderCredentialInventory(redacted)", observed.toString())
    }
}
