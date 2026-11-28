/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Actual ordinary CAS, vault files/Keystore and lease lifecycle; all data is synthetic and scoped. */
class ProviderCredentialsTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture, ProviderCredentials) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try {
            success(f.vault.open()); success(f.owner.bindProviderStore(f.ordinary))
            action(f, ProviderCredentials(f.owner, f.ordinary)); passed = true
        } finally { f.finish(passed) }
    }

    private fun <T> ok(result: CredentialResult<T>): T {
        assertTrue("Expected success, got $result", result is CredentialResult.Success)
        return (result as CredentialResult.Success).value
    }
    private fun refused(reason: CredentialFailure, result: CredentialResult<*>) {
        assertTrue("Expected $reason, got $result", result is CredentialResult.Failure)
        assertEquals(reason, (result as CredentialResult.Failure).reason)
    }
    private suspend fun put(adapter: ProviderCredentials, config: ProviderConnection, text: String) {
        val bytes = text.toByteArray()
        try { ok(adapter.put(config, ok(adapter.observe(config.providerId)), bytes)) } finally { bytes.fill(0) }
    }
    private suspend fun read(adapter: ProviderCredentials, config: ProviderConnection): String =
        ok(adapter.use(ok(adapter.observe(config.providerId)), checkNotNull(config.credentialScope())) { it.toString(Charsets.UTF_8) })

    @Test fun initialWriteAndReopenUseActualAuthorityAndClearOwnedLeaseBytes() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true)
            val absent = ok(adapter.observe(config.providerId))
            assertFalse(absent.hasCredential)
            assertEquals(CredentialResult.Absent, adapter.use(absent, checkNotNull(config.credentialScope())) { fail("Absent use") })
            put(adapter, config, "scoped-canary")
            var retained: ByteArray? = null
            ok(adapter.use(ok(adapter.observe(config.providerId)), checkNotNull(config.credentialScope())) {
                retained = it; assertEquals("scoped-canary", it.toString(Charsets.UTF_8))
            })
            assertTrue(checkNotNull(retained).all { it == 0.toByte() })
            f.reopen()
            assertEquals("scoped-canary", read(ProviderCredentials(f.owner, f.ordinary), config))
        }
    }

    @Test fun staleSnapshotAndForeignProviderCannotOverwriteNewerLogin() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true)
            val stale = ok(adapter.observe(config.providerId))
            put(adapter, config, "newer")
            refused(CredentialFailure.Conflict, adapter.put(config, stale, "late".toByteArray()))
            refused(CredentialFailure.Conflict, adapter.forget(stale))
            val foreign = f.configuration(enabled = true)
            refused(CredentialFailure.Conflict, adapter.put(foreign,
                ok(adapter.observe(config.providerId)), "foreign".toByteArray()))
            assertNull(f.ordinary.read(foreign.providerId).record)
            assertTrue("Wrong provider must not admit even a pending secret operation",
                success(f.owner.pendingProvider(config.providerId, f.ordinary)).pending.isEmpty())
            assertEquals("newer", read(adapter, config))
        }
    }

    @Test fun replacementForgetAndReentryPreserveNeighborAndSecretRevisionHistory() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true); val neighbor = f.configuration(enabled = true)
            put(adapter, config, "old"); put(adapter, neighbor, "neighbor")
            val old = ok(adapter.observe(config.providerId))
            put(adapter, config, "replacement")
            refused(CredentialFailure.Revoked, adapter.use(old, checkNotNull(config.credentialScope())) { fail("Old lease") })
            ok(adapter.forget(ok(adapter.observe(config.providerId))))
            assertFalse(ok(adapter.observe(config.providerId)).hasCredential)
            put(adapter, config, "reentered")
            assertEquals("reentered", read(adapter, config)); assertEquals("neighbor", read(adapter, neighbor))
        }
    }

    @Test fun lateSignOutCannotClearAProviderRowEditedAfterItsObservation() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true); put(adapter, config, "retained")
            val stale = ok(adapter.observe(config.providerId))
            val reference = checkNotNull(stale.observed.read.record?.reference)
            val edited = f.configuration(config.providerId, name = "New user choice", enabled = true)
            assertTrue(f.put(edited, reference, stale.revision) is com.goldenageretro.persistence.ProviderResult.Durable)
            refused(CredentialFailure.Conflict, adapter.forget(stale))
            assertEquals(reference, f.ordinary.read(config.providerId).record?.reference)
            assertEquals("New user choice", f.ordinary.read(config.providerId).record?.configuration?.name)
            assertEquals("retained", read(adapter, edited))
        }
    }

    @Test fun absentSignOutRecordsDurableHistoryAndAllowsDeliberateReentry() = runBlocking {
        fixture { f, adapter ->
            val disabled = f.configuration()
            val before = ok(adapter.observe(disabled.providerId))
            assertEquals(0L, before.revision)
            ok(adapter.forget(before, disabled))
            val after = ok(adapter.observe(disabled.providerId))
            assertTrue("Explicit sign-out must survive retained legacy bytes", after.revision > 0)
            assertFalse(after.hasCredential)
            assertFalse(checkNotNull(f.ordinary.read(disabled.providerId).record).configuration.enabled)
            f.reopen()
            val reopened = ProviderCredentials(f.owner, f.ordinary)
            assertEquals(after.revision, ok(reopened.observe(disabled.providerId)).revision)
            val enabled = f.configuration(disabled.providerId, enabled = true)
            put(reopened, enabled, "deliberate-reentry")
            assertEquals("deliberate-reentry", read(reopened, enabled))
        }
    }

    @Test fun absentSignOutRejectsInvalidOrStaleInputAndPreservesExistingConfiguration() = runBlocking {
        fixture { f, adapter ->
            val disabled = f.configuration()
            val before = ok(adapter.observe(disabled.providerId))
            refused(CredentialFailure.Invalid, adapter.forget(before, f.configuration()))
            refused(CredentialFailure.Invalid, adapter.forget(before,
                f.configuration(disabled.providerId, enabled = true)))
            assertNull(f.ordinary.read(disabled.providerId).record)
            val retained = f.configuration(disabled.providerId, name = "Retained user choice", enabled = true)
            assertTrue(f.put(retained, null) is com.goldenageretro.persistence.ProviderResult.Durable)
            refused(CredentialFailure.Conflict, adapter.forget(before, disabled))
            val current = ok(adapter.observe(disabled.providerId))
            ok(adapter.forget(current, disabled))
            val actual = checkNotNull(f.ordinary.read(disabled.providerId).record)
            assertEquals(current.revision, actual.revision)
            assertEquals("Retained user choice", actual.configuration.name)
            assertTrue(actual.configuration.enabled)
        }
    }

    @Test fun explicitAbsentSignOutCleansOnlyItsUnreferencedPendingIntent() = runBlocking {
        fixture { f, adapter ->
            val neighbor = f.configuration(enabled = true)
            put(adapter, neighbor, "neighbor")
            for (boundary in listOf(VaultJournalStep.OperationReserved, VaultJournalStep.StageCommitted)) {
                val enabled = f.configuration(enabled = true)
                VaultJournalProbe.callback = { step, _ -> if (step == boundary) throw IOException("synthetic cut") }
                try {
                    assertTrue(adapter.put(enabled, ok(adapter.observe(enabled.providerId)),
                        "interrupted".toByteArray()) is CredentialResult.Failure)
                } finally { VaultJournalProbe.callback = null }
                val before = ok(adapter.observe(enabled.providerId))
                assertTrue(before.pending); assertEquals(0L, before.revision)
                val disabled = f.configuration(enabled.providerId)
                ok(adapter.forget(before, disabled))
                val after = ok(adapter.observe(enabled.providerId))
                assertTrue(after.revision > 0); assertFalse(after.pending); assertFalse(after.hasCredential)
                put(adapter, enabled, "fresh")
                assertEquals("fresh", read(adapter, enabled))
                assertEquals("neighbor", read(adapter, neighbor))
            }
        }
    }

    @Test fun staleAbsentSignOutCannotCleanPendingWorkAfterANewerOrdinaryEdit() = runBlocking {
        fixture { f, adapter ->
            val enabled = f.configuration(enabled = true)
            VaultJournalProbe.callback = { step, _ ->
                if (step == VaultJournalStep.StageCommitted) throw IOException("synthetic cut")
            }
            try {
                assertTrue(adapter.put(enabled, ok(adapter.observe(enabled.providerId)),
                    "pending".toByteArray()) is CredentialResult.Failure)
            } finally { VaultJournalProbe.callback = null }
            val stale = ok(adapter.observe(enabled.providerId))
            assertTrue(stale.pending)
            val newer = f.configuration(enabled.providerId, name = "Newer choice", enabled = true)
            assertTrue(f.put(newer, null) is com.goldenageretro.persistence.ProviderResult.Durable)
            refused(CredentialFailure.Conflict, adapter.forget(stale, f.configuration(enabled.providerId)))
            assertTrue("Stale sign-out must not clean even unreferenced pending work",
                success(f.owner.pendingProvider(enabled.providerId, f.ordinary)).pending.isNotEmpty())
            assertEquals("Newer choice", f.ordinary.read(enabled.providerId).record?.configuration?.name)
            ok(adapter.forget(ok(adapter.observe(enabled.providerId)), f.configuration(enabled.providerId)))
        }
    }

    @Test fun wrongScopeAndAnotherOrdinaryOwnerReleaseNoSecret() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true); put(adapter, config, "scope-only")
            val expected = ok(adapter.observe(config.providerId))
            refused(CredentialFailure.Conflict, adapter.use(expected, "foreign-origin".toByteArray()) { fail("Wrong scope") })
            f.withOtherStore { other ->
                refused(CredentialFailure.Conflict, ProviderCredentials(f.owner, other).use(expected,
                    checkNotNull(config.credentialScope())) { fail("Wrong owner") })
            }
        }
    }

    @Test fun exceptionsAndCancellationStillClearLeaseBuffer() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true); put(adapter, config, "short-lived")
            var retained: ByteArray? = null
            refused(CredentialFailure.OutcomeUnknown, adapter.use(ok(adapter.observe(config.providerId)),
                checkNotNull(config.credentialScope())) { retained = it; throw IOException("synthetic") })
            assertTrue(checkNotNull(retained).all { it == 0.toByte() })
            try {
                adapter.use(ok(adapter.observe(config.providerId)), checkNotNull(config.credentialScope())) {
                    retained = it; throw CancellationException("synthetic")
                }
                fail("Cancellation must propagate")
            } catch (_: CancellationException) { assertTrue(checkNotNull(retained).all { it == 0.toByte() }) }
            assertEquals("short-lived", read(adapter, config))
        }
    }

    @Test fun interruptedReservedAndStagedWritesStayPendingUntilDeliberateRetry() = runBlocking {
        fixture { f, adapter ->
            for (boundary in listOf(VaultJournalStep.OperationReserved, VaultJournalStep.StageCommitted)) {
                val config = f.configuration(enabled = true)
                VaultJournalProbe.callback = { step, _ -> if (step == boundary) throw IOException("synthetic cut") }
                try { assertTrue(adapter.put(config, ok(adapter.observe(config.providerId)), "interrupted".toByteArray()) is CredentialResult.Failure) }
                finally { VaultJournalProbe.callback = null }
                val pending = ok(adapter.observe(config.providerId)); assertTrue(pending.pending)
                refused(CredentialFailure.RecoveryRequired, adapter.use(pending, checkNotNull(config.credentialScope())) { fail("Pending absence") })
                ok(adapter.put(config, pending, "deliberate-retry".toByteArray()))
                assertFalse(ok(adapter.observe(config.providerId)).pending)
                assertEquals("deliberate-retry", read(adapter, config))
            }
        }
    }

    @Test fun referencedWriteAndDurableForgetResumeWithoutPayloadOrNewIntent() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.BeforeActivationCommit) throw IOException("activation cut") }
            try { assertTrue(adapter.put(config, ok(adapter.observe(config.providerId)), "committed-reference".toByteArray()) is CredentialResult.Failure) }
            finally { VaultJournalProbe.callback = null }
            assertEquals("committed-reference", read(adapter, config))
            val before = ok(adapter.observe(config.providerId))
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.ForgetFenced) throw IOException("forget cut") }
            try { assertTrue(adapter.forget(before) is CredentialResult.Failure) }
            finally { VaultJournalProbe.callback = null }
            val resumed = ok(adapter.observe(config.providerId))
            assertFalse(resumed.hasCredential); assertFalse(resumed.pending)
            assertEquals(CredentialResult.Absent, adapter.use(resumed, checkNotNull(config.credentialScope())) { fail("Forgotten") })
        }
    }

    @Test fun exactInterruptedMigrationRetryReusesItsGenerationAndRejectsChangedPayload() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true); val operation = java.util.UUID.randomUUID()
            val expected = ok(adapter.observe(config.providerId))
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.StageCommitted) throw IOException("migration cut") }
            try { assertTrue(adapter.put(config, expected, "stable-migration".toByteArray(), operation) is CredentialResult.Failure) }
            finally { VaultJournalProbe.callback = null }
            val pending = success(f.owner.pendingProvider(config.providerId, f.ordinary)).pending.single()
            refused(CredentialFailure.Conflict, adapter.put(config, expected, "different-payload".toByteArray(), operation))
            ok(adapter.put(config, expected, "stable-migration".toByteArray(), operation))
            assertEquals(pending.context.generation, f.ordinary.read(config.providerId).record?.reference?.generation)
            assertEquals("stable-migration", read(adapter, config))
        }
    }

    @Test fun lostKeyIsUnavailableRatherThanAbsenceAndReferenceSurvives() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true); put(adapter, config, "lost-key")
            val expected = ok(adapter.observe(config.providerId))
            val reference = checkNotNull(expected.observed.read.record?.reference)
            val key = f.vault.query { db ->
                db.prepare("SELECT keyId FROM secret_generations WHERE generation=?").use {
                    it.bindBlob(1, VaultSql.bytes(reference.generation)); check(it.step()); GenerationKey(VaultSql.id(it.getBlob(0)))
                }
            }
            assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(key) is VaultCryptoResult.Success)
            refused(CredentialFailure.ReauthenticationRequired, adapter.use(expected, checkNotNull(config.credentialScope())) { fail("Missing key") })
            assertTrue(ok(adapter.observe(config.providerId)).hasCredential)
            assertEquals(reference, f.ordinary.read(config.providerId).record?.reference)
        }
    }

    @Test fun automaticMigrationResumesOnlyItsExactIntentAndNeverOverwritesSignOutHistory() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true); val operation = java.util.UUID.randomUUID()
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.StageCommitted) throw IOException("migration cut") }
            try {
                assertTrue(adapter.migrate(config, ok(adapter.observe(config.providerId)),
                    "legacy".toByteArray(), operation) is CredentialResult.Failure)
            } finally { VaultJournalProbe.callback = null }
            val prior = success(f.owner.pendingProvider(config.providerId, f.ordinary)).pending.single()
            f.reopen()
            val reopened = ProviderCredentials(f.owner, f.ordinary)
            val pending = ok(reopened.observe(config.providerId))
            refused(CredentialFailure.RecoveryRequired, reopened.migrate(config, pending,
                "other legacy".toByteArray(), java.util.UUID.randomUUID()))
            val retained = success(f.owner.pendingProvider(config.providerId, f.ordinary)).pending.single()
            assertEquals(prior.operation, retained.operation); assertEquals(prior.context.generation, retained.context.generation)
            assertNull(f.ordinary.read(config.providerId).record)
            ok(reopened.migrate(config, pending, "legacy".toByteArray(), operation))
            assertEquals(prior.context.generation, f.ordinary.read(config.providerId).record?.reference?.generation)
            ok(reopened.forget(ok(reopened.observe(config.providerId))))
            val history = ok(reopened.observe(config.providerId))
            refused(CredentialFailure.Conflict, reopened.migrate(config, history,
                "legacy".toByteArray(), java.util.UUID.randomUUID()))
            assertEquals(history.revision, ok(reopened.observe(config.providerId)).revision)
            assertFalse(ok(reopened.observe(config.providerId)).hasCredential)
        }
    }

    @Test fun oldAbsenceSnapshotCannotBecomeAnonymousAfterAWriteOrPendingAdmission() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true)
            val absent = ok(adapter.observe(config.providerId))
            put(adapter, config, "current")
            refused(CredentialFailure.Conflict, adapter.use(absent, checkNotNull(config.credentialScope())) { fail("Stale absence") })
            val next = f.configuration(enabled = true)
            val before = ok(adapter.observe(next.providerId))
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.StageCommitted) throw IOException("pending cut") }
            try {
                assertTrue(adapter.put(next, before, "pending".toByteArray()) is CredentialResult.Failure)
            } finally { VaultJournalProbe.callback = null }
            refused(CredentialFailure.RecoveryRequired, adapter.use(before, checkNotNull(next.credentialScope())) { fail("Pending absence") })
        }
    }

    @Test fun reservedCleanupRefusesAnActualReferenceAndWrongProviderWithoutDeletingKey() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.GenerationKeyCreated) throw IOException("reserved cut") }
            try { assertTrue(adapter.put(config, ok(adapter.observe(config.providerId)), "reserved".toByteArray()) is CredentialResult.Failure) }
            finally { VaultJournalProbe.callback = null }
            val recovery = success(f.owner.pendingProvider(config.providerId, f.ordinary))
            val pending = recovery.pending.single()
            val key = f.vault.query { db ->
                db.prepare("SELECT keyId FROM secret_generations WHERE generation=?").use {
                    it.bindBlob(1, VaultSql.bytes(pending.context.generation)); check(it.step()); GenerationKey(VaultSql.id(it.getBlob(0)))
                }
            }
            val reference = com.goldenageretro.persistence.ProviderCredentialReference(recovery.vault,
                pending.context.generation, pending.context.revision)
            assertTrue(f.put(config, reference, operation = pending.operation) is com.goldenageretro.persistence.ProviderResult.Durable)
            assertTrue(f.owner.abandonProviderReservation(config.providerId, recovery.epoch, pending.operation, f.ordinary) is VaultJournalResult.Failure)
            assertTrue(f.owner.abandonProviderReservation(java.util.UUID.randomUUID(), recovery.epoch, pending.operation, f.ordinary) is VaultJournalResult.Failure)
            assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
            assertEquals(reference, f.ordinary.read(config.providerId).record?.reference)
        }
    }

    @Test fun callerMutationCannotChangeAdmittedPlaintextOrRequestedScope() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true); val input = "frozen-input".toByteArray()
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.GenerationKeyCreated) input.fill(0) }
            try { ok(adapter.put(config, ok(adapter.observe(config.providerId)), input)) }
            finally { VaultJournalProbe.callback = null; input.fill(0) }
            assertEquals("frozen-input", read(adapter, config))
            val scope = checkNotNull(config.credentialScope())
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.ProviderLeaseReady) scope.fill(0) }
            try {
                assertEquals("frozen-input", ok(adapter.use(ok(adapter.observe(config.providerId)), scope) { it.toString(Charsets.UTF_8) }))
            } finally { VaultJournalProbe.callback = null; scope.fill(0) }
        }
    }

    @Test fun repeatedConcurrentWritesReturnBusyWithoutQueuingPasswordCopies() = runBlocking {
        fixture { f, adapter ->
            val config = f.configuration(enabled = true); val expected = ok(adapter.observe(config.providerId))
            val entered = java.util.concurrent.CountDownLatch(1); val release = java.util.concurrent.CountDownLatch(1)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.OperationReserved) {
                entered.countDown(); check(release.await(15, java.util.concurrent.TimeUnit.SECONDS))
            } }
            try {
                val worker = async(kotlinx.coroutines.Dispatchers.IO) { adapter.put(config, expected, "first".toByteArray()) }
                try {
                    assertTrue(entered.await(15, java.util.concurrent.TimeUnit.SECONDS))
                    repeat(100) { refused(CredentialFailure.Busy, adapter.put(config, expected, byteArrayOf(1, 2))) }
                    refused(CredentialFailure.Busy, adapter.observe(config.providerId))
                } finally { release.countDown() }
                ok(worker.await())
            } finally { release.countDown(); VaultJournalProbe.callback = null }
            assertEquals("first", read(adapter, config))
        }
    }

    private fun hex(id: java.util.UUID): String = VaultSql.bytes(id).joinToString("") { "%02x".format(it) }
    private fun rows(f: ProviderActivationFixture): List<Long> =
        listOf("secret_operations", "secret_generations", "secret_bindings").map { f.vault.count(it) }

    /**
     * Baseline 98 lines 25/69 (IMP-17.01 R3): more than one pending intent, one recorded under another
     * epoch, or one whose binding is not a provider credential is never guessed at. Observation,
     * a deliberate retry and sign-out all refuse with RecoveryRequired, and nothing is deleted.
     */
    @Test fun multipleForeignEpochAndMalformedPendingIntentRefuseWithoutDeletingAnything() = runBlocking {
        for (shape in listOf("multiple", "foreign-epoch", "malformed")) fixture { f, first ->
            val config = f.configuration(enabled = true)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.StageCommitted) throw IOException("pending cut") }
            try { assertTrue(first.put(config, ok(first.observe(config.providerId)), "pending".toByteArray()) is CredentialResult.Failure) }
            finally { VaultJournalProbe.callback = null }
            val expected = ok(first.observe(config.providerId)); assertTrue(expected.pending)
            val pending = success(f.owner.pendingProvider(config.providerId, f.ordinary)).pending.single()
            val (key, record) = f.vault.query { db ->
                db.prepare("SELECT keyId,recordId FROM secret_generations WHERE generation=?").use {
                    it.bindBlob(1, VaultSql.bytes(pending.context.generation)); check(it.step())
                    GenerationKey(VaultSql.id(it.getBlob(0))) to java.io.File(f.vault.directory,
                        "records/${VaultSql.id(it.getBlob(1))}.record/envelope.bin")
                }
            }
            val statements = when (shape) {
                // A second complete, individually valid intent for the same provider.
                "multiple" -> {
                    val generation = java.util.UUID.randomUUID(); val operation = java.util.UUID.randomUUID()
                    listOf("INSERT INTO secret_generations(generation,binding,secretRevision,keyId,recordId,envelopeVersion," +
                        "state,originEpoch,originOperation,encodedBytes,lastError) SELECT X'${hex(generation)}',binding," +
                        "secretRevision,X'${hex(java.util.UUID.randomUUID())}',X'${hex(java.util.UUID.randomUUID())}'," +
                        "envelopeVersion,1,originEpoch,X'${hex(operation)}',encodedBytes,NULL FROM secret_generations " +
                        "WHERE generation=X'${hex(pending.context.generation)}'",
                        "INSERT INTO secret_operations(epoch,operation,ordinal,kind,binding,expectedBindingRevision," +
                        "expectedSecretRevision,requestMac,generation,phase,ordinaryReferenceReceipt,terminalResult,encodedBytes) " +
                        "SELECT epoch,X'${hex(operation)}',ordinal+1000,kind,binding,expectedBindingRevision," +
                        "expectedSecretRevision,requestMac,X'${hex(generation)}',1,NULL,NULL,encodedBytes FROM secret_operations " +
                        "WHERE operation=X'${hex(pending.operation)}'")
                }
                "foreign-epoch" -> listOf("UPDATE secret_operations SET epoch=X'${hex(java.util.UUID.randomUUID())}' " +
                    "WHERE operation=X'${hex(pending.operation)}'")
                // Individually valid rows whose binding is not a provider credential at all.
                else -> listOf("UPDATE secret_bindings SET purpose=${SecretPurpose.RememberedPeer.wire} " +
                    "WHERE binding=X'${hex(config.providerId)}'")
            }
            f.vault.closeOwner(); statements.forEach { f.vault.execute(it) }; success(f.vault.open())
            val adapter = ProviderCredentials(f.owner, f.ordinary)
            val before = rows(f)
            val result = f.owner.pendingProvider(config.providerId, f.ordinary)
            assertTrue("$shape must not be admitted as pending work: $result", result is VaultJournalResult.Failure)
            assertEquals(VaultJournalFailure.RecoveryRequired, (result as VaultJournalResult.Failure).reason)
            refused(CredentialFailure.RecoveryRequired, adapter.observe(config.providerId))
            refused(CredentialFailure.RecoveryRequired, adapter.put(config, expected, "retry".toByteArray()))
            refused(CredentialFailure.RecoveryRequired, adapter.forget(expected, f.configuration(config.providerId)))
            assertEquals("$shape deleted journal rows", before, rows(f))
            assertTrue("$shape deleted the key", KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
            assertTrue("$shape deleted the record", record.isFile)
            assertNull("$shape wrote ordinary state", f.ordinary.read(config.providerId).record)
        }
    }

    /**
     * IMP-17.01 R1, equality-key loss: the explicit recovery entry resolves pending work through its
     * after-loss protocols and restores admission, so a write succeeds again and the active login is kept.
     * The no-recovery case above, where opening alone still refuses the write, is unchanged.
     */
    @Test fun explicitRecoveryAfterEqualityKeyLossRestoresAdmissionSoPutSucceeds() = runBlocking {
        val f = VaultJournalFixture(); var passed = false
        val context = object : android.content.ContextWrapper(f.context) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getDatabasePath(name: String): java.io.File {
                if (name == "goldenage-retro.db") return java.io.File(f.sandbox, name)
                val candidate = java.io.File(name).canonicalFile
                require(java.io.File(name).isAbsolute && candidate.toPath().startsWith(f.sandbox.canonicalFile.toPath()))
                require(candidate.name in setOf("database.db", "journal.db"))
                return candidate
            }
        }
        fun synthetic() = checkNotNull(ProviderConnection.create(java.util.UUID.randomUUID(), "Synthetic", true,
            "https://example.com", com.goldenageretro.persistence.ProviderNetworkScope.PublicInternet,
            com.goldenageretro.persistence.ProviderAuthentication.Basic))
        try {
            success(f.open())
            val adapter = ok(ProviderCredentials.open(context))
            val active = synthetic(); val interrupted = synthetic()
            put(adapter, active, "active-AES")
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.StageCommitted) throw IOException("pending cut") }
            try { assertTrue(adapter.put(interrupted, ok(adapter.observe(interrupted.providerId)), "lost".toByteArray()) is CredentialResult.Failure) }
            finally { VaultJournalProbe.callback = null }
            assertTrue(KeystoreRequestMac(f.context).deleteRetired(f.epochKey()) is VaultCryptoResult.Success)
            f.closeOwner()
            val opened = ok(ProviderCredentials.open(context))
            refused(CredentialFailure.EpochKeyUnavailable, opened.put(active, ok(opened.observe(active.providerId)), "new".toByteArray()))

            val recovered = ok(ProviderCredentials.recover(context))
            success(f.open(recovery = true)) // Bind fixture cleanup to the cached owner and its new epoch key.
            assertEquals("the active login survives recovery", "active-AES", read(recovered, active))
            put(recovered, active, "after-recovery")
            assertEquals("after-recovery", read(recovered, active))
            assertFalse("the interrupted write was resolved, never replayed", ok(recovered.observe(interrupted.providerId)).pending)
            put(recovered, interrupted, "re-entered")
            assertEquals("re-entered", read(recovered, interrupted))
            passed = true
        } finally {
            com.goldenageretro.persistence.ProviderStore.open(context, "goldenage-retro.db").close()
            if (passed) f.close() else f.owner?.let { success(it.close()) }
        }
    }

    @Test fun publicFactoryUsesSharedOrdinaryDatabaseAndRetainsActiveUseAfterEqualityKeyLoss() = runBlocking {
        val f = VaultJournalFixture(); var passed = false
        val context = object : android.content.ContextWrapper(f.context) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getDatabasePath(name: String): java.io.File {
                if (name == "goldenage-retro.db") return java.io.File(f.sandbox, name)
                val candidate = java.io.File(name).canonicalFile
                require(java.io.File(name).isAbsolute && candidate.toPath().startsWith(f.sandbox.canonicalFile.toPath()))
                require(candidate.name in setOf("database.db", "journal.db"))
                return candidate
            }
        }
        try {
            success(f.open())
            val adapter = ok(ProviderCredentials.open(context))
            val config = checkNotNull(ProviderConnection.create(java.util.UUID.randomUUID(), "Synthetic", true,
                "https://example.com", com.goldenageretro.persistence.ProviderNetworkScope.PublicInternet,
                com.goldenageretro.persistence.ProviderAuthentication.Basic))
            put(adapter, config, "active-AES")
            // The logical store publishes a generation database; its legacy fixed-name file
            // need not exist. Read through the same public owner instead of guessing its layout.
            assertNotNull(com.goldenageretro.persistence.ProviderStore.open(context, "goldenage-retro.db")
                .read(config.providerId).record?.reference)
            assertTrue(KeystoreRequestMac(f.context).deleteRetired(f.epochKey()) is VaultCryptoResult.Success)
            f.closeOwner()
            val recovered = ok(ProviderCredentials.open(context))
            success(f.open(recovery = true)) // Bind fixture cleanup to the cached recovered owner.
            assertEquals("active-AES", read(recovered, config))
            refused(CredentialFailure.EpochKeyUnavailable, recovered.put(config, ok(recovered.observe(config.providerId)), "new".toByteArray()))
            passed = true
        } finally {
            com.goldenageretro.persistence.ProviderStore.open(context, "goldenage-retro.db").close()
            if (passed) f.close() else f.owner?.let { success(it.close()) }
        }
    }
}
