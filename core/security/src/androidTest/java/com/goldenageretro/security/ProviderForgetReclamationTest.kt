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
import java.io.IOException
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Real receipts, ordinary inventory and material absence; no synthetic completed-state shortcuts. */
class ProviderForgetReclamationTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); withTimeout(120_000) { action(f) }; passed = true } finally { f.finish(passed) }
    }
    private suspend fun forget(f: ProviderActivationFixture, config: ProviderConnection) {
        val target = checkNotNull(success(f.owner.observeProviderForget(config.providerId, f.ordinary)))
        target.request(UUID.randomUUID()).use { success(f.owner.forgetProvider(it, f.ordinary)) }
    }
    private suspend fun expire(f: ProviderActivationFixture) {
        success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch))
        while (success(f.owner.retireAdmissionEpoch(f.ordinary)).more) { /* Each call is independently bounded. */ }
    }
    private suspend fun remove(f: ProviderActivationFixture, id: UUID) {
        val row = f.ordinary.read(id)
        assertTrue(f.ordinary.change(ProviderCommand(row.status.generation, row.status.epoch, UUID.randomUUID(),
            checkNotNull(row.record).revision, ProviderMutation.Remove(id))) is ProviderResult.Durable)
    }
    private suspend fun use(f: ProviderActivationFixture, config: ProviderConnection, reference: ProviderCredentialReference) {
        success(f.owner.withProviderSecret(f.ordinary, config.providerId, reference) { _, bytes ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
        })
    }
    private suspend fun emptyBinding(f: ProviderActivationFixture, id: UUID) {
        f.vault.request(binding = id).use { request ->
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.OperationReserved) throw IOException("synthetic reservation") }
            failure(VaultJournalFailure.OutcomeUnknown, f.vault.stage(request)); VaultJournalProbe.callback = null
            success(f.owner.abandonReservation(request))
        }
    }
    private suspend fun prepareEmpty(f: ProviderActivationFixture, ids: List<UUID>) {
        success(f.owner.bindProviderStore(f.ordinary))
        for (id in ids) emptyBinding(f, id)
        success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch))
        while (success(f.owner.retireAdmissionEpoch()).more) { /* No owner means bindings must remain. */ }
    }

    @Test fun expiredPutAndForgetReceiptsKeepLatestProofAndPermitReentry() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config)
            forget(f, config); expire(f); f.reopen()
            assertEquals(0L, f.vault.count("secret_operations")); assertEquals(1L, f.vault.count("secret_generations"))
            assertEquals(1L, highWater(f, config.providerId))
            val before = rows(f); val pinned = success(f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(0, pinned.removed); assertFalse(pinned.more); assertEquals(before, rows(f))
            val next = activate(f, config, first); assertEquals(2L, next.secretRevision); use(f, config, next)
            assertEquals(1, success(f.owner.reclaimForgottenGenerations(f.ordinary)).removed)
            use(f, config, next); assertEquals(1L, f.vault.count("secret_generations"))
        }
    }

    @Test fun reentryBeforeReceiptPruningPreservesNewKeyReferenceAndOriginalHistoricalProof() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config)
            forget(f, config); val next = activate(f, config, first); val row = checkNotNull(f.ordinary.read(config.providerId).record)
            expire(f); f.reopen(); use(f, config, next)
            assertEquals(row.reference, checkNotNull(f.ordinary.read(config.providerId).record).reference)
            assertEquals(row.proof, checkNotNull(f.ordinary.read(config.providerId).record).proof)
            assertEquals(1L, f.vault.count("secret_generations")); assertEquals(0L, f.vault.count("secret_operations"))
        }
    }

    @Test fun forgetCanRetireAfterOriginalActiveReceiptWasAlreadyDetached() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config)
            expire(f); use(f, config, first); forget(f, config); expire(f)
            assertEquals(1L, f.vault.count("secret_generations")); use(f, config, activate(f, config, first))
        }
    }

    @Test fun sharedGenerationSurvivesReceiptsInDifferentEpochs() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config)
            success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch)); forget(f, config)
            assertEquals(1, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
            assertEquals(1L, f.vault.count("secret_operations")); assertEquals(1L, f.vault.count("secret_generations"))
            expire(f); f.reopen(); assertEquals(0L, f.vault.count("secret_operations"))
            use(f, config, activate(f, config, first))
        }
    }

    @Test fun sharedGenerationCrosses32ReceiptBoundaryWithoutPrematureDeletion() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config)
            repeat(31) {
                val other = f.configuration()
                f.request(other).use { request ->
                    success(f.vault.stage(request)); success(f.owner.abandonProvider(request.identity.epoch, request.identity.operation, f.ordinary))
                }
            }
            forget(f, config); success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch))
            val batch = success(f.owner.retireAdmissionEpoch(f.ordinary))
            assertEquals(32, batch.removedReceipts); assertTrue(batch.more)
            assertEquals(1L, f.vault.count("secret_operations")); assertEquals(1L, f.vault.count("secret_generations"))
            f.reopen(); assertEquals(1, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
            use(f, config, activate(f, config, first))
        }
    }

    @Test fun absentProviderFinalReceiptRemovesProofAndBindingAtomicallyBeforeRecreation() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config)
            forget(f, config); remove(f, config.providerId); expire(f)
            assertEquals(0L, f.vault.count("secret_generations")); assertEquals(0L, f.vault.count("secret_bindings"))
            assertTrue(f.put(config, null) is ProviderResult.Durable)
            val fresh = activate(f, config); assertEquals(1L, fresh.secretRevision)
            assertNotEquals(first.generation, fresh.generation); use(f, config, fresh)
        }
    }

    @Test fun olderDetachedRecordPinsLastProofUntilRecreationOrAtomicFinalCleanup() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config); expire(f)
            val second = activate(f, config, first); success(f.owner.retireReplacedProvider(first.generation, f.ordinary))
            forget(f, config); remove(f, config.providerId); expire(f)
            assertEquals(2L, f.vault.count("secret_generations"))
            assertEquals(0, success(f.owner.reclaimForgottenGenerations(f.ordinary)).removed)
            assertEquals(1, success(f.owner.reclaimReplacedGenerations(f.ordinary)).removed)
            assertTrue(f.put(config, null) is ProviderResult.Durable) // Recreated between maintenance calls.
            assertEquals(0, success(f.owner.reclaimForgottenGenerations(f.ordinary)).removed)
            val third = activate(f, config, second); assertEquals(3L, third.secretRevision); use(f, config, third)
        }
    }

    @Test fun retainedPinsDoNotStarve32PlusOneEligibleGenerations() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); var prior: ProviderCredentialReference? = null
            repeat(34) { prior = activate(f, config, prior); forget(f, config); expire(f) }
            assertEquals(34L, f.vault.count("secret_generations"))
            val first = success(f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(32, first.removed); assertTrue(first.more)
            val second = success(f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(1, second.removed); assertFalse(second.more)
            assertEquals(1L, f.vault.count("secret_generations")); use(f, config, activate(f, config, prior))
        }
    }

    @Test fun finalProofAndBindingPairsConsumeTwoRowsOfThe32RowBudget() = runBlocking {
        fixture { f ->
            val configs = List(17) { f.configuration(enabled = true) }
            for (config in configs) { activate(f, config); forget(f, config); expire(f) }
            for (config in configs) remove(f, config.providerId)
            val first = success(f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(16, first.removed); assertTrue(first.more)
            assertEquals(1L, f.vault.count("secret_generations")); assertEquals(1L, f.vault.count("secret_bindings"))
            val second = success(f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(1, second.removed); assertFalse(second.more)
            assertEquals(0L, f.vault.count("secret_bindings"))
        }
    }

    @Test fun emptyBindingPassUsesActualAbsenceAnd32PlusOneEligibleRows() = runBlocking {
        fixture { f ->
            val ids = List(34) { UUID.randomUUID() }; prepareEmpty(f, ids)
            val kept = f.configuration(ids.first()); assertTrue(f.put(kept, null) is ProviderResult.Durable)
            val first = success(f.owner.reclaimEmptyProviderBindings(f.ordinary))
            assertEquals(32, first.removed); assertTrue(first.more)
            val second = success(f.owner.reclaimEmptyProviderBindings(f.ordinary))
            assertEquals(1, second.removed); assertFalse(second.more); assertEquals(1L, f.vault.count("secret_bindings"))
            remove(f, kept.providerId); assertEquals(1, success(f.owner.reclaimEmptyProviderBindings(f.ordinary)).removed)
            assertEquals(0L, f.vault.count("secret_bindings"))
        }
    }

    @Test fun malformedForgetReceiptRefusesWholeBatchBeforeMacDeletion() = runBlocking {
        for (mutation in listOf("expectedBindingRevision=0", "expectedSecretRevision=9", "terminalResult=3")) fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config); forget(f, config)
            val key = f.vault.epochKey(); success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch))
            f.vault.mutate("UPDATE secret_operations SET $mutation WHERE kind=3")
            val before = rows(f); failure(VaultJournalFailure.RecoveryRequired, f.owner.retireAdmissionEpoch(f.ordinary))
            assertEquals(before, rows(f)); assertTrue(KeystoreRequestMac(f.vault.context).inspect(key) is VaultCryptoResult.Success)
        }
    }

    @Test fun aliasesBlockReceiptRemovalAndPinDetachedProofWithoutFalseMore() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config); forget(f, config)
            val alias = f.configuration(); assertTrue(f.put(alias, first.copy(secretRevision = 99)) is ProviderResult.Durable)
            success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch))
            failure(VaultJournalFailure.Conflict, f.owner.retireAdmissionEpoch(f.ordinary))
            successClear(f, alias, first.copy(secretRevision = 99)); success(f.owner.retireAdmissionEpoch(f.ordinary))
            remove(f, config.providerId)
            assertTrue(f.put(alias, first, checkNotNull(f.ordinary.read(alias.providerId).record).revision) is ProviderResult.Durable)
            val pinned = success(f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(0, pinned.removed); assertFalse(pinned.more); assertEquals(1L, f.vault.count("secret_generations"))
            successClear(f, alias, first); assertEquals(1, success(f.owner.reclaimForgottenGenerations(f.ordinary)).removed)
        }
    }
    private suspend fun successClear(f: ProviderActivationFixture, config: ProviderConnection, reference: ProviderCredentialReference) {
        assertEquals(ProviderReferenceClear.Cleared, f.ordinary.clearCredentialReference(config.providerId, reference))
    }

    @Test fun maintenanceRejectsWrongOwnerAndCounterExhaustionWithoutDeletingProof() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config); forget(f, config); expire(f); remove(f, config.providerId)
            f.withOtherStore {
                failure(VaultJournalFailure.Conflict, f.owner.reclaimForgottenGenerations(it))
                failure(VaultJournalFailure.Conflict, f.owner.reclaimEmptyProviderBindings(it))
            }
            f.vault.mutate("UPDATE vault_meta SET revision=9223372036854775807")
            val before = rows(f); failure(VaultJournalFailure.BudgetExceeded, f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(before, rows(f))
        }
    }

    @Test fun interruptedGenerationAndBindingTransactionsResumeWithoutHalfRemovedProof() = runBlocking {
        for (cut in listOf(VaultJournalStep.BeforeForgottenReclaimCommit, VaultJournalStep.ForgottenReclaimed,
            VaultJournalStep.BeforeEmptyBindingReclaimCommit, VaultJournalStep.EmptyBindingsReclaimed)) fixture { f ->
            val bindingOnly = cut in setOf(VaultJournalStep.BeforeEmptyBindingReclaimCommit, VaultJournalStep.EmptyBindingsReclaimed)
            if (bindingOnly) prepareEmpty(f, listOf(UUID.randomUUID())) else {
                val config = f.configuration(enabled = true); activate(f, config); forget(f, config); expire(f); remove(f, config.providerId)
            }
            VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("synthetic reclaim cut") }
            if (bindingOnly) failure(VaultJournalFailure.OutcomeUnknown, f.owner.reclaimEmptyProviderBindings(f.ordinary))
            else failure(VaultJournalFailure.OutcomeUnknown, f.owner.reclaimForgottenGenerations(f.ordinary))
            VaultJournalProbe.callback = null
            val committed = cut in setOf(VaultJournalStep.ForgottenReclaimed, VaultJournalStep.EmptyBindingsReclaimed)
            assertEquals(if (committed) 0L else 1L, f.vault.count("secret_bindings"))
            if (!bindingOnly) assertEquals(if (committed) 0L else 1L, f.vault.count("secret_generations"))
            f.reopen()
            if (bindingOnly) success(f.owner.reclaimEmptyProviderBindings(f.ordinary)) else success(f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(0L, f.vault.count("secret_bindings")); assertEquals(0L, f.vault.count("secret_generations"))
        }
    }

    @Test fun missingOrAmbiguousLatestCompletionNeverAuthorizesNewAdmission() = runBlocking {
        for (sql in listOf("DELETE FROM secret_generations WHERE secretRevision=2",
            "UPDATE secret_generations SET secretRevision=2 WHERE secretRevision=1")) fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config); forget(f, config); expire(f)
            activate(f, config, first); forget(f, config); expire(f); f.vault.mutate(sql)
            val before = rows(f); val row = checkNotNull(f.ordinary.read(config.providerId).record)
            f.vault.request(binding = config.providerId, expectedBinding = row.revision, expectedSecret = 2,
                scope = checkNotNull(config.credentialScope())).use {
                failure(VaultJournalFailure.RecoveryRequired, f.vault.stage(it))
            }
            assertEquals(before, rows(f))
        }
    }

    @Test fun abandonedAttemptAtSameRevisionDoesNotInvalidateLaterRealCompletion() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config)
            val row = checkNotNull(f.ordinary.read(config.providerId).record)
            f.vault.request(binding = config.providerId, expectedBinding = row.revision, expectedSecret = 1,
                scope = checkNotNull(config.credentialScope())).use {
                success(f.vault.stage(it)); success(f.owner.abandonProvider(it.identity.epoch, it.identity.operation, f.ordinary))
            }
            val second = activate(f, config, first); forget(f, config)
            val third = activate(f, config, second); assertEquals(3L, third.secretRevision); use(f, config, third)
        }
    }

    @Test fun unexpectedMaterialBlocksMetadataCleanupWithoutRemovingObstruction() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config); val bundle = f.vault.record().parentFile!!
            forget(f, config); expire(f); remove(f, config.providerId)
            assertTrue(bundle.mkdir()); val extra = File(bundle, "unexpected"); extra.writeBytes(byteArrayOf(9, 1, 7))
            val before = rows(f); failure(VaultJournalFailure.RecoveryRequired, f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(before, rows(f)); assertArrayEquals(byteArrayOf(9, 1, 7), extra.readBytes())
            assertTrue(extra.delete()); assertTrue(bundle.delete()) // Exact test-created obstruction only.
            assertEquals(1, success(f.owner.reclaimForgottenGenerations(f.ordinary)).removed)
        }
    }

    @Test fun unavailableOrdinaryOwnerCannotAuthorizeEitherMaintenancePass() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config); forget(f, config); expire(f); remove(f, config.providerId)
            val before = rows(f); f.ordinary.close()
            failure(VaultJournalFailure.OutcomeUnknown, f.owner.reclaimForgottenGenerations(f.ordinary))
            failure(VaultJournalFailure.OutcomeUnknown, f.owner.reclaimEmptyProviderBindings(f.ordinary))
            assertEquals(before, rows(f)); f.reopen()
            assertEquals(1, success(f.owner.reclaimForgottenGenerations(f.ordinary)).removed)
        }
    }

    @Test fun moreIncludesFinalProofMadeEligibleByRemovingOlderMetadata() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config); forget(f, config); expire(f)
            activate(f, config, first); forget(f, config); expire(f); remove(f, config.providerId)
            val older = success(f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(1, older.removed); assertTrue(older.more)
            assertEquals(1L, f.vault.count("secret_generations")); assertEquals(1L, f.vault.count("secret_bindings"))
            val last = success(f.owner.reclaimForgottenGenerations(f.ordinary))
            assertEquals(1, last.removed); assertFalse(last.more)
            assertEquals(0L, f.vault.count("secret_bindings"))
        }
    }

    @Test fun cancellationAndOrdinaryAdmissionRemainOwnedUntilMaintenanceCommit() = runBlocking {
        for (bindingOnly in listOf(false, true)) fixture { f ->
            if (bindingOnly) prepareEmpty(f, listOf(UUID.randomUUID())) else {
                val config = f.configuration(enabled = true); activate(f, config); forget(f, config); expire(f); remove(f, config.providerId)
            }
            suspend fun runMaintenance() {
                if (bindingOnly) success(f.owner.reclaimEmptyProviderBindings(f.ordinary)) else success(f.owner.reclaimForgottenGenerations(f.ordinary))
            }
            val before = rows(f); var refused = false
            launch { cancel(); try { runMaintenance() } catch (_: CancellationException) { refused = true } }.join()
            assertTrue(refused); assertEquals(before, rows(f))
            val status = f.ordinary.status(); val competing = ProviderCommand(status.generation, status.epoch, UUID.randomUUID(), 0,
                ProviderMutation.Put(f.configuration(), null))
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            val cut = if (bindingOnly) VaultJournalStep.BeforeEmptyBindingReclaimCommit else VaultJournalStep.BeforeForgottenReclaimCommit
            VaultJournalProbe.callback = { step, _ -> if (step == cut) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) } }
            val worker = launch(Dispatchers.Default) { runMaintenance() }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS)); worker.cancel()
                assertEquals(ProviderResult.Busy, f.ordinary.change(competing))
            } finally { release.countDown(); worker.join(); VaultJournalProbe.callback = null }
            assertEquals(0L, f.vault.count("secret_bindings")); assertEquals(0L, f.vault.count("secret_generations"))
            assertTrue(f.ordinary.change(competing) is ProviderResult.Durable)
        }
    }
}
