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

/** Real ordinary/vault writer, files and Keystore integration; no fake reference adapter. */
class ProviderActivationTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); action(f); passed = true } finally { f.finish(passed) }
    }
    private fun phase(f: ProviderActivationFixture): Long = f.vault.query { db ->
        db.prepare("SELECT phase FROM secret_operations").use { check(it.step()); it.getLong(0) }
    }

    @Test fun firstReferenceActivatesActualBindingAndReopensWithHistoricalReceipt() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                val staged = f.commit(request, config); val bytes = f.vault.record().readBytes()
                val before = success(f.owner.status()).revision
                val receipt = success(f.reconcile(request))
                assertEquals(staged.context.generation, receipt.context.generation)
                assertEquals(0L, receipt.proof.expectedRevision)
                assertEquals(4L, phase(f)); assertEquals(before + 2, success(f.owner.status()).revision)
                f.vault.query { db -> db.prepare("SELECT currentGeneration,bindingRevision FROM secret_bindings").use {
                    assertTrue(it.step()); assertEquals(staged.context.generation, VaultSql.id(it.getBlob(0)))
                    assertEquals(receipt.proof.revision, it.getLong(1))
                } }
                val ordinary = f.ordinary.read(config.providerId)
                assertFalse(checkNotNull(ordinary.record).configuration.enabled)
                f.reopen(); val revision = success(f.owner.status()).revision
                assertEquals(receipt.proof, success(f.reconcile(request)).proof)
                assertEquals(revision, success(f.owner.status()).revision)
                assertArrayEquals(bytes, f.vault.record().readBytes())
                success(f.owner.rotateAdmissionEpoch(request.identity.epoch))
                assertEquals(2L, f.vault.count("admission_epochs"))
            }
        }
    }

    @Test fun metadataEditBeforeActivationRetainsOriginalProofAndLaterClearSurvivesReplay() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config)
                val original = checkNotNull(f.ordinary.read(config.providerId).record)
                val changed = f.configuration(config.providerId, "Later label", true)
                assertTrue(f.put(changed, original.reference, original.revision) is ProviderResult.Durable)
                val receipt = success(f.reconcile(request))
                assertEquals(original.proof, receipt.proof)
                val later = checkNotNull(f.ordinary.read(config.providerId).record)
                assertTrue(f.put(changed, null, later.revision) is ProviderResult.Durable)
                val cleared = checkNotNull(f.ordinary.read(config.providerId).record)
                assertEquals(receipt.proof, success(f.reconcile(request)).proof)
                val after = checkNotNull(f.ordinary.read(config.providerId).record)
                assertNull(after.reference); assertEquals(cleared.revision, after.revision)
                assertEquals("Later label", after.configuration.name)
            }
        }
    }

    @Test fun mismatchedActualCasExpectationCannotActivateStaleStagedIntent() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                assertTrue(f.put(config, null) is ProviderResult.Durable)
                val newer = checkNotNull(f.ordinary.read(config.providerId).record)
                f.commit(request, config, newer.revision)
                failure(VaultJournalFailure.Conflict, f.reconcile(request)); assertEquals(2L, phase(f))
            }
        }
    }

    @Test fun wrongScopeOrReferenceOperationCannotActivate() = runBlocking {
        for (scopeMismatch in listOf(false, true)) fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                val staged = success(f.vault.stage(request))
                val handle = ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
                val actual = if (scopeMismatch) f.configuration(config.providerId, origin = "https://other.example") else config
                val op = if (scopeMismatch) request.identity.operation else UUID.randomUUID()
                assertTrue(f.put(actual, handle, operation = op) is ProviderResult.Durable)
                failure(VaultJournalFailure.Conflict, f.reconcile(request)); assertEquals(2L, phase(f))
            }
        }
    }

    @Test fun missingAndClearedOrdinaryRowsNeverBecomeActive() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                success(f.vault.stage(request)); failure(VaultJournalFailure.Conflict, f.reconcile(request))
                f.commit(request, config)
                val row = checkNotNull(f.ordinary.read(config.providerId).record)
                assertTrue(f.put(config, null, row.revision) is ProviderResult.Durable)
                failure(VaultJournalFailure.Conflict, f.reconcile(request)); assertEquals(2L, phase(f))
            }
        }
    }

    @Test fun everyReferenceCommitCutReopensAndReconcilesWithoutOrdinaryReplay() = runBlocking {
        for (cut in listOf(VaultJournalStep.ProviderObserved, VaultJournalStep.BeforeReferenceCommit,
            VaultJournalStep.ReferenceCommitted, VaultJournalStep.BeforeActivationCommit, VaultJournalStep.ActivationCommitted)) fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config)
                val ordinary = checkNotNull(f.ordinary.read(config.providerId).record)
                VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("Synthetic activation cut") }
                failure(VaultJournalFailure.OutcomeUnknown, f.reconcile(request)); VaultJournalProbe.callback = null
                f.reopen()
                val expected = when (cut) {
                    VaultJournalStep.ProviderObserved, VaultJournalStep.BeforeReferenceCommit -> 2L
                    VaultJournalStep.ReferenceCommitted, VaultJournalStep.BeforeActivationCommit -> 3L
                    else -> 4L
                }
                assertEquals(expected, phase(f)); success(f.reconcile(request)); assertEquals(4L, phase(f))
                val after = checkNotNull(f.ordinary.read(config.providerId).record)
                assertEquals(ordinary.revision, after.revision); assertEquals(ordinary.proof, after.proof)
            }
        }
    }

    @Test fun referencedRecoveryRefusesLaterClearWithoutOverwritingEitherStore() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config)
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.ReferenceCommitted) throw IOException() }
                failure(VaultJournalFailure.OutcomeUnknown, f.reconcile(request)); VaultJournalProbe.callback = null
                val row = checkNotNull(f.ordinary.read(config.providerId).record)
                assertTrue(f.put(config, null, row.revision) is ProviderResult.Durable)
                f.reopen(); failure(VaultJournalFailure.Conflict, f.reconcile(request)); assertEquals(3L, phase(f))
                assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
            }
        }
    }

    @Test fun missingKeyOrCiphertextPreservesOrdinaryConfigurationAndStagedJournal() = runBlocking {
        for (key in listOf(false, true)) fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config)
                if (key) assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(f.vault.generationKey()) is VaultCryptoResult.Success)
                else assertTrue(f.vault.record().delete())
                failure(if (key) VaultJournalFailure.ReauthenticationRequired else VaultJournalFailure.RecoveryRequired, f.reconcile(request))
                assertEquals(2L, phase(f)); assertEquals("Synthetic", checkNotNull(f.ordinary.read(config.providerId).record).configuration.name)
            }
        }
    }

    @Test fun corruptedSavedProofIsRecoveryRequiredAndCounterExhaustionDoesNotActivate() = runBlocking {
        for (corrupt in listOf(false, true)) fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config)
                if (corrupt) {
                    VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.ReferenceCommitted) throw IOException() }
                    failure(VaultJournalFailure.OutcomeUnknown, f.reconcile(request)); VaultJournalProbe.callback = null
                    f.vault.mutate("UPDATE secret_operations SET ordinaryReferenceReceipt=x'01'")
                    failure(VaultJournalFailure.RecoveryRequired, f.reconcile(request)); assertEquals(3L, phase(f))
                } else {
                    f.vault.mutate("UPDATE vault_meta SET revision=9223372036854775807")
                    failure(VaultJournalFailure.BudgetExceeded, f.reconcile(request)); assertEquals(2L, phase(f))
                }
            }
        }
    }

    @Test fun guardedObservationBlocksCompetingOrdinaryWritesAndAdmittedCancellationFinishes() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config)
                val row = checkNotNull(f.ordinary.read(config.providerId).record)
                val status = f.ordinary.status()
                val competing = ProviderCommand(status.generation, status.epoch, UUID.randomUUID(), row.revision,
                    ProviderMutation.Put(config, null))
                val reached = CountDownLatch(1); val release = CountDownLatch(1)
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.ProviderObserved) {
                    reached.countDown(); check(release.await(10, TimeUnit.SECONDS))
                } }
                val job = launch(Dispatchers.IO) { f.reconcile(request) }
                try {
                    assertTrue(reached.await(10, TimeUnit.SECONDS))
                    assertEquals(ProviderResult.Busy, f.ordinary.change(competing)); job.cancel()
                } finally { release.countDown() }
                job.join(); VaultJournalProbe.callback = null
                assertEquals(4L, phase(f)); success(f.reconcile(request))
                assertEquals(row.reference, checkNotNull(f.ordinary.read(config.providerId).record).reference)
            }
        }
    }

    @Test fun foreignVaultOrGenerationAndUnknownOperationCannotActivate() = runBlocking {
        for (foreignVault in listOf(false, true)) fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                val staged = success(f.vault.stage(request))
                val handle = ProviderCredentialReference(if (foreignVault) UUID.randomUUID() else staged.context.vault,
                    if (foreignVault) staged.context.generation else UUID.randomUUID(), staged.context.revision)
                assertTrue(f.put(config, handle, operation = request.identity.operation) is ProviderResult.Durable)
                failure(VaultJournalFailure.Conflict, f.reconcile(request)); assertEquals(2L, phase(f))
                failure(VaultJournalFailure.Invalid, f.owner.reconcileProvider(request.identity.epoch, UUID.randomUUID(), f.ordinary))
                failure(VaultJournalFailure.Expired, f.owner.reconcileProvider(UUID.randomUUID(), request.identity.operation, f.ordinary))
            }
        }
    }

    @Test fun replacementActivationSelectsNewGenerationBeforeOriginalKeyRetirement() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { first ->
                f.commit(first, config); val original = success(f.reconcile(first)); val key = f.vault.generationKey()
                val row = checkNotNull(f.ordinary.read(config.providerId).record)
                f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()),
                    expectedBinding = row.revision, expectedSecret = 1).use { next ->
                    f.commit(next, config)
                    val replacement = success(f.reconcile(next))
                    assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
                    f.vault.query { db -> db.prepare("SELECT currentGeneration FROM secret_bindings").use {
                        assertTrue(it.step()); assertEquals(replacement.context.generation, VaultSql.id(it.getBlob(0)))
                    } }
                    assertNotEquals(original.context.generation, replacement.context.generation)
                }
            }
        }
    }

    @Test fun cancellationBeforeAdmissionLeavesStageUnchanged() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config)
                val job = launch { cancel(); try { f.reconcile(request); fail("Cancelled admission ran") } catch (_: CancellationException) { } }
                job.join(); assertEquals(2L, phase(f))
            }
        }
    }
}
