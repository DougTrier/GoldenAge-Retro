/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.*
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Exact inactive cleanup with actual ordinary ownership; failed synthetic sessions are retained. */
class ProviderAbandonmentTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); action(f); passed = true } finally { f.finish(passed) }
    }
    private suspend fun abandon(f: ProviderActivationFixture, request: SecretRequest) =
        f.owner.abandonProvider(request.identity.epoch, request.identity.operation, f.ordinary)
    private fun phase(f: ProviderActivationFixture, operation: UUID): Long = f.vault.query { db ->
        db.prepare("SELECT phase FROM secret_operations WHERE operation=?").use {
            it.bindBlob(1, VaultSql.bytes(operation)); check(it.step()); it.getLong(0)
        }
    }
    private fun handle(staged: StagedCredential) = ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)

    @Test fun bindingReopensExactlyAndRefusesAnotherActualNamespace() = runBlocking {
        fixture { f ->
            val before = success(f.owner.status()).revision
            success(f.owner.bindProviderStore(f.ordinary)); val bound = success(f.owner.status()).revision
            assertEquals(before + 1, bound); success(f.owner.bindProviderStore(f.ordinary))
            assertEquals(bound, success(f.owner.status()).revision)
            val authority = f.ordinary.authority; f.reopen(); assertEquals(authority, f.ordinary.authority)
            f.withOtherStore { other ->
                assertNotEquals(authority, other.authority)
                failure(VaultJournalFailure.Conflict, f.owner.bindProviderStore(other))
            }
            assertEquals(bound, success(f.owner.status()).revision)
        }
    }

    @Test fun authorityBindingCutsReconcileWithoutChangingOwnership() = runBlocking {
        for (cut in listOf(VaultJournalStep.BeforeProviderBindingCommit, VaultJournalStep.ProviderBindingCommitted)) fixture { f ->
            val before = success(f.owner.status()).revision
            VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException() }
            failure(VaultJournalFailure.OutcomeUnknown, f.owner.bindProviderStore(f.ordinary)); VaultJournalProbe.callback = null
            f.reopen(); success(f.owner.bindProviderStore(f.ordinary))
            assertEquals(before + 1, success(f.owner.status()).revision)
        }
    }

    @Test fun schemaOneMigrationRetainsUnboundCredentialsWithoutGuessingTheirOwner() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope())).use { request ->
                success(f.vault.stage(request)); val key = f.vault.generationKey(); val bytes = f.vault.record().readBytes()
                val revision = success(f.owner.status()).revision
                f.vault.closeOwner()
                val source = InstrumentationRegistry.getInstrumentation().targetContext.assets
                    .open("com.goldenageretro.security.VaultDatabase/1.json").bufferedReader().use { JSONObject(it.readText()) }
                val identity = source.getJSONObject("database").getString("identityHash")
                f.vault.execute("ALTER TABLE secret_bindings DROP COLUMN secretRevision")
                f.vault.execute("DROP TABLE provider_authority")
                f.vault.execute("UPDATE vault_meta SET schemaVersion=1")
                f.vault.execute("UPDATE room_master_table SET identity_hash='$identity' WHERE id=42")
                f.vault.execute("PRAGMA user_version=1")
                success(f.vault.open())
                assertEquals(revision, success(f.owner.status()).revision)
                assertArrayEquals(bytes, f.vault.record().readBytes())
                assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
                f.vault.query { db -> db.prepare("PRAGMA user_version").use { assertTrue(it.step()); assertEquals(3L, it.getLong(0)) } }
                failure(VaultJournalFailure.RecoveryRequired, f.owner.bindProviderStore(f.ordinary))
                failure(VaultJournalFailure.RecoveryRequired, abandon(f, request))
                assertEquals(2L, phase(f, request.identity.operation))
            }
        }
    }

    @Test fun unreferencedStageCleansExactlyAndLateRawHandleCannotReactivate() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                val staged = success(f.vault.stage(request)); val key = f.vault.generationKey(); val record = f.vault.record()
                success(abandon(f, request)); assertEquals(6L, phase(f, request.identity.operation))
                assertFalse(record.exists()); assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Failure)
                val revision = success(f.owner.status()).revision
                success(abandon(f, request)); assertEquals(revision, success(f.owner.status()).revision)
                assertTrue(f.put(config, handle(staged), operation = request.identity.operation) is ProviderResult.Durable)
                failure(VaultJournalFailure.Revoked, f.reconcile(request))
                success(abandon(f, request)) // Historical completion never clears the later raw row.
                assertEquals(handle(staged), checkNotNull(f.ordinary.read(config.providerId).record).reference)
                success(f.owner.rotateAdmissionEpoch(request.identity.epoch))
                failure(VaultJournalFailure.Conflict, f.owner.retireAdmissionEpoch(f.ordinary))
            }
        }
    }

    @Test fun currentAndAliasedReferencesPreventDeletionUntilExplicitlyCleared() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                val staged = f.commit(request, config); val key = f.vault.generationKey()
                failure(VaultJournalFailure.Conflict, abandon(f, request))
                val original = checkNotNull(f.ordinary.read(config.providerId).record)
                assertTrue(f.put(config, null, original.revision) is ProviderResult.Durable)
                val alias = f.configuration()
                assertTrue(f.put(alias, handle(staged)) is ProviderResult.Durable)
                failure(VaultJournalFailure.Conflict, abandon(f, request))
                assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
                val row = checkNotNull(f.ordinary.read(alias.providerId).record)
                assertTrue(f.put(alias, null, row.revision) is ProviderResult.Durable)
                success(abandon(f, request)); assertEquals(6L, phase(f, request.identity.operation))
                assertEquals(config.name, checkNotNull(f.ordinary.read(config.providerId).record).configuration.name)
            }
        }
    }

    @Test fun interruptedReferencedGenerationCanBeAbandonedOnlyAfterClear() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config)
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.ReferenceCommitted) throw IOException() }
                failure(VaultJournalFailure.OutcomeUnknown, f.reconcile(request)); VaultJournalProbe.callback = null
                failure(VaultJournalFailure.Conflict, abandon(f, request)); assertEquals(3L, phase(f, request.identity.operation))
                val row = checkNotNull(f.ordinary.read(config.providerId).record)
                assertTrue(f.put(config, null, row.revision) is ProviderResult.Durable)
                success(abandon(f, request)); f.reopen(); success(abandon(f, request))
                f.vault.query { db -> db.prepare("SELECT ordinaryReferenceReceipt,terminalResult FROM secret_operations").use {
                    assertTrue(it.step()); assertTrue(it.isNull(0)); assertEquals(3L, it.getLong(1))
                } }
            }
        }
    }

    @Test fun activeGenerationRefusesInactiveCleanupWithoutDeletingKey() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config); success(f.reconcile(request)); val key = f.vault.generationKey()
                failure(VaultJournalFailure.UnsupportedState, abandon(f, request))
                assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
                assertEquals(4L, phase(f, request.identity.operation))
            }
        }
    }

    @Test fun wrongStoreCannotProveAbsenceAndUnknownEpochOperationAreRefused() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                f.commit(request, config); val key = f.vault.generationKey()
                f.withOtherStore { other ->
                    assertNull(other.read(config.providerId).record)
                    failure(VaultJournalFailure.Conflict, f.owner.abandonProvider(request.identity.epoch, request.identity.operation, other))
                    failure(VaultJournalFailure.Conflict, f.owner.reconcileProvider(request.identity.epoch, request.identity.operation, other))
                }
                failure(VaultJournalFailure.Expired, f.owner.abandonProvider(UUID.randomUUID(), request.identity.operation, f.ordinary))
                failure(VaultJournalFailure.Invalid, f.owner.abandonProvider(request.identity.epoch, UUID.randomUUID(), f.ordinary))
                assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
            }
        }
    }

    @Test fun cancellingReplacementStagePreservesExistingActiveGeneration() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { first ->
                f.commit(first, config); val active = success(f.reconcile(first)); val key = f.vault.generationKey()
                val ordinary = checkNotNull(f.ordinary.read(config.providerId).record)
                f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()),
                    expectedBinding = ordinary.revision, expectedSecret = 1).use { next ->
                    success(f.vault.stage(next)); success(abandon(f, next))
                    assertEquals(6L, phase(f, next.identity.operation)); assertEquals(4L, phase(f, first.identity.operation))
                    assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
                    assertEquals(active.context.generation, checkNotNull(f.ordinary.read(config.providerId).record).reference!!.generation)
                    assertEquals(active.proof, success(f.reconcile(first)).proof)
                }
            }
        }
    }

    @Test fun cleanupCommitCutsResumeExactFencedGeneration() = runBlocking {
        for (cut in listOf(VaultJournalStep.BeforeProviderAbandonFenceCommit, VaultJournalStep.ProviderAbandonFenced,
            VaultJournalStep.ProviderAbandonKeyDeleted, VaultJournalStep.ProviderAbandonFilesRemoved,
            VaultJournalStep.BeforeProviderAbandonCommit, VaultJournalStep.ProviderAbandonCommitted)) fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                success(f.vault.stage(request)); val record = f.vault.record()
                VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException() }
                failure(VaultJournalFailure.OutcomeUnknown, abandon(f, request)); VaultJournalProbe.callback = null
                f.reopen(); success(abandon(f, request)); assertEquals(6L, phase(f, request.identity.operation)); assertFalse(record.exists())
                val revision = success(f.owner.status()).revision
                success(abandon(f, request)); assertEquals(revision, success(f.owner.status()).revision)
            }
        }
    }

    @Test fun hostileFileCleanupStaysFencedAndDoesNotDeleteUnknownMaterial() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                success(f.vault.stage(request))
                val unexpected = File(checkNotNull(f.vault.record().parentFile), "unapproved").apply { writeBytes(byteArrayOf(91)) }
                failure(VaultJournalFailure.RecoveryRequired, abandon(f, request))
                assertEquals(5L, phase(f, request.identity.operation)); assertArrayEquals(byteArrayOf(91), unexpected.readBytes())
                assertTrue(unexpected.delete()); success(abandon(f, request))
            }
        }
    }

    @Test fun missingKeyStillAllowsExplicitProvenUnusedCleanup() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                success(f.vault.stage(request))
                assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(f.vault.generationKey()) is VaultCryptoResult.Success)
                success(abandon(f, request)); assertEquals(6L, phase(f, request.identity.operation))
            }
        }
    }

    @Test fun revisionExhaustionRefusesBeforeAnyFenceOrKeyDeletion() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                success(f.vault.stage(request)); val key = f.vault.generationKey()
                f.vault.mutate("UPDATE vault_meta SET revision=9223372036854775806")
                failure(VaultJournalFailure.BudgetExceeded, abandon(f, request)); assertEquals(2L, phase(f, request.identity.operation))
                assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
            }
        }
    }

    @Test fun admittedCancellationKeepsOrdinaryGuardUntilCleanupFinishes() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                val staged = success(f.vault.stage(request)); val status = f.ordinary.status()
                val competing = ProviderCommand(status.generation, status.epoch, UUID.randomUUID(), 0,
                    ProviderMutation.Put(config, handle(staged)))
                val reached = CountDownLatch(1); val release = CountDownLatch(1)
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.ProviderAbandonFenced) {
                    reached.countDown(); check(release.await(10, TimeUnit.SECONDS))
                } }
                val job = launch(Dispatchers.IO) { abandon(f, request) }
                try {
                    assertTrue(reached.await(10, TimeUnit.SECONDS)); assertEquals(ProviderResult.Busy, f.ordinary.change(competing)); job.cancel()
                } finally { release.countDown() }
                job.join(); VaultJournalProbe.callback = null
                assertEquals(6L, phase(f, request.identity.operation)); assertNull(f.ordinary.read(config.providerId).record)
            }
        }
    }

    @Test fun preAdmissionCancellationLeavesStagedMaterialIntact() = runBlocking {
        fixture { f ->
            val config = f.configuration()
            f.request(config).use { request ->
                success(f.vault.stage(request)); val bytes = f.vault.record().readBytes()
                val job = launch { cancel(); try { abandon(f, request); fail("Cancelled admission ran") } catch (_: CancellationException) { } }
                job.join(); assertEquals(2L, phase(f, request.identity.operation)); assertArrayEquals(bytes, f.vault.record().readBytes())
            }
        }
    }
}
