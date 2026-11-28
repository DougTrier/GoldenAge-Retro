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
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Actual stores and key/files: expiry cannot revoke active material or erase referenced tombstones. */
class ProviderRetirementTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); action(f); passed = true } finally { f.finish(passed) }
    }

    private suspend fun abandoned(f: ProviderActivationFixture, config: ProviderConnection): StagedCredential {
        return f.request(config).use { request ->
            val staged = success(f.vault.stage(request))
            success(f.owner.abandonProvider(request.identity.epoch, request.identity.operation, f.ordinary))
            staged
        }
    }

    private fun handle(staged: StagedCredential) = ProviderCredentialReference(
        staged.context.vault, staged.context.generation, staged.context.revision)

    @Test fun activeReceiptExpiresWithoutChangingKeyCiphertextBindingOrOrdinaryIntent() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                val staged = f.commit(request, config); success(f.reconcile(request))
                val key = f.vault.generationKey(); val file = f.vault.record(); val bytes = file.readBytes()
                val before = checkNotNull(f.ordinary.read(config.providerId).record)
                val next = success(f.owner.rotateAdmissionEpoch(request.identity.epoch))
                failure(VaultJournalFailure.Expired, f.reconcile(request))
                val result = success(f.owner.retireAdmissionEpoch())
                assertEquals(1, result.removedReceipts); assertFalse(result.more)
                f.reopen(); assertEquals(next.epoch, success(f.owner.status()).epoch)
                assertEquals(0L, f.vault.count("secret_operations")); assertEquals(1L, f.vault.count("secret_generations"))
                f.vault.query { db -> db.prepare("SELECT state,originEpoch,originOperation FROM secret_generations").use {
                    assertTrue(it.step()); assertEquals(4L, it.getLong(0)); assertTrue(it.isNull(1)); assertTrue(it.isNull(2))
                } }
                assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
                assertArrayEquals(bytes, file.readBytes())
                val after = checkNotNull(f.ordinary.read(config.providerId).record)
                assertEquals(before.reference, after.reference); assertEquals(before.revision, after.revision); assertEquals(before.proof, after.proof)
                val revision = success(f.owner.status()).revision
                assertEquals(0, success(f.owner.retireAdmissionEpoch()).removedReceipts)
                assertEquals(revision, success(f.owner.status()).revision)
                f.vault.request(binding = config.providerId, expectedBinding = after.revision, expectedSecret = 1,
                    scope = checkNotNull(config.credentialScope())).use { newer ->
                    val replacement = success(f.vault.stage(newer))
                    assertNotEquals(staged.context.generation, replacement.context.generation)
                    assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
                }
            }
        }
    }

    @Test fun activeKeyLossAndClearedOrdinaryHandleDoNotTurnRetirementIntoDeletion() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config); success(f.reconcile(request))
                val file = f.vault.record(); val bytes = file.readBytes()
                assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(f.vault.generationKey()) is VaultCryptoResult.Success)
                val row = checkNotNull(f.ordinary.read(config.providerId).record)
                assertTrue(f.put(config, null, row.revision) is ProviderResult.Durable)
                success(f.owner.rotateAdmissionEpoch(request.identity.epoch)); success(f.owner.retireAdmissionEpoch())
                assertEquals(1L, f.vault.count("secret_generations")); assertEquals(1L, f.vault.count("secret_bindings"))
                assertArrayEquals(bytes, file.readBytes()); assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
            }
        }
    }

    @Test fun abandonedRetirementRequiresActualOwnerAndNoLateOrAliasedReference() = runBlocking {
        fixture { f ->
            val config = f.configuration(); val staged = abandoned(f, config); val old = success(f.owner.status()).epoch
            val oldMac = f.vault.epochKey(); success(f.owner.rotateAdmissionEpoch(old))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.retireAdmissionEpoch())
            f.withOtherStore { failure(VaultJournalFailure.Conflict, f.owner.retireAdmissionEpoch(it)) }
            val alias = f.configuration()
            assertTrue(f.put(alias, handle(staged).copy(secretRevision = 9)) is ProviderResult.Durable)
            failure(VaultJournalFailure.Conflict, f.owner.retireAdmissionEpoch(f.ordinary))
            assertEquals(1L, f.vault.count("secret_operations")); assertEquals(1L, f.vault.count("secret_generations"))
            assertTrue(KeystoreRequestMac(f.vault.context).inspect(oldMac) is VaultCryptoResult.Success)
            val row = checkNotNull(f.ordinary.read(alias.providerId).record)
            assertTrue(f.put(alias, null, row.revision) is ProviderResult.Durable)
            assertEquals(1, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
            assertEquals(0L, f.vault.count("secret_generations")); assertEquals(0L, f.vault.count("secret_bindings"))
            assertNull(checkNotNull(f.ordinary.read(alias.providerId).record).reference)
        }
    }

    @Test fun mixedBatchIsBoundedAndRetainsActiveGenerationAcrossTheSecondBatch() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { active ->
                f.commit(active, config); success(f.reconcile(active))
                val key = f.vault.generationKey(); val file = f.vault.record(); val bytes = file.readBytes()
                repeat(32) { abandoned(f, f.configuration()) }
                success(f.owner.rotateAdmissionEpoch(active.identity.epoch))
                val first = success(f.owner.retireAdmissionEpoch(f.ordinary))
                assertEquals(32, first.removedReceipts); assertTrue(first.more)
                assertEquals(1L, f.vault.count("secret_operations")); assertEquals(2L, f.vault.count("secret_generations"))
                f.reopen(); assertEquals(1, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
                assertEquals(1L, f.vault.count("secret_generations")); assertEquals(1L, f.vault.count("secret_bindings"))
                assertArrayEquals(bytes, file.readBytes()); assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
            }
        }
    }

    @Test fun malformedActiveProofBlocksWholeMixedBatchBeforeMacDeletion() = runBlocking {
        fixture { f ->
            abandoned(f, f.configuration())
            val config = f.configuration()
            f.request(config).use { active ->
                f.commit(active, config); success(f.reconcile(active))
                val oldMac = f.vault.epochKey(); success(f.owner.rotateAdmissionEpoch(active.identity.epoch))
                f.vault.mutate("UPDATE secret_operations SET ordinaryReferenceReceipt=zeroblob(49) WHERE terminalResult=2")
                failure(VaultJournalFailure.RecoveryRequired, f.owner.retireAdmissionEpoch(f.ordinary))
                assertEquals(2L, f.vault.count("secret_operations")); assertEquals(2L, f.vault.count("secret_generations"))
                assertTrue(KeystoreRequestMac(f.vault.context).inspect(oldMac) is VaultCryptoResult.Success)
            }
        }
    }

    @Test fun unexpectedAbandonedRecordPreventsAnyMixedReceiptRemoval() = runBlocking {
        fixture { f ->
            abandoned(f, f.configuration()); val bundle = checkNotNull(f.vault.record().parentFile)
            assertTrue(bundle.mkdir())
            val config = f.configuration()
            f.request(config).use { active ->
                f.commit(active, config); success(f.reconcile(active))
                val oldMac = f.vault.epochKey(); success(f.owner.rotateAdmissionEpoch(active.identity.epoch))
                failure(VaultJournalFailure.RecoveryRequired, f.owner.retireAdmissionEpoch(f.ordinary))
                assertTrue(bundle.exists()); assertEquals(2L, f.vault.count("secret_operations"))
                assertTrue(KeystoreRequestMac(f.vault.context).inspect(oldMac) is VaultCryptoResult.Success)
                assertTrue(bundle.delete()); assertEquals(2, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
            }
        }
    }

    @Test fun mixedRetirementCommitUncertaintyReopensWithoutLosingActiveBytes() = runBlocking {
        for (cut in listOf(VaultJournalStep.RetirementKeyDeleted, VaultJournalStep.BeforeRetirementBatchCommit,
            VaultJournalStep.RetirementBatchCommitted)) fixture { f ->
            val config = f.configuration()
            f.request(config).use { active ->
                f.commit(active, config); success(f.reconcile(active)); val file = f.vault.record(); val bytes = file.readBytes()
                abandoned(f, f.configuration()); success(f.owner.rotateAdmissionEpoch(active.identity.epoch))
                VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("Synthetic retirement cut") }
                failure(VaultJournalFailure.OutcomeUnknown, f.owner.retireAdmissionEpoch(f.ordinary)); VaultJournalProbe.callback = null
                f.reopen(); success(f.owner.retireAdmissionEpoch(f.ordinary)); assertArrayEquals(bytes, file.readBytes())
                assertEquals(1L, f.vault.count("secret_generations")); assertEquals(0L, f.vault.count("secret_operations"))
                failure(VaultJournalFailure.Expired, f.reconcile(active))
            }
        }
    }

    @Test fun admittedCancellationHoldsOrdinaryGuardUntilMixedBatchCompletes() = runBlocking {
        fixture { f ->
            val config = f.configuration(); abandoned(f, config)
            val old = success(f.owner.status()).epoch; success(f.owner.rotateAdmissionEpoch(old))
            val status = f.ordinary.status()
            val competing = ProviderCommand(status.generation, status.epoch, UUID.randomUUID(), 0, ProviderMutation.Put(config, null))
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.RetirementKeyDeleted) {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
            } }
            val worker = launch(Dispatchers.Default) { f.owner.retireAdmissionEpoch(f.ordinary) }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS)); assertEquals(ProviderResult.Busy, f.ordinary.change(competing)); worker.cancel()
            } finally { release.countDown(); worker.join(); VaultJournalProbe.callback = null }
            assertEquals(0L, f.vault.count("secret_generations")); assertNull(f.ordinary.read(config.providerId).record)
        }
    }

    @Test fun exhaustedRevisionPreservesRetiredReceiptsAndMacKey() = runBlocking {
        fixture { f ->
            abandoned(f, f.configuration()); val old = success(f.owner.status()).epoch; val key = f.vault.epochKey()
            success(f.owner.rotateAdmissionEpoch(old)); f.vault.mutate("UPDATE vault_meta SET revision=9223372036854775807")
            failure(VaultJournalFailure.BudgetExceeded, f.owner.retireAdmissionEpoch(f.ordinary))
            assertEquals(1L, f.vault.count("secret_operations")); assertTrue(KeystoreRequestMac(f.vault.context).inspect(key) is VaultCryptoResult.Success)
        }
    }

    @Test fun preAdmissionCancellationPreservesExpiredEvidenceForLaterExplicitReclamation() = runBlocking {
        fixture { f ->
            abandoned(f, f.configuration()); val old = success(f.owner.status()).epoch
            success(f.owner.rotateAdmissionEpoch(old)); val before = success(f.owner.status()).revision
            val job = launch {
                cancel()
                try { f.owner.retireAdmissionEpoch(f.ordinary); fail("Cancelled admission ran") }
                catch (_: CancellationException) { }
            }
            job.join(); assertEquals(before, success(f.owner.status()).revision)
            assertEquals(1L, f.vault.count("secret_operations"))
            assertEquals(1, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
        }
    }

    @Test fun providerTombstoneRemovalPreservesNewStageOnSameBinding() = runBlocking {
        fixture { f ->
            val config = f.configuration(); abandoned(f, config)
            success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch))
            f.request(config).use { newer ->
                val staged = success(f.vault.stage(newer))
                assertEquals(1, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
                assertEquals(1L, f.vault.count("secret_generations")); assertEquals(1L, f.vault.count("secret_bindings"))
                assertEquals(staged.context.generation, success(f.vault.stage(newer)).context.generation)
            }
        }
    }
}
