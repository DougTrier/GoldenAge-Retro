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

/** Exact maintenance clearing on the actual ordinary owner; no mock source of credential authority. */
class ProviderReferenceClearTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var facade: ProviderStore
    private val provider = UUID.randomUUID()
    private val reference = ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1)
    private val clients = mutableListOf<Job>()

    @get:Rule val preserveFailures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
    }
    @Before fun setup() {
        name = "persistence-test-provider-${UUID.randomUUID()}.db"; facade = ProviderStore.open(context, name)
    }
    @After fun close() = runBlocking {
        TransactionProbe.onStep = { _, _ -> }; clients.forEach { it.cancel() }; facade.close()
    }
    private fun config(id: UUID = provider, label: String = "Synthetic", enabled: Boolean = true) =
        checkNotNull(ProviderConnection.create(id, label, enabled, "https://example.com", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Bearer))
    private suspend fun put(configuration: ProviderConnection = config(), ref: ProviderCredentialReference? = reference): ProviderCommand {
        val actual = facade.read(configuration.providerId)
        val command = ProviderCommand(actual.status.generation, actual.status.epoch, UUID.randomUUID(), actual.record?.revision ?: 0,
            ProviderMutation.Put(configuration, ref))
        assertTrue(facade.change(command) is ProviderResult.Durable); return command
    }
    private suspend fun reopen() { facade.close(); facade = ProviderStore.open(context, name) }
    private suspend fun mutate(sql: String) {
        val file = DatabaseGenerations.activeFile(context, name); facade.close()
        BundledSQLiteDriver().open(file.path).use { it.execSQL(sql) }; facade = ProviderStore.open(context, name)
    }
    private fun client() = Job().also(clients::add)
    private suspend fun receipts(): Long {
        val file = DatabaseGenerations.activeFile(context, name)
        return BundledSQLiteDriver().open(file.path).use { db -> db.prepare("SELECT COUNT(*) FROM provider_receipt").use {
            check(it.step()); it.getLong(0)
        } }
    }

    @Test fun exactClearPreservesLaterConfigurationNeighborsAndHistoricalReceipts() = runBlocking {
        val first = put(); val later = config(label = "Later label", enabled = false); put(later)
        val neighbor = config(UUID.randomUUID(), "Neighbor"); put(neighbor)
        val before = facade.read(provider); val neighborBefore = checkNotNull(facade.read(neighbor.providerId).record)
        val count = receipts()
        assertEquals(ProviderReferenceClear.Cleared, facade.clearCredentialReference(provider, reference))
        reopen(); val after = facade.read(provider); val row = checkNotNull(after.record)
        assertArrayEquals(later.encode(), row.configuration.encode()); assertNull(row.reference); assertNull(row.proof)
        assertEquals(before.status.revision + 1, row.revision); assertEquals(row.revision, after.status.revision)
        assertEquals(count, receipts()); assertEquals(neighborBefore.revision, checkNotNull(facade.read(neighbor.providerId).record).revision)
        assertEquals(reference, checkNotNull(facade.read(neighbor.providerId).record).reference)
        assertTrue(facade.change(first) is ProviderResult.Durable); assertNull(checkNotNull(facade.read(provider).record).reference)
        assertEquals(ProviderReferenceClear.NotCurrent, facade.clearCredentialReference(provider, reference))
        assertEquals(row.revision, facade.read(provider).status.revision)
        facade.withCredentialReferences(reference) { assertTrue(it) } // Aliased other row still prevents vault cleanup.
    }

    @Test fun absentAndEveryMismatchedIdentityAreNoOpsWithoutCancellingAuthority() = runBlocking {
        assertEquals(ProviderReferenceClear.NotCurrent, facade.clearCredentialReference(provider, reference))
        put(); val before = facade.read(provider); val job = client()
        val watch = facade.withWatchedCurrent(provider, job) { _, token -> token }
        for (mismatch in listOf(reference.copy(vault = UUID.randomUUID()), reference.copy(generation = UUID.randomUUID()),
            reference.copy(secretRevision = 2))) assertEquals(ProviderReferenceClear.NotCurrent, facade.clearCredentialReference(provider, mismatch))
        assertEquals(ProviderReferenceClear.NotCurrent, facade.clearCredentialReference(UUID.randomUUID(), reference))
        assertTrue(job.isActive); assertTrue(watch.isCurrent); watch.close()
        assertEquals(before.status.revision, facade.status().revision); assertEquals(reference, checkNotNull(facade.read(provider).record).reference)
        put(ref = null); val cleared = facade.status().revision
        assertEquals(ProviderReferenceClear.NotCurrent, facade.clearCredentialReference(provider, reference)); assertEquals(cleared, facade.status().revision)
    }

    @Test fun exactCleanupRetryPreservesNewerCredentialAndConfiguration() = runBlocking {
        put(); assertEquals(ProviderReferenceClear.Cleared, facade.clearCredentialReference(provider, reference))
        val next = reference.copy(generation = UUID.randomUUID(), secretRevision = 2); val later = config(label = "Newer configuration")
        put(later, next); val before = facade.read(provider)
        assertEquals(ProviderReferenceClear.NotCurrent, facade.clearCredentialReference(provider, reference)); reopen()
        val row = checkNotNull(facade.read(provider).record)
        assertEquals(next, row.reference); assertEquals(checkNotNull(before.record).revision, row.revision)
        assertArrayEquals(later.encode(), row.configuration.encode())
    }

    @Test fun restoredExactRevokedHandleCanBeClearedAgainWithoutChangingConfiguration() = runBlocking {
        put(); facade.clearCredentialReference(provider, reference); put(config(label = "Retained restored configuration"))
        val before = checkNotNull(facade.read(provider).record)
        assertEquals(ProviderReferenceClear.Cleared, facade.clearCredentialReference(provider, reference))
        assertArrayEquals(before.configuration.encode(), checkNotNull(facade.read(provider).record).configuration.encode())
    }

    @Test fun onlyMatchingProviderWatchIsCancelled() = runBlocking {
        put(); val neighbor = config(UUID.randomUUID()); put(neighbor)
        val matching = client(); val other = client()
        val watched = facade.withWatchedCurrent(provider, matching) { _, token -> token }
        val unrelated = facade.withWatchedCurrent(neighbor.providerId, other) { _, token -> token }
        assertEquals(ProviderReferenceClear.Cleared, facade.clearCredentialReference(provider, reference))
        assertTrue(matching.isCancelled); assertFalse(watched.isCurrent); assertTrue(other.isActive); assertTrue(unrelated.isCurrent)
        watched.close(); unrelated.close()
    }

    @Test fun transactionCutsRollbackOrRetainCommitAndExactRetryConverges() = runBlocking {
        for (cut in listOf(TransactionStep.BeforeBegin, TransactionStep.AfterPreconditions, TransactionStep.AfterRecordWrite,
            TransactionStep.BeforeCommit, TransactionStep.AfterCommitBeforeReply)) {
            put(); val before = facade.read(provider); val receipts = receipts()
            TransactionProbe.onStep = { step, _ -> if (step == cut) throw IOException("Synthetic ordinary clear cut") }
            try { facade.clearCredentialReference(provider, reference); fail("Cut not reached") } catch (_: IOException) { }
            TransactionProbe.onStep = { _, _ -> }; reopen()
            val committed = cut == TransactionStep.AfterCommitBeforeReply; val row = checkNotNull(facade.read(provider).record)
            assertEquals(if (committed) null else reference, row.reference)
            assertEquals(before.status.revision + if (committed) 1 else 0, facade.status().revision)
            assertEquals(receipts, receipts())
            assertEquals(if (committed) ProviderReferenceClear.NotCurrent else ProviderReferenceClear.Cleared,
                facade.clearCredentialReference(provider, reference))
            assertArrayEquals(checkNotNull(before.record).configuration.encode(), checkNotNull(facade.read(provider).record).configuration.encode())
        }
    }

    @Test fun preAdmissionCancellationDoesNotClearAndAdmittedCancellationCannotSplitCommit() = runBlocking {
        put()
        val before = launch { cancel(); try { facade.clearCredentialReference(provider, reference); fail("Cancelled admission") } catch (_: CancellationException) { } }
        before.join(); assertEquals(reference, checkNotNull(facade.read(provider).record).reference)
        val admitted = launch(start = CoroutineStart.LAZY) { facade.clearCredentialReference(provider, reference) }
        TransactionProbe.onStep = { step, _ -> if (step == TransactionStep.AfterRecordWrite) admitted.cancel() }
        admitted.start(); admitted.join(); TransactionProbe.onStep = { _, _ -> }; reopen()
        assertTrue(admitted.isCancelled); assertNull(checkNotNull(facade.read(provider).record).reference)
        assertEquals(ProviderReferenceClear.NotCurrent, facade.clearCredentialReference(provider, reference))
    }

    @Test fun overflowRefusesBeforeInvalidationOrMutation() = runBlocking {
        put(); mutate("UPDATE provider_meta SET revision=9223372036854775807")
        val job = client(); val watch = facade.withWatchedCurrent(provider, job) { _, token -> token }
        assertEquals(ProviderReferenceClear.Capacity, facade.clearCredentialReference(provider, reference))
        assertTrue(job.isActive); assertTrue(watch.isCurrent); watch.close()
        assertEquals(reference, checkNotNull(facade.read(provider).record).reference)
    }

    @Test fun malformedCurrentRowAndClosedOwnerNeverReportAbsence() = runBlocking {
        put(); mutate("UPDATE provider_connection SET configuration=X'00'")
        try { facade.clearCredentialReference(provider, reference); fail("Malformed data accepted") } catch (_: IllegalStateException) { }
        facade.close()
        try { facade.clearCredentialReference(provider, reference); fail("Closed owner accepted") } catch (_: IllegalStateException) { }
    }
}
