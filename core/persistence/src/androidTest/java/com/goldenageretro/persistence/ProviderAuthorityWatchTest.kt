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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** Actual store invalidation, with synthetic jobs; observations never grant secret authority. */
class ProviderAuthorityWatchTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var facade: ProviderStore
    private val provider = UUID.randomUUID()
    private val reference = ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1)
    private val jobs = mutableListOf<CompletableJob>()

    @get:Rule val preserveFailures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
    }
    @Before fun setup() {
        name = "persistence-test-provider-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); facade = ProviderStore.open(context, name)
    }
    @After fun close() = runBlocking {
        TransactionProbe.onStep = { _, _ -> }; jobs.forEach { it.cancel() }; store.close()
    }

    private fun client(): CompletableJob = Job().also(jobs::add)
    private fun config(id: UUID = provider, name: String = "Synthetic", enabled: Boolean = true,
        origin: String = "https://example.com") = checkNotNull(ProviderConnection.create(id, name, enabled, origin,
        ProviderNetworkScope.PublicInternet, ProviderAuthentication.Bearer))
    private suspend fun command(config: ProviderConnection = config(), ref: ProviderCredentialReference? = reference,
        expected: Long = 0): ProviderCommand {
        val status = facade.status()
        return ProviderCommand(status.generation, status.epoch, UUID.randomUUID(), expected, ProviderMutation.Put(config, ref))
    }
    private suspend fun seed(ref: ProviderCredentialReference? = reference): ProviderCommand {
        val first = command(ref = ref); assertTrue(facade.change(first) is ProviderResult.Durable); return first
    }
    private suspend fun watch(job: Job = client(), id: UUID = provider): ProviderAuthorityWatch =
        facade.withWatchedCurrent(id, job) { _, token -> token }
    private suspend fun capacity() = List(8) { watch() }.forEach { it.close() }

    @Test fun coherentRegistrationRetainsAdmissionWithoutHoldingSqlTransaction() = runBlocking {
        seed(); val row = checkNotNull(facade.read(provider).record); val edit = command(expected = row.revision, ref = null)
        val job = client()
        val token = facade.withWatchedCurrent(provider, job) { actual, observed ->
            assertEquals(row.reference, checkNotNull(actual.record).reference); assertTrue(observed.isCurrent)
            BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use {
                // Bound unrelated Room invalidation contention; a held callback transaction still fails.
                it.execSQL("PRAGMA busy_timeout=2000"); it.execSQL("BEGIN IMMEDIATE"); it.execSQL("ROLLBACK")
            }
            assertEquals(ProviderResult.Busy, facade.change(edit)); observed
        }
        token.close(); assertFalse(token.isCurrent); assertTrue(job.isActive)
        assertEquals(reference, checkNotNull(facade.read(provider).record).reference)
    }

    @Test fun ninthObservationRefusesBeforeCallbackAndExplicitCloseReleasesCapacity() = runBlocking {
        seed(); val watches = List(8) { watch() }; var called = false; var rejected = false
        try { facade.withWatchedCurrent(provider, client()) { _, _ -> called = true } }
        catch (_: ProviderWatchLimitReached) { rejected = true }
        assertTrue(rejected); assertFalse(called)
        watches.first().close(); watch().close(); watches.forEach { it.close() }; capacity()
    }

    @Test fun alreadyCancelledClientNeverAcquiresRegistration() = runBlocking {
        seed(); val job = client(); job.cancel(); var called = false
        try { facade.withWatchedCurrent(provider, job) { _, _ -> called = true }; fail("Cancelled client admitted") }
        catch (_: CancellationException) { }
        assertFalse(called); capacity()
    }

    @Test fun callbackFailureClosesRegistrationWithoutCancellingClient() = runBlocking {
        seed()
        repeat(12) {
            val job = client(); var saved: ProviderAuthorityWatch? = null
            try { facade.withWatchedCurrent(provider, job) { _, token -> saved = token; throw IOException("Synthetic failure") } }
            catch (_: IOException) { }
            assertFalse(checkNotNull(saved).isCurrent); assertTrue(job.isActive)
        }
        capacity()
    }

    @Test fun clientCompletionAutomaticallyReleasesRegistration() = runBlocking {
        seed()
        repeat(12) { val job = client(); val token = watch(job); job.complete(); assertFalse(token.isCurrent) }
        capacity()
    }

    @Test fun referenceChangeCancelsOnlyItsProviderClientBeforeWrite() = runBlocking {
        seed(); val other = config(UUID.randomUUID()); assertTrue(facade.change(command(other)) is ProviderResult.Durable)
        val target = client(); val token = watch(target); val neighbor = client(); val otherToken = watch(neighbor, other.providerId)
        val clear = command(ref = null, expected = checkNotNull(facade.read(provider).record).revision)
        var sawFence = false
        TransactionProbe.onStep = { step, _ -> if (step == TransactionStep.AfterPreconditions) {
            assertFalse(token.isCurrent); assertTrue(target.isCancelled); sawFence = true
        } }
        assertTrue(facade.change(clear) is ProviderResult.Durable); assertTrue(sawFence)
        assertTrue(otherToken.isCurrent); assertTrue(neighbor.isActive)
    }

    @Test fun enabledScopeAndRemovalChangesInvalidateActualObservations() = runBlocking {
        seed(ref = null)
        for (kind in 0..2) {
            val job = client(); val token = watch(job); val row = checkNotNull(facade.read(provider).record)
            val next = when (kind) {
                0 -> command(config(enabled = false), null, row.revision)
                1 -> command(config(enabled = false, origin = "https://example.org"), null, row.revision)
                else -> { val status = facade.status(); ProviderCommand(status.generation, status.epoch, UUID.randomUUID(), row.revision, ProviderMutation.Remove(provider)) }
            }
            assertTrue(facade.change(next) is ProviderResult.Durable); assertFalse(token.isCurrent); assertTrue(job.isCancelled)
        }
    }

    @Test fun labelsHistoricalRepliesRefusedCommandsAndOtherProviderEpochChangesPreserveWatch() = runBlocking {
        val first = seed(); val job = client(); val token = watch(job)
        val row = checkNotNull(facade.read(provider).record)
        assertTrue(facade.change(command(config(name = "Later label"), expected = row.revision)) is ProviderResult.Durable)
        assertTrue(facade.change(first) is ProviderResult.Durable)
        assertTrue(facade.change(command(ref = null)) is ProviderResult.Conflict)
        val current = checkNotNull(facade.read(provider).record)
        assertEquals(ProviderResult.Invalid, facade.change(command(ref = reference.copy(secretRevision = 2), expected = current.revision)))
        val other = config(UUID.randomUUID()); assertTrue(facade.change(command(other, null)) is ProviderResult.Durable)
        val another = checkNotNull(facade.read(other.providerId).record); val status = facade.status()
        assertTrue(facade.change(ProviderCommand(status.generation, status.epoch, UUID.randomUUID(), another.revision,
            ProviderMutation.Remove(other.providerId))) is ProviderResult.Durable)
        assertTrue(token.isCurrent); assertTrue(job.isActive)
    }

    @Test fun uncertainWriteNeverRestoresInvalidatedTokenEvenWhenTransactionRollsBack() = runBlocking {
        for (cut in listOf(TransactionStep.AfterPreconditions, TransactionStep.AfterCommitBeforeReply)) {
            val id = UUID.randomUUID(); val configuration = config(id)
            assertTrue(facade.change(command(configuration)) is ProviderResult.Durable)
            val row = checkNotNull(facade.read(id).record); val job = client(); val token = watch(job, id)
            val clear = command(configuration, null, row.revision)
            TransactionProbe.onStep = { step, _ -> if (step == cut) throw IOException("Synthetic uncertain write") }
            assertEquals(ProviderResult.OutcomeUnknown, facade.change(clear)); TransactionProbe.onStep = { _, _ -> }
            assertFalse(token.isCurrent); assertTrue(job.isCancelled)
            assertEquals(if (cut == TransactionStep.AfterPreconditions) reference else null, checkNotNull(facade.read(id).record).reference)
            assertTrue(facade.change(clear) is ProviderResult.Durable); assertFalse(token.isCurrent)
        }
    }

    @Test fun registrationAndConcurrentCancellationCannotLeakCapacity() = runBlocking {
        seed(); val job = client(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val worker = async(Dispatchers.IO) { facade.withWatchedCurrent(provider, job) { _, token ->
            entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); token
        } }
        try { assertTrue(entered.await(5, TimeUnit.SECONDS)); job.cancel() } finally { release.countDown() }
        assertFalse(worker.await().isCurrent); capacity()
    }

    @Test fun cancelledAcquisitionCallerClosesUndeliveredWatchWithoutCancellingDedicatedClient() = runBlocking {
        seed(); val job = client(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
        var captured: ProviderAuthorityWatch? = null
        val worker = launch(Dispatchers.IO) {
            facade.withWatchedCurrent(provider, job) { _, token ->
                captured = token; entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
            }
        }
        try { assertTrue(entered.await(5, TimeUnit.SECONDS)); worker.cancel() } finally { release.countDown(); worker.join() }
        assertFalse(checkNotNull(captured).isCurrent); assertTrue(job.isActive); capacity()
    }

    @Test fun invalidatedUnfinishedClientKeepsItsSlotUntilCleanupCompletes() = runBlocking {
        seed(); val ready = CompletableDeferred<Unit>(); val cleanup = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val job = launch { ready.complete(Unit); try { awaitCancellation() } finally {
            withContext(NonCancellable) { cleanup.complete(Unit); release.await() }
        } }
        ready.await(); val token = watch(job); val others = List(7) { watch() }
        val clear = command(ref = null, expected = checkNotNull(facade.read(provider).record).revision)
        try {
            assertTrue(facade.change(clear) is ProviderResult.Durable); cleanup.await(); assertFalse(token.isCurrent)
            // The other seven dedicated bare Jobs complete on cancellation, so refill their slots.
            val holding = List(7) { watch() }; var rejected = false
            try { watch() } catch (_: ProviderWatchLimitReached) { rejected = true }
            assertTrue(rejected); assertFalse(job.isCompleted); holding.forEach { it.close() }
        } finally { release.complete(Unit); job.join(); others.forEach { it.close() } }
        capacity()
    }

    @Test fun recoveryInspectionAndCancellationNeverReviveOldObservation() = runBlocking {
        seed(); val job = client(); val token = watch(job)
        store.inspectRecovery(); assertFalse(token.isCurrent); assertTrue(job.isCancelled)
        store.cancelRecoveryInspection(); assertFalse(token.isCurrent)
        assertEquals(reference, checkNotNull(facade.read(provider).record).reference); watch().close()
    }

    @Test fun closeInvalidatesOldOwnerAndReopenRequiresFreshObservation() = runBlocking {
        seed(); val job = client(); val token = watch(job)
        facade.close(); assertFalse(token.isCurrent); assertTrue(job.isCancelled)
        store = DurableStore.open(context, name); facade = ProviderStore.open(context, name)
        assertEquals(reference, checkNotNull(facade.read(provider).record).reference); watch().close()
    }

    @Test fun explicitCloseAndClientCompletionAreThreadSafeAndIdempotent() = runBlocking {
        seed()
        repeat(20) {
            val job = client(); val token = watch(job)
            val close = launch(Dispatchers.Default) { repeat(3) { token.close() } }
            val complete = launch(Dispatchers.Default) { job.complete() }
            close.join(); complete.join(); assertFalse(token.isCurrent)
        }
        capacity()
    }
}
