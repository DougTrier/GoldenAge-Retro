/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.persistence.*
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import com.goldenageretro.security.VaultRevisionFixtures.activate
import com.goldenageretro.security.VaultRevisionFixtures.highWater
import com.goldenageretro.security.VaultRevisionFixtures.rows
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Actual provider Forget: exact durable intent, ownership fences, preserved settings and monotonic re-entry. */
class ProviderForgetTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); withTimeout(60_000) { action(f) }; passed = true } finally { f.finish(passed) }
    }
    private suspend fun target(f: ProviderActivationFixture, provider: UUID): ProviderForgetTarget =
        checkNotNull(success(f.owner.observeProviderForget(provider, f.ordinary)))
    private suspend fun use(f: ProviderActivationFixture, provider: UUID, reference: ProviderCredentialReference) {
        success(f.owner.withProviderSecret(f.ordinary, provider, reference) { _, secret ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), secret)
        })
    }
    private fun arm(step: VaultJournalStep) { VaultJournalProbe.callback = { reached, _ -> if (reached == step) throw IOException("synthetic Forget cut") } }

    @Test fun forgetPreservesLaterConfigurationAndNeighborAndCanReenterTwice() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); var current = activate(f, config)
            val neighbor = f.configuration(enabled = true); val neighborRef = activate(f, neighbor)
            repeat(2) {
                val observed = target(f, config.providerId)
                val before = checkNotNull(f.ordinary.read(config.providerId).record)
                val changed = f.configuration(config.providerId, "Later label $it", enabled = true)
                assertTrue(f.put(changed, current, before.revision) is ProviderResult.Durable)
                observed.request(UUID.randomUUID()).use { request ->
                    val forgotten = success(f.owner.forgetProvider(request, f.ordinary))
                    assertEquals(current.generation, forgotten.context.generation)
                    val cleared = checkNotNull(f.ordinary.read(config.providerId).record)
                    assertNull(cleared.reference); assertEquals(changed.name, cleared.configuration.name)
                    assertEquals(current.secretRevision, highWater(f, config.providerId))
                    assertNull(success(f.owner.observeProviderForget(config.providerId, f.ordinary)))
                    f.reopen()
                    val next = activate(f, changed, current)
                    assertEquals(current.secretRevision + 1, next.secretRevision)
                    val snapshot = rows(f)
                    success(f.owner.forgetProvider(request, f.ordinary))
                    success(f.owner.resumeProviderForget(request.identity.epoch, request.identity.operation, f.ordinary))
                    assertEquals(snapshot, rows(f)); use(f, config.providerId, next); current = next
                }
                use(f, neighbor.providerId, neighborRef)
            }
        }
    }

    @Test fun originalPutReceiptStaysHistoricalAndCannotRestageForgottenMaterial() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true)
            f.request(config).use { put ->
                f.commit(put, config); val receipt = success(f.reconcile(put))
                target(f, config.providerId).request(UUID.randomUUID()).use { success(f.owner.forgetProvider(it, f.ordinary)) }
                assertEquals(receipt.proof, success(f.reconcile(put)).proof)
                failure(VaultJournalFailure.Revoked, f.vault.stage(put))
                assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
            }
        }
    }

    @Test fun allFenceCleanupAndReplyCutsResumeOriginalIntentAfterReopen() = runBlocking {
        for (cut in listOf(VaultJournalStep.BeforeForgetFenceCommit, VaultJournalStep.ForgetFenced,
            VaultJournalStep.ForgetOrdinaryCleared, VaultJournalStep.ForgetKeyDeleted, VaultJournalStep.ForgetFilesRemoved,
            VaultJournalStep.BeforeForgetCommit, VaultJournalStep.ForgetCommitted)) fixture { f ->
            val config = f.configuration(enabled = true); val reference = activate(f, config)
            val key = f.vault.generationKey(); val file = f.vault.record(); val before = rows(f)
            target(f, config.providerId).request(UUID.randomUUID()).use { request ->
                arm(cut); failure(VaultJournalFailure.OutcomeUnknown, f.owner.forgetProvider(request, f.ordinary))
                VaultJournalProbe.callback = null
                if (cut == VaultJournalStep.BeforeForgetFenceCommit) {
                    assertEquals(before, rows(f)); use(f, config.providerId, reference)
                } else {
                    failure(VaultJournalFailure.Revoked, f.owner.withProviderSecret(f.ordinary, config.providerId, reference) { _, _ -> fail("Revoked use") })
                }
                f.reopen()
                if (cut == VaultJournalStep.BeforeForgetFenceCommit) success(f.owner.forgetProvider(request, f.ordinary))
                else success(f.owner.resumeProviderForget(request.identity.epoch, request.identity.operation, f.ordinary))
                val missing = KeystoreRecords(f.vault.context).inspect(key) as VaultCryptoResult.Failure
                assertEquals(CryptoFailure.MissingKey, missing.reason); assertFalse(file.exists())
                assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
                val after = rows(f); success(f.owner.forgetProvider(request, f.ordinary)); assertEquals(after, rows(f))
            }
        }
    }

    @Test fun newIntentNeedsMacButAdmittedFenceFinishesAfterMacLoss() = runBlocking {
        for (admitted in listOf(false, true)) fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config)
            target(f, config.providerId).request(UUID.randomUUID()).use { request ->
                if (admitted) { arm(VaultJournalStep.ForgetFenced); failure(VaultJournalFailure.OutcomeUnknown, f.owner.forgetProvider(request, f.ordinary)); VaultJournalProbe.callback = null }
                assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(f.vault.epochKey()) is VaultCryptoResult.Success)
                val before = rows(f)
                f.vault.closeOwner()
                failure(VaultJournalFailure.EpochKeyUnavailable, f.vault.open())
                success(f.vault.open(recovery = true)); assertEquals(before, rows(f))
                failure(VaultJournalFailure.EpochKeyUnavailable, f.owner.forgetProvider(request, f.ordinary)); assertEquals(before, rows(f))
                if (admitted) success(f.owner.resumeProviderForget(request.identity.epoch, request.identity.operation, f.ordinary))
                else failure(VaultJournalFailure.Invalid, f.owner.resumeProviderForget(request.identity.epoch, request.identity.operation, f.ordinary))
                assertEquals(!admitted, checkNotNull(f.ordinary.read(config.providerId).record).reference != null)
            }
        }
    }

    @Test fun missingAesOrCiphertextDoesNotPreventKnownTargetForget() = runBlocking {
        for (keyMissing in listOf(false, true)) fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config)
            val observed = target(f, config.providerId)
            if (keyMissing) assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(f.vault.generationKey()) is VaultCryptoResult.Success)
            else assertTrue(f.vault.record().delete())
            observed.request(UUID.randomUUID()).use { success(f.owner.forgetProvider(it, f.ordinary)) }
            assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
        }
    }

    @Test fun changedTargetOrRevisionAndDifferentRequestReuseCannotRevoke() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config)
            val old = target(f, config.providerId); val second = activate(f, config, first)
            old.request(UUID.randomUUID()).use { failure(VaultJournalFailure.Conflict, f.owner.forgetProvider(it, f.ordinary)) }
            val observed = target(f, config.providerId)
            observed.request(UUID.randomUUID()).use { correct ->
                val invalid = checkNotNull(SecretRequest.create(correct.identity, ProviderForgetTarget.scope(UUID.randomUUID()), byteArrayOf()))
                invalid.use { failure(VaultJournalFailure.Conflict, f.owner.forgetProvider(it, f.ordinary)) }
                use(f, config.providerId, second)
                success(f.owner.forgetProvider(correct, f.ordinary))
                checkNotNull(SecretRequest.create(correct.identity, ProviderForgetTarget.scope(first.generation), byteArrayOf())).use {
                    failure(VaultJournalFailure.Conflict, f.owner.forgetProvider(it, f.ordinary))
                }
            }
        }
    }

    @Test fun pendingReplacementPreventsNewForgetUntilExplicitAbandonment() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config); val observed = target(f, config.providerId)
            val row = checkNotNull(f.ordinary.read(config.providerId).record)
            f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()),
                expectedBinding = row.revision, expectedSecret = 1).use { staged ->
                success(f.vault.stage(staged))
                observed.request(UUID.randomUUID()).use { forget ->
                    failure(VaultJournalFailure.Busy, f.owner.forgetProvider(forget, f.ordinary))
                    success(f.owner.abandonProvider(staged.identity.epoch, staged.identity.operation, f.ordinary))
                    success(f.owner.forgetProvider(forget, f.ordinary))
                }
            }
        }
    }

    @Test fun aliasedOrdinaryReferenceBlocksKeyDeletionAfterDurableFence() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val reference = activate(f, config); val key = f.vault.generationKey()
            val alias = f.configuration(); assertTrue(f.put(alias, reference) is ProviderResult.Durable)
            target(f, config.providerId).request(UUID.randomUUID()).use { request ->
                failure(VaultJournalFailure.Conflict, f.owner.forgetProvider(request, f.ordinary))
                assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
                assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
                assertEquals(ProviderReferenceClear.Cleared, f.ordinary.clearCredentialReference(alias.providerId, reference))
                success(f.owner.resumeProviderForget(request.identity.epoch, request.identity.operation, f.ordinary))
            }
        }
    }

    @Test fun delayedLeaseCleanupReturnsBusyAndRetainsMaterialUntilBytesReleased() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val reference = activate(f, config); val key = f.vault.generationKey()
            val entered = CompletableDeferred<Unit>(); val cancelling = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            var plaintext: ByteArray? = null
            coroutineScope {
                val client = launch { f.owner.withProviderSecret(f.ordinary, config.providerId, reference) { _, bytes ->
                    plaintext = bytes; entered.complete(Unit)
                    try { awaitCancellation() } finally { withContext(NonCancellable) { cancelling.complete(Unit); release.await() } }
                } }
                entered.await()
                try {
                    target(f, config.providerId).request(UUID.randomUUID()).use { request ->
                        failure(VaultJournalFailure.Busy, f.owner.forgetProvider(request, f.ordinary)); cancelling.await()
                        f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()),
                            expectedBinding = request.identity.expectedBindingRevision, expectedSecret = 1).use {
                            failure(VaultJournalFailure.Busy, f.vault.stage(it))
                        }
                        assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
                        assertEquals(reference, checkNotNull(f.ordinary.read(config.providerId).record).reference)
                        failure(VaultJournalFailure.Busy, f.owner.rotateAdmissionEpoch(request.identity.epoch))
                        release.complete(Unit); client.join(); assertTrue(checkNotNull(plaintext).all { it == 0.toByte() })
                        success(f.owner.resumeProviderForget(request.identity.epoch, request.identity.operation, f.ordinary))
                    }
                } finally { release.complete(Unit); client.cancelAndJoin() }
            }
        }
    }

    @Test fun newPutCapacityLeavesReservedForgetAdmissionAvailable() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config)
            repeat(24) { f.vault.request().use { success(f.vault.stage(it)) } }
            f.vault.request().use { failure(VaultJournalFailure.BudgetExceeded, f.vault.stage(it)) }
            target(f, config.providerId).request(UUID.randomUUID()).use { success(f.owner.forgetProvider(it, f.ordinary)) }
            assertEquals(26L, f.vault.count("secret_operations"))
        }
    }

    @Test fun eightReservedPendingSlotsRemainBoundedAndRecoverable() = runBlocking {
        fixture { f ->
            val providers = List(9) { f.configuration(enabled = true) }
            for (config in providers) activate(f, config)
            repeat(24) { f.vault.request().use { success(f.vault.stage(it)) } }
            val pending = mutableListOf<SecretRequestIdentity>()
            for ((index, config) in providers.withIndex()) {
                target(f, config.providerId).request(UUID.randomUUID()).use { request ->
                    arm(VaultJournalStep.ForgetFenced)
                    failure(if (index < 8) VaultJournalFailure.OutcomeUnknown else VaultJournalFailure.BudgetExceeded,
                        f.owner.forgetProvider(request, f.ordinary))
                    VaultJournalProbe.callback = null
                    if (index < 8) pending.add(request.identity)
                }
            }
            assertEquals(32L, VaultRevisionFixtures.scalar(f, "SELECT COUNT(*) FROM secret_operations WHERE terminalResult IS NULL"))
            f.reopen()
            for (identity in pending) success(f.owner.resumeProviderForget(identity.epoch, identity.operation, f.ordinary))
            assertEquals(24L, VaultRevisionFixtures.scalar(f, "SELECT COUNT(*) FROM secret_operations WHERE terminalResult IS NULL"))
            target(f, providers.last().providerId).request(UUID.randomUUID()).use { success(f.owner.forgetProvider(it, f.ordinary)) }
        }
    }

    @Test fun cancellationBeforeAdmissionDoesNothingButAdmittedCleanupFinishes() = runBlocking {
        for (admitted in listOf(false, true)) fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config); val before = rows(f)
            target(f, config.providerId).request(UUID.randomUUID()).use { request ->
                coroutineScope {
                    val client = launch(start = CoroutineStart.LAZY) {
                        if (!admitted) currentCoroutineContext().cancel()
                        f.owner.forgetProvider(request, f.ordinary)
                    }
                    if (admitted) VaultJournalProbe.callback = { step, _ ->
                        if (step == VaultJournalStep.ForgetFenced) client.cancel()
                    }
                    try { client.start(); client.join() } finally { VaultJournalProbe.callback = null }
                }
                if (admitted) {
                    assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
                    success(f.owner.resumeProviderForget(request.identity.epoch, request.identity.operation, f.ordinary))
                } else assertEquals(before, rows(f))
            }
        }
    }

    @Test fun wrongStoreAndCounterExhaustionCannotStartRevocation() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val reference = activate(f, config)
            target(f, config.providerId).request(UUID.randomUUID()).use { request ->
                val before = rows(f)
                f.withOtherStore { other -> failure(VaultJournalFailure.Conflict, f.owner.forgetProvider(request, other)) }
                assertEquals(before, rows(f)); use(f, config.providerId, reference)
                f.vault.mutate("UPDATE vault_meta SET revision=${Long.MAX_VALUE - 1}")
                val exhausted = rows(f)
                failure(VaultJournalFailure.BudgetExceeded, f.owner.forgetProvider(request, f.ordinary))
                assertEquals(exhausted, rows(f)); use(f, config.providerId, reference)
            }
        }
    }

    @Test fun explicitRecoveryNeverCreatesJournalOrCompletesPreparingEpoch() = runBlocking {
        for (preparing in listOf(false, true)) {
            val f = VaultJournalFixture(); var passed = false
            try {
                if (preparing) {
                    f.createLegacyVault(VaultJournalFixture.LegacyStage.RowsWithoutKey)
                }
                val before = if (preparing) f.database.readBytes() else null
                failure(VaultJournalFailure.RecoveryRequired, f.open(recovery = true))
                if (before == null) {
                    assertFalse(f.database.exists())
                    assertFalse(File(f.sandbox, "credential-vault").exists())
                }
                else {
                    assertEquals(1L, f.count("admission_epochs")); assertEquals(0L, f.count("secret_operations"))
                    assertTrue(KeystoreRequestMac(f.context).inspect(f.epochKey()) is VaultCryptoResult.Failure)
                }
                passed = true
            } finally { VaultJournalProbe.callback = null; if (passed) f.close() }
        }
    }

    @Test fun laterDifferentOrdinaryReferenceSurvivesOldTargetCleanup() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val reference = activate(f, config)
            target(f, config.providerId).request(UUID.randomUUID()).use { request ->
                assertEquals(ProviderReferenceClear.Cleared, f.ordinary.clearCredentialReference(config.providerId, reference))
                val later = ProviderCredentialReference(reference.vault, UUID.randomUUID(), reference.secretRevision + 1)
                val row = checkNotNull(f.ordinary.read(config.providerId).record)
                assertTrue(f.put(config, later, row.revision) is ProviderResult.Durable)
                val before = checkNotNull(f.ordinary.read(config.providerId).record)
                success(f.owner.forgetProvider(request, f.ordinary))
                val after = checkNotNull(f.ordinary.read(config.providerId).record)
                assertEquals(later, after.reference); assertEquals(before.revision, after.revision)
                assertArrayEquals(before.configuration.encode(), after.configuration.encode())
            }
        }
    }
}
