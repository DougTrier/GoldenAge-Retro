/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.system.Os
import com.goldenageretro.persistence.*
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Actual ordinary/vault/Keystore authority and owned plaintext; no network or personal fixtures. */
class ProviderLeaseTest {
    private val canary = "synthetic-secret-canary".toByteArray()

    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); withTimeout(30_000) { action(f) }; passed = true } finally { f.finish(passed) }
    }

    private suspend fun active(f: ProviderActivationFixture, config: ProviderConnection): ProviderCredentialReference =
        f.request(config).use { request ->
            val staged = f.commit(request, config); success(f.reconcile(request))
            ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
        }

    private suspend fun use(f: ProviderActivationFixture, config: ProviderConnection, ref: ProviderCredentialReference,
        action: suspend (ByteArray) -> Unit = { assertArrayEquals(canary, it) }): VaultJournalResult<Unit> =
        f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { actual, bytes ->
            assertEquals(config.providerId, actual.providerId); action(bytes)
        }

    @Test fun actualBytesAndConfigurationAreLentOutsideBothAdmissionsThenCleared() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            var observed: ByteArray? = null
            success(f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { actual, bytes ->
                assertArrayEquals(config.encode(), actual.encode()); assertArrayEquals(canary, bytes); observed = bytes
                success(f.owner.status())
                val row = checkNotNull(f.ordinary.read(config.providerId).record)
                assertTrue(f.put(f.configuration(config.providerId, "Later label", true), ref, row.revision) is ProviderResult.Durable)
                assertArrayEquals(canary, bytes)
            })
            assertTrue(checkNotNull(observed).all { it == 0.toByte() })
            f.reopen(); success(use(f, config, ref))
        }
    }

    @Test fun callbackFailurePropagatesUnchangedAndAlwaysClearsAndReleases() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            repeat(10) {
                val expected = IOException("Synthetic callback error"); var observed: ByteArray? = null
                try { use(f, config, ref) { observed = it; throw expected }; fail("Callback exception lost") }
                catch (actual: IOException) { assertSame(expected, actual) }
                assertTrue(checkNotNull(observed).all { it == 0.toByte() })
            }
            success(use(f, config, ref))
        }
    }

    @Test fun eightLeasesBoundCapacityAndNinthRefusesBeforeCallback() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            val release = CompletableDeferred<Unit>(); val jobs = mutableListOf<Job>(); val held = mutableListOf<ByteArray>()
            try {
                repeat(8) {
                    val ready = CompletableDeferred<Unit>()
                    jobs += launch { success(use(f, config, ref) { bytes -> held += bytes; ready.complete(Unit); release.await() }) }
                    ready.await()
                }
                var called = false
                failure(VaultJournalFailure.Busy, use(f, config, ref) { called = true }); assertFalse(called)
                held.forEach { assertArrayEquals(canary, it) }
            } finally { release.complete(Unit); jobs.joinAll() }
            held.forEach { assertTrue(it.all { b -> b == 0.toByte() }) }; success(use(f, config, ref))
        }
    }

    @Test fun callerCancellationClearsBytesWithoutChangingDurableAuthority() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            val before = checkNotNull(f.ordinary.read(config.providerId).record); val ready = CompletableDeferred<Unit>()
            var held: ByteArray? = null
            val worker = launch { use(f, config, ref) { held = it; ready.complete(Unit); awaitCancellation() } }
            ready.await(); worker.cancelAndJoin(); assertTrue(checkNotNull(held).all { it == 0.toByte() })
            val after = checkNotNull(f.ordinary.read(config.providerId).record)
            assertEquals(before.proof, after.proof); assertEquals(before.reference, after.reference); success(use(f, config, ref))
        }
    }

    @Test fun cancellationDuringAcquisitionOrHandoffCannotDeliverOrLeakLease() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            for (cut in listOf(VaultJournalStep.ProviderLeaseAcquired, VaultJournalStep.ProviderLeaseReady)) {
                val entered = CountDownLatch(1); val release = CountDownLatch(1); var called = false
                VaultJournalProbe.callback = { step, _ -> if (step == cut) {
                    entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
                } }
                val worker = launch(Dispatchers.IO) { use(f, config, ref) { called = true } }
                try { assertTrue(entered.await(5, TimeUnit.SECONDS)); worker.cancel() }
                finally { release.countDown(); worker.join(); VaultJournalProbe.callback = null }
                assertFalse(called)
                repeat(9) { success(use(f, config, ref)) }
            }
        }
    }

    @Test fun failedAcquisitionAfterCaptureClosesWatchAndOwnedBytes() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            repeat(9) {
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.ProviderLeaseAcquired) throw IOException("Synthetic cut") }
                failure(VaultJournalFailure.OutcomeUnknown, use(f, config, ref) { fail("Failed acquisition delivered") })
                VaultJournalProbe.callback = null
            }
            success(use(f, config, ref))
        }
    }

    @Test fun disablingClearingAndScopeReplacementCancelOnlyActualAuthorityUsers() = runBlocking {
        fixture { f ->
            for (kind in 0..2) {
                val config = f.configuration(enabled = true); val ref = active(f, config)
                val ready = CompletableDeferred<Unit>(); var held: ByteArray? = null
                val worker = launch { use(f, config, ref) { held = it; ready.complete(Unit); awaitCancellation() } }
                try {
                    ready.await(); val row = checkNotNull(f.ordinary.read(config.providerId).record)
                    val next = f.configuration(config.providerId, enabled = kind != 0,
                        origin = if (kind == 2) "https://example.org" else "https://example.com")
                    assertTrue(f.put(next, if (kind == 0) ref else null, row.revision) is ProviderResult.Durable)
                    worker.join(); assertTrue(worker.isCancelled); assertTrue(checkNotNull(held).all { it == 0.toByte() })
                    failure(VaultJournalFailure.Conflict, use(f, config, ref) { fail("Invalid authority delivered") })
                } finally { worker.cancelAndJoin() }
            }
        }
    }

    @Test fun labelsHistoricalActivationAndRefusedEditsPreserveRunningUse() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true)
            f.request(config).use { request ->
                val staged = f.commit(request, config); success(f.reconcile(request))
                val ref = ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
                val ready = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
                val worker = launch { success(use(f, config, ref) { ready.complete(Unit); release.await(); assertArrayEquals(canary, it) }) }
                try {
                    ready.await(); val row = checkNotNull(f.ordinary.read(config.providerId).record)
                    assertTrue(f.put(f.configuration(config.providerId, "Later", true), ref, row.revision) is ProviderResult.Durable)
                    assertTrue(f.put(config, null, 0) is ProviderResult.Conflict); success(f.reconcile(request))
                    assertTrue(worker.isActive)
                } finally { release.complete(Unit); worker.join() }
            }
        }
    }

    @Test fun structuredChildCleanupRetainsBytesAndVaultCloseReportsBusyUntilRelease() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            val ready = CompletableDeferred<Unit>(); val cleanup = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            var held: ByteArray? = null
            val worker = launch {
                use(f, config, ref) { bytes ->
                    held = bytes
                    CoroutineScope(currentCoroutineContext()).launch {
                        ready.complete(Unit)
                        try { awaitCancellation() } finally { withContext(NonCancellable) {
                            cleanup.complete(Unit); release.await(); assertArrayEquals(canary, bytes)
                        } }
                    }
                    // Returning the callback must still wait for its structured child.
                }
            }
            try {
                ready.await(); failure(VaultJournalFailure.Busy, f.owner.close()); cleanup.await()
                failure(VaultJournalFailure.Busy, VaultJournal.inspectRecoveryLayout(f.vault.context))
                assertFalse(worker.isCompleted); assertArrayEquals(canary, checkNotNull(held))
                failure(VaultJournalFailure.Closed, use(f, config, ref) { fail("Closing owner admitted use") })
                failure(VaultJournalFailure.Closed, f.owner.status())
                failure(VaultJournalFailure.Busy, f.owner.close())
                assertTrue(KeystoreRecords(f.vault.context).inspect(f.vault.generationKey()) is VaultCryptoResult.Success)
            } finally { release.complete(Unit); worker.join() }
            assertTrue(checkNotNull(held).all { it == 0.toByte() })
            f.vault.closeOwner()
            success(VaultJournal.inspectRecoveryLayout(f.vault.context))
            success(f.vault.reopen()); success(use(f, config, ref))
        }
    }

    @Test fun ordinaryCloseCancelsUseAndReopenNeedsFreshObservation() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config); val ready = CompletableDeferred<Unit>()
            var held: ByteArray? = null
            val worker = launch { use(f, config, ref) { held = it; ready.complete(Unit); awaitCancellation() } }
            try { ready.await(); f.ordinary.close(); worker.join() } finally { worker.cancelAndJoin() }
            assertTrue(checkNotNull(held).all { it == 0.toByte() }); f.reopen(); success(use(f, config, ref))
        }
    }

    @Test fun cancelledCallbackKeepsItsCapacityUntilNonCancellableCleanupFinishes() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            val cleanup = CompletableDeferred<Unit>(); val releaseFirst = CompletableDeferred<Unit>(); val releaseOthers = CompletableDeferred<Unit>()
            val jobs = mutableListOf<Job>(); var held: ByteArray? = null
            try {
                repeat(8) { index ->
                    val ready = CompletableDeferred<Unit>()
                    jobs += launch { use(f, config, ref) { bytes ->
                        ready.complete(Unit)
                        if (index == 0) {
                            held = bytes
                            try { awaitCancellation() } finally { withContext(NonCancellable) {
                                cleanup.complete(Unit); releaseFirst.await(); assertArrayEquals(canary, bytes)
                            } }
                        } else releaseOthers.await()
                    } }
                    ready.await()
                }
                jobs.first().cancel(); cleanup.await(); assertFalse(jobs.first().isCompleted)
                failure(VaultJournalFailure.Busy, use(f, config, ref) { fail("Unreleased slot reused") })
                releaseFirst.complete(Unit); jobs.first().join(); assertTrue(checkNotNull(held).all { it == 0.toByte() })
                success(use(f, config, ref))
            } finally { releaseFirst.complete(Unit); releaseOthers.complete(Unit); jobs.joinAll() }
        }
    }

    @Test fun actualOrdinaryRecoveryCancelsLeasePreservesConfigurationAndClearsOldAuthority() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            val ready = CompletableDeferred<Unit>(); var held: ByteArray? = null
            val worker = launch { use(f, config, ref) { held = it; ready.complete(Unit); awaitCancellation() } }
            try {
                ready.await()
                // Exercise the real internal owner without widening the production provider API.
                val field = f.ordinary.javaClass.getDeclaredField("owner").apply { isAccessible = true }
                val owner = checkNotNull(field.get(f.ordinary))
                val inventory = checkNotNull(invokeRecovery(owner, "inspectRecovery"))
                worker.join(); assertTrue(checkNotNull(held).all { it == 0.toByte() })
                val candidates = inventory.javaClass.getMethod("getCandidates").invoke(inventory) as List<*>
                invokeRecovery(owner, "recover", checkNotNull(candidates.single()), UUID.randomUUID())
                val recovered = checkNotNull(f.ordinary.read(config.providerId).record)
                assertArrayEquals(config.encode(), recovered.configuration.encode()); assertNull(recovered.reference)
                failure(VaultJournalFailure.Conflict, use(f, config, ref) { fail("Recovered old handle used") })
                assertTrue(KeystoreRecords(f.vault.context).inspect(f.vault.generationKey()) is VaultCryptoResult.Success)
            } finally { worker.cancelAndJoin() }
        }
    }

    /** Test-only invocation of the actual internal recovery API; never substitutes claimed state. */
    private suspend fun invokeRecovery(owner: Any, name: String, vararg arguments: Any): Any? =
        suspendCoroutineUninterceptedOrReturn { continuation ->
            val method = owner.javaClass.methods.single { it.name == name && it.parameterTypes.size == arguments.size + 1 }
            try { method.invoke(owner, *arguments, continuation) }
            catch (error: InvocationTargetException) { throw checkNotNull(error.cause) }
        }

    @Test fun wrongNamespaceProviderVaultGenerationAndRevisionCannotBorrowBytes() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            f.withOtherStore { other ->
                failure(VaultJournalFailure.Conflict, f.owner.withProviderSecret(other, config.providerId, ref) { _, _ -> fail("Wrong store") })
            }
            failure(VaultJournalFailure.Conflict, f.owner.withProviderSecret(f.ordinary, UUID.randomUUID(), ref) { _, _ -> fail("Wrong provider") })
            for (wrong in listOf(ref.copy(vault = UUID.randomUUID()), ref.copy(secretRevision = 2))) {
                failure(VaultJournalFailure.Conflict, use(f, config, wrong) { fail("Wrong reference") })
            }
            failure(VaultJournalFailure.RecoveryRequired, use(f, config, ref.copy(generation = UUID.randomUUID())) { fail("Unknown generation") })
            success(use(f, config, ref))
        }
    }

    @Test fun stagedAndReferencedGenerationsCannotBeUsed() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true)
            f.request(config).use { request ->
                val staged = f.commit(request, config)
                val ref = ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
                failure(VaultJournalFailure.UnsupportedState, use(f, config, ref) { fail("Staged use") })
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.BeforeActivationCommit) throw IOException("Synthetic cut") }
                failure(VaultJournalFailure.OutcomeUnknown, f.reconcile(request)); VaultJournalProbe.callback = null
                failure(VaultJournalFailure.UnsupportedState, use(f, config, ref) { fail("Referenced use") })
                success(f.reconcile(request)); success(use(f, config, ref))
            }
        }
    }

    @Test fun disabledActiveCredentialRequiresExplicitEnable() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = false); val ref = active(f, config)
            failure(VaultJournalFailure.Conflict, use(f, config, ref) { fail("Disabled use") })
            val row = checkNotNull(f.ordinary.read(config.providerId).record)
            assertTrue(f.put(f.configuration(config.providerId, enabled = true), ref, row.revision) is ProviderResult.Durable)
            success(use(f, config, ref))
        }
    }

    @Test fun receiptExpiryReclamationAndMissingCurrentMacNeverRevokeIndependentAes() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            val before = f.vault.record().readBytes(); val epoch = success(f.owner.status()).epoch
            success(f.owner.rotateAdmissionEpoch(epoch)); success(use(f, config, ref))
            success(f.owner.retireAdmissionEpoch()); f.reopen(); success(use(f, config, ref))
            assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(f.vault.epochKey()) is VaultCryptoResult.Success)
            failure(VaultJournalFailure.EpochKeyUnavailable, f.owner.status()); success(use(f, config, ref))
            assertArrayEquals(before, f.vault.record().readBytes())
        }
    }

    @Test fun missingAesKeyRequiresReentryAndPreservesCiphertextAndConfiguration() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config); val bytes = f.vault.record().readBytes()
            assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(f.vault.generationKey()) is VaultCryptoResult.Success)
            failure(VaultJournalFailure.ReauthenticationRequired, use(f, config, ref) { fail("Missing key use") })
            assertArrayEquals(bytes, f.vault.record().readBytes()); assertEquals(ref, checkNotNull(f.ordinary.read(config.providerId).record).reference)
        }
    }

    @Test fun missingRecordIsRecoveryNotEmptyCredentialOrDeletion() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            assertTrue(f.vault.record().delete())
            failure(VaultJournalFailure.RecoveryRequired, use(f, config, ref) { fail("Missing record use") })
            assertTrue(KeystoreRecords(f.vault.context).inspect(f.vault.generationKey()) is VaultCryptoResult.Success)
            assertEquals(ref, checkNotNull(f.ordinary.read(config.providerId).record).reference)
        }
    }

    @Test fun authenticatedWrongScopeNeverReleasesSecret() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            val context = VaultContext(ref.vault, config.providerId, ref.generation, ref.secretRevision, SecretPurpose.ProviderCredential)
            val other = f.configuration(config.providerId, enabled = true, origin = "https://example.org")
            checkNotNull(SecretPayload.create(checkNotNull(other.credentialScope()), canary)).use { payload ->
                val encoded = checkNotNull(payload.encode())
                try {
                    val encrypted = KeystoreRecords(f.vault.context).encrypt(f.vault.generationKey(), context, encoded)
                    assertTrue(encrypted is VaultCryptoResult.Success)
                    val file = f.vault.record()
                    val mode = Os.lstat(file.path).st_mode and 511
                    // This one synthetic hostile fixture is sealed read-only by publication.
                    Os.chmod(file.path, 384)
                    try { file.writeBytes((encrypted as VaultCryptoResult.Success).value) }
                    finally { Os.chmod(file.path, mode) }
                } finally { encoded.fill(0) }
            }
            failure(VaultJournalFailure.Conflict, use(f, config, ref) { fail("Wrong scope use") })
        }
    }

    @Test fun malformedProofPurposeAndRevokedStateFailClosedWithoutPlaintext() = runBlocking {
        for ((sql, reason) in listOf(
            "UPDATE secret_operations SET ordinaryReferenceReceipt=zeroblob(49)" to VaultJournalFailure.RecoveryRequired,
            "UPDATE secret_bindings SET purpose=2" to VaultJournalFailure.Conflict,
            "UPDATE secret_generations SET state=5" to VaultJournalFailure.Revoked,
            "UPDATE secret_generations SET lastError=1" to VaultJournalFailure.RecoveryRequired,
        )) fixture { f ->
            val config = f.configuration(enabled = true); val ref = active(f, config)
            f.vault.mutate(sql); failure(reason, use(f, config, ref) { fail("Malformed state use") })
        }
    }
}
