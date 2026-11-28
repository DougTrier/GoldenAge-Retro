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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** Real ordinary database transactions; synthetic handles grant no vault or network authority. */
class ProviderTransactionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val provider = UUID.randomUUID()
    private val reference = ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1)

    @get:Rule val preserveFailures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
    }
    @Before fun setup() { name = "persistence-test-provider-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun close() = runBlocking { TransactionProbe.onStep = { _, _ -> }; store.close() }

    private fun configuration(id: UUID = provider, label: String = "Synthetic", enabled: Boolean = false,
        origin: String = "https://example.com") = requireNotNull(ProviderConnection.create(id, label, enabled, origin,
        ProviderNetworkScope.PublicInternet, ProviderAuthentication.Bearer))

    private suspend fun put(expected: Long = 0, config: ProviderConnection = configuration(),
        handle: ProviderCredentialReference? = reference, operation: UUID = UUID.randomUUID()): ProviderCommand {
        val status = store.providerStatus()
        return ProviderCommand(status.generation, status.epoch, operation, expected, ProviderMutation.Put(config, handle))
    }

    private suspend fun remove(expected: Long, id: UUID = provider): ProviderCommand {
        val status = store.providerStatus()
        return ProviderCommand(status.generation, status.epoch, UUID.randomUUID(), expected, ProviderMutation.Remove(id))
    }
    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name) }
    private suspend fun mutate(sql: String) {
        val file = DatabaseGenerations.activeFile(context, name); store.close()
        BundledSQLiteDriver().open(file.path).use { it.execSQL(sql) }
        store = DurableStore.open(context, name)
    }
    private fun durable(result: ProviderResult): ProviderResult.Durable {
        assertTrue("Expected ordinary durable receipt: $result", result is ProviderResult.Durable)
        return result as ProviderResult.Durable
    }

    @Test fun configurationReferenceProofAndFalseIntentCommitUnderActualFullWriter() = runBlocking<Unit> {
        val initial = store.snapshot()
        val setting = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
        assertTrue(store.edit(setting) is EditResult.Durable)
        val neighbor = store.snapshot(); val command = put()
        var policy: WriterPolicy? = null
        TransactionProbe.onStep = { _, observed -> if (observed != null) policy = observed }
        val result = durable(store.changeProvider(command)); TransactionProbe.onStep = { _, _ -> }
        val actual = checkNotNull(policy)
        assertEquals(2L, actual.synchronous); assertEquals(1L, actual.foreignKeys); assertEquals("wal", actual.journal)
        reopen(); val row = requireNotNull(store.provider(provider).record)
        assertArrayEquals(configuration().encode(), row.configuration.encode()); assertFalse(row.configuration.enabled)
        assertEquals(reference, row.reference); assertEquals(result.revision, row.revision)
        assertEquals(ProviderReferenceProof(command.generation, command.operationId, result.revision, command.expectedRevision), row.proof)
        assertEquals(neighbor, store.snapshot())
    }

    @Test fun exactRetryRemainsObservationalAfterLaterConfigurationEdit() = runBlocking<Unit> {
        val first = put(); val firstResult = durable(store.changeProvider(first))
        val later = put(firstResult.revision, configuration(label = "Later", enabled = true))
        val laterResult = durable(store.changeProvider(later))
        assertEquals(firstResult, store.changeProvider(first))
        val row = requireNotNull(store.provider(provider).record)
        assertEquals("Later", row.configuration.name); assertTrue(row.configuration.enabled)
        assertEquals(laterResult.revision, row.revision); assertEquals(first.operationId, row.proof!!.operation)
        val changed = put(firstResult.revision, configuration(label = "Conflicting"), operation = first.operationId)
        assertEquals(ProviderResult.OperationIdReused, store.changeProvider(changed))
        val stale = put(firstResult.revision, configuration(label = "Stale"))
        assertEquals(ProviderResult.Conflict(laterResult.revision), store.changeProvider(stale))
    }

    @Test fun retainedHandleCannotSilentlyChangeCredentialScope() = runBlocking<Unit> {
        val first = durable(store.changeProvider(put()))
        assertEquals(ProviderResult.Invalid, store.changeProvider(put(first.revision, configuration(origin = "https://other.example"))))
        assertEquals("https://example.com", store.provider(provider).record!!.configuration.origin.canonical)
        val cleared = durable(store.changeProvider(put(first.revision, configuration(origin = "https://other.example"), null)))
        assertNull(store.provider(provider).record!!.reference); assertNull(store.provider(provider).record!!.proof)
        assertEquals(cleared.revision, store.provider(provider).record!!.revision)
    }

    @Test fun replacementWithinVaultMustUseANewAdvancingGeneration() = runBlocking<Unit> {
        val first = durable(store.changeProvider(put()))
        val backwards = ProviderCredentialReference(reference.vault, UUID.randomUUID(), 1)
        assertEquals(ProviderResult.Invalid, store.changeProvider(put(first.revision, handle = backwards)))
        val reusedGeneration = ProviderCredentialReference(reference.vault, reference.generation, 2)
        assertEquals(ProviderResult.Invalid, store.changeProvider(put(first.revision, handle = reusedGeneration)))
        val next = ProviderCredentialReference(reference.vault, UUID.randomUUID(), 2)
        val command = put(first.revision, handle = next); val result = durable(store.changeProvider(command))
        val row = store.provider(provider).record!!
        assertEquals(next, row.reference); assertEquals(command.operationId, row.proof!!.operation)
        assertEquals(result.revision, row.proof.revision)
    }

    @Test fun removalRequiresClearedReferenceAndFencesAbsentRowReplay() = runBlocking<Unit> {
        val staleAbsent = put(handle = null)
        val first = durable(store.changeProvider(put()))
        assertEquals(ProviderResult.ReferencePresent, store.changeProvider(remove(first.revision)))
        val clear = durable(store.changeProvider(put(first.revision, handle = null)))
        val deletion = remove(clear.revision); val deleted = durable(store.changeProvider(deletion))
        assertNull(store.provider(provider).record)
        assertEquals(ProviderResult.OutcomeExpired, store.changeProvider(staleAbsent))
        val recreated = durable(store.changeProvider(put(handle = null, config = configuration(label = "Recreated"))))
        assertEquals(deleted, store.changeProvider(deletion))
        assertEquals(recreated.revision, store.provider(provider).record!!.revision)
        assertEquals("Recreated", store.provider(provider).record!!.configuration.name)
    }

    @Test fun providerCapacityCanBeReclaimedWithoutTouchingOtherRows() = runBlocking<Unit> {
        val first = durable(store.changeProvider(put(handle = null)))
        repeat(127) { durable(store.changeProvider(put(config = configuration(UUID.randomUUID()), handle = null))) }
        assertEquals(ProviderResult.Capacity, store.changeProvider(put(config = configuration(UUID.randomUUID()), handle = null)))
        durable(store.changeProvider(remove(first.revision)))
        durable(store.changeProvider(put(config = configuration(UUID.randomUUID()), handle = null)))
    }

    @Test fun receiptPressureExpiresUnknownCommandButPreservesCurrentReferenceProof() = runBlocking<Unit> {
        val first = put(); val result = durable(store.changeProvider(first)); val proof = store.provider(provider).record!!.proof
        mutate("WITH RECURSIVE rows(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM rows WHERE n<9999) " +
            "INSERT INTO provider_receipt SELECT printf('00000000-0000-4000-8000-%012d',n),'${"a".repeat(64)}',1,1,124 FROM rows")
        mutate("UPDATE provider_meta SET receiptCount=10000,receiptBytes=1240000 WHERE id=1")
        assertEquals(result, store.changeProvider(first))
        val pending = put(result.revision, configuration(label = "Pending"))
        val epoch = store.providerStatus().epoch
        assertEquals(ProviderResult.OutcomeExpired, store.changeProvider(pending))
        assertEquals(epoch + 1, store.providerStatus().epoch)
        assertEquals(proof, store.provider(provider).record!!.proof)
        assertEquals(reference, store.provider(provider).record!!.reference)
        assertEquals("Synthetic", store.provider(provider).record!!.configuration.name)
        assertEquals(ProviderResult.OutcomeExpired, store.changeProvider(first))
        durable(store.changeProvider(put(result.revision, configuration(label = "Explicit new intent"))))
    }

    @Test fun revisionAndEpochExhaustionRefuseBeforeMutation() = runBlocking<Unit> {
        val first = durable(store.changeProvider(put(handle = null)))
        mutate("UPDATE provider_meta SET revision=${Long.MAX_VALUE} WHERE id=1")
        assertEquals(ProviderResult.Capacity, store.changeProvider(put(first.revision)))
        assertNull(store.provider(provider).record!!.reference)
        mutate("UPDATE provider_meta SET revision=1,epoch=${Long.MAX_VALUE},retiredThrough=${Long.MAX_VALUE - 1} WHERE id=1")
        assertEquals(ProviderResult.Capacity, store.changeProvider(remove(first.revision)))
        assertNotNull(store.provider(provider).record)
    }

    @Test fun eachCommitFaultRetainsAtomicRowsReceiptsAndExactRecovery() = runBlocking<Unit> {
        for (cut in listOf(TransactionStep.BeforeBegin, TransactionStep.AfterPreconditions, TransactionStep.AfterRecordWrite,
            TransactionStep.AfterReceiptWrite, TransactionStep.BeforeCommit, TransactionStep.AfterCommitBeforeReply)) {
            val id = UUID.randomUUID(); val command = put(config = configuration(id)); val before = store.providerStatus()
            TransactionProbe.onStep = { step, _ -> if (step == cut) throw IOException("synthetic provider cut") }
            assertEquals(ProviderResult.OutcomeUnknown, store.changeProvider(command)); TransactionProbe.onStep = { _, _ -> }
            reopen()
            val observed = store.provider(id)
            assertEquals(cut == TransactionStep.AfterCommitBeforeReply, observed.record != null)
            assertEquals(before.revision + if (observed.record == null) 0 else 1, observed.status.revision)
            val result = durable(store.changeProvider(command)); val proof = store.provider(id).record!!.proof
            assertEquals(result, store.changeProvider(command)); assertEquals(command.operationId, proof!!.operation)
        }
    }

    @Test fun malformedStoredConfigurationOrPartialReferenceIsNeverAnEmptyProvider() = runBlocking<Unit> {
        durable(store.changeProvider(put()))
        val fields = listOf("configuration=zeroblob(1025)", "configuration='not a blob'", "revision=1.5",
            "secretRevision=NULL", "secretRevision=1.5", "referenceOperation='1-1-1-1-1'", "referenceRevision=2")
        for (corruption in fields) {
            mutate("UPDATE provider_connection SET $corruption")
            var rejected = false
            try { store.provider(provider) } catch (_: Exception) { rejected = true }
            assertTrue(corruption, rejected)
            val config = configuration().encode().joinToString("") { "%02x".format(it.toInt() and 255) }
            val generation = store.snapshot().generation
            mutate("UPDATE provider_connection SET revision=1,configuration=X'$config',vaultId='${reference.vault}'," +
                "secretGeneration='${reference.generation}',secretRevision=1,referenceStoreGeneration='$generation'," +
                "referenceOperation='00000000-0000-4000-8000-000000000001',referenceRevision=1")
        }
    }

    @Test fun namespaceIdentitySurvivesRecoveryAndSharedFacadeReopen() = runBlocking<Unit> {
        val facade = ProviderStore.open(context, name); val authority = facade.authority
        assertTrue(authority.matches(Regex("[0-9a-f]{64}")))
        assertEquals(authority, ProviderStore.open(context, name).authority)
        durable(store.changeProvider(put()))
        val source = DatabaseGenerations.activeFile(context, name)
        val candidate = store.inspectRecovery().candidates.single { it.physicalGeneration.toString() == source.parentFile!!.name.removePrefix("g-") }
        store.recover(candidate, UUID.randomUUID()); assertEquals(authority, facade.authority)
        assertFalse(facade.withCredentialReferences(reference) { it })
        reopen(); assertEquals(authority, ProviderStore.open(context, name).authority)
    }

    @Test fun allReferenceRowsAreValidatedBeforeCleanupCanObserveAbsence() = runBlocking<Unit> {
        durable(store.changeProvider(put()))
        var facade = ProviderStore.open(context, name)
        assertTrue(facade.withCredentialReferences(reference) { it })
        assertTrue(facade.withCredentialReferences(reference.copy(secretRevision = 99)) { it })
        val other = ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1)
        assertFalse(facade.withCredentialReferences(other) { it })
        mutate("UPDATE provider_connection SET configuration=zeroblob(1025)")
        facade = ProviderStore.open(context, name)
        var called = false; var failed = false
        try { facade.withCredentialReferences(other) { called = true } } catch (_: Exception) { failed = true }
        assertTrue(failed); assertFalse(called)
    }

    @Test fun referenceGuardEndsSqlTransactionButRetainsWriterAdmissionAndReleasesAfterFailure() = runBlocking<Unit> {
        durable(store.changeProvider(put()))
        val row = checkNotNull(store.provider(provider).record); val command = put(row.revision, handle = null)
        val facade = ProviderStore.open(context, name); val active = DatabaseGenerations.activeFile(context, name)
        var failed = false
        try {
            facade.withCredentialReferences(reference) { present ->
                assertTrue(present)
                BundledSQLiteDriver().open(active.path).use { db ->
                    // Allow Room's asynchronous invalidation writer to finish. A transaction
                    // held across this callback still cannot release before this bounded wait fails.
                    db.execSQL("PRAGMA busy_timeout=2000"); db.execSQL("BEGIN IMMEDIATE"); db.execSQL("ROLLBACK")
                }
                assertEquals(ProviderResult.Busy, store.changeProvider(command))
                throw IOException("Synthetic callback failure")
            }
        } catch (_: IOException) { failed = true }
        assertTrue(failed); durable(store.changeProvider(command))
        assertFalse(facade.withCredentialReferences(reference) { it })
    }

    @Test fun multiReferenceObservationCopiesInputBeforeWaitingForAdmission() = runBlocking<Unit> {
        durable(store.changeProvider(put()))
        val facade = ProviderStore.open(context, name)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val blocker = launch { facade.withCurrent(provider) { entered.complete(Unit); release.await() } }
        entered.await()
        val references = mutableListOf(reference)
        val observer = async(start = CoroutineStart.UNDISPATCHED) { facade.withCredentialReferences(references) { it } }
        references.clear(); release.complete(Unit); blocker.join()
        assertTrue(observer.await())
    }

    @Test fun multiReferenceObservationRejectsOversizeBeforeCallbackAndChecksEveryCandidate() = runBlocking<Unit> {
        durable(store.changeProvider(put()))
        val facade = ProviderStore.open(context, name)
        for (count in listOf(0, 33)) {
            var called = false; var rejected = false
            try { facade.withCredentialReferences(List(count) { reference }) { called = true } }
            catch (_: IllegalArgumentException) { rejected = true }
            assertTrue(rejected); assertFalse(called)
        }
        val candidates = List(31) { ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1) } + reference
        assertTrue(facade.withCredentialReferences(candidates) { it })
        assertFalse(facade.withCredentialReferences(candidates.dropLast(1)) { it })
    }

    @Test fun explicitOrdinaryRecoveryPreservesConfigurationButNeverRestoresHandleAuthority() = runBlocking<Unit> {
        val first = put(); durable(store.changeProvider(first))
        val row = store.provider(provider).record!!; val before = store.providerStatus()
        val source = DatabaseGenerations.activeFile(context, name)
        val fingerprint = DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION)
        val chosen = store.inspectRecovery().candidates.single { it.physicalGeneration.toString() == source.parentFile!!.name.removePrefix("g-") }
        assertEquals(ProviderResult.RecoveryRequired, store.changeProvider(first))
        store.recover(chosen, UUID.randomUUID())
        val recovered = store.provider(provider)
        assertArrayEquals(row.configuration.encode(), recovered.record!!.configuration.encode())
        assertEquals(row.revision, recovered.record.revision)
        assertNull(recovered.record.reference); assertNull(recovered.record.proof)
        assertEquals(before.epoch + 1, recovered.status.epoch); assertNotEquals(before.generation, recovered.status.generation)
        assertEquals(ProviderResult.WrongGeneration, store.changeProvider(first))
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
    }

    @Test fun invalidNoneHandleAndWrongGenerationCannotMutateCurrentState() = runBlocking<Unit> {
        val anonymous = requireNotNull(ProviderConnection.create(provider, "Anonymous", true, "https://example.com",
            ProviderNetworkScope.PublicInternet, ProviderAuthentication.None))
        assertEquals(ProviderResult.Invalid, store.changeProvider(put(config = anonymous)))
        val good = put(config = anonymous, handle = null)
        assertEquals(ProviderResult.WrongGeneration, store.changeProvider(ProviderCommand(UUID.randomUUID(), good.epoch,
            good.operationId, 0, good.mutation)))
        assertNull(store.provider(provider).record); durable(store.changeProvider(good))
        store.close(); assertEquals(ProviderResult.Closed, store.changeProvider(good))
    }

    @Test fun cancellationBeforeAdmissionCreatesNeitherRowNorReceipt() = runBlocking<Unit> {
        val command = put(); var cancelled = false
        launch {
            cancel()
            try { store.changeProvider(command); fail("Cancelled request was admitted") }
            catch (_: CancellationException) { cancelled = true }
        }.join()
        assertTrue(cancelled); assertNull(store.provider(provider).record); assertEquals(0L, store.providerStatus().revision)
    }

    @Test fun admittedCancellationFinishesDurablyWhileCompetingCommandIsBusy() = runBlocking<Unit> {
        val command = put(); val competitor = put(config = configuration(UUID.randomUUID()))
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        TransactionProbe.onStep = { step, _ ->
            if (step == TransactionStep.BeforeCommit) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        }
        val worker = launch(Dispatchers.Default) { store.changeProvider(command) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(ProviderResult.Busy, store.changeProvider(competitor))
            worker.cancel()
        } finally { release.countDown(); worker.join(); TransactionProbe.onStep = { _, _ -> } }
        assertNotNull(store.provider(provider).record)
        assertNull(store.provider(competitor.mutation.providerId).record)
        val result = durable(store.changeProvider(command))
        assertEquals(result.revision, store.provider(provider).record!!.revision)
    }
}
