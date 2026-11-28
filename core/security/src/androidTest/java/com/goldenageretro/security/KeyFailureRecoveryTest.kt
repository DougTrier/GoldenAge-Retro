/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.persistence.ProviderResult
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import com.goldenageretro.security.VaultRevisionFixtures.activate
import com.goldenageretro.security.VaultRevisionFixtures.rows
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Real missing/time-restricted keys and corrupt records; none represent physical permanent invalidation. */
class KeyFailureRecoveryTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); withTimeout(60_000) { action(f) }; passed = true } finally { f.finish(passed) }
    }
    private fun arm(step: VaultJournalStep) {
        VaultJournalProbe.callback = { reached, _ -> if (reached == step) throw IOException("synthetic key recovery cut") }
    }
    private fun material(f: ProviderActivationFixture, ref: ProviderCredentialReference): Pair<GenerationKey, File> = f.vault.query { db ->
        db.prepare("SELECT keyId,recordId FROM secret_generations WHERE generation=?").use {
            it.bindBlob(1, VaultSql.bytes(ref.generation)); check(it.step())
            GenerationKey(VaultSql.id(it.getBlob(0))) to File(f.vault.directory, "records/${VaultSql.id(it.getBlob(1))}.record/envelope.bin")
        }
    }
    private fun loseAes(f: ProviderActivationFixture, ref: ProviderCredentialReference) {
        assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(material(f, ref).first) is VaultCryptoResult.Success)
    }
    private suspend fun ordinary(f: ProviderActivationFixture, provider: UUID): String {
        val row = checkNotNull(f.ordinary.read(provider).record); val proof = row.proof
        return listOf(row.configuration.encode().contentToString(), row.revision, row.reference?.vault,
            row.reference?.generation, row.reference?.secretRevision, proof?.storeGeneration, proof?.operation,
            proof?.revision, proof?.expectedRevision).joinToString("|")
    }
    private suspend fun use(f: ProviderActivationFixture, provider: UUID, ref: ProviderCredentialReference) {
        success(f.owner.withProviderSecret(f.ordinary, provider, ref) { _, bytes ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
        })
    }
    private fun expireMac(f: ProviderActivationFixture, key: EpochKey, future: Boolean = false) {
        assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(key) is VaultCryptoResult.Success)
        val generator = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore")
        val builder = KeyGenParameterSpec.Builder(key.alias, KeyProperties.PURPOSE_SIGN).setKeySize(256)
        if (future) builder.setKeyValidityStart(Date(Long.MAX_VALUE / 2)) else builder.setKeyValidityForOriginationEnd(Date(1))
        generator.init(builder.build()); generator.generateKey()
    }

    @Test fun unusableMacCannotReportHealthyAdmissionOrAuthorizeMissingKeyRecovery() = runBlocking {
        for (future in listOf(false, true)) fixture { f ->
            val config = f.configuration(enabled = true); val ref = activate(f, config)
            val current = success(f.owner.status()).epoch; val mac = f.vault.epochKey(); val ordinary = ordinary(f, config.providerId)
            expireMac(f, mac, future); val before = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, f.owner.status())
            failure(VaultJournalFailure.RecoveryRequired, f.owner.rotateAdmissionEpoch(current))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.restoreAdmissionAfterKeyLoss(current))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.inspectAdmissionRecovery()); assertEquals(before, rows(f))
            f.vault.closeOwner(); failure(VaultJournalFailure.RecoveryRequired, f.vault.open())
            success(f.vault.open(recovery = true)); assertEquals(before, rows(f))
            assertEquals(ordinary, ordinary(f, config.providerId)); use(f, config.providerId, ref)
            assertTrue(java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(mac.alias))
        }
    }

    @Test fun unusableInitialKeyCannotCompleteBootstrapOrBecomeMissingRepair() = runBlocking {
        VaultJournalFixture().use { f ->
            // Normal opening no longer bootstraps a v1 layout, so the interrupted legacy state
            // is written as data rather than produced by interrupting an open.
            f.createLegacyVault(VaultJournalFixture.LegacyStage.RowsWithKey)
            val key = f.epochKey(); assertTrue(KeystoreRequestMac(f.context).deleteRetired(key) is VaultCryptoResult.Success)
            val generator = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(key.alias, KeyProperties.PURPOSE_SIGN).setKeySize(256)
                .setKeyValidityForOriginationEnd(Date(1)).build()); generator.generateKey()
            failure(VaultJournalFailure.RecoveryRequired, f.open()); val owner = success(f.open(bootstrapRecovery = true))
            val observed = success(owner.inspectBootstrapRecovery())
            failure(VaultJournalFailure.RecoveryRequired, owner.repairBootstrap(observed.epoch))
            val retained = success(owner.inspectBootstrapRecovery()); assertEquals(observed.epoch, retained.epoch)
            assertEquals(observed.revision, retained.revision); assertEquals(key.id, f.epochKey().id)
        }
    }

    @Test fun unusableSuccessorCannotBeAdmittedOrClassifiedAsMissing() = runBlocking {
        fixture { f -> val epoch = success(f.owner.status()).epoch
            arm(VaultJournalStep.EpochReserved); failure(VaultJournalFailure.OutcomeUnknown, f.owner.rotateAdmissionEpoch(epoch))
            VaultJournalProbe.callback = null
            val candidate = checkNotNull(success(f.owner.inspectEpochPreparation()).candidate)
            val key = f.vault.query { db -> db.prepare("SELECT keyId FROM admission_epochs WHERE state=1").use {
                check(it.step()); EpochKey(VaultSql.id(it.getBlob(0)))
            } }
            expireMac(f, key); val before = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, f.owner.rotateAdmissionEpoch(epoch))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.repairEpochPreparation(epoch, candidate))
            assertEquals(before, rows(f)); assertEquals(epoch, success(f.owner.status()).epoch)
        }
    }

    @Test fun missingActiveAesPreservesDesiredStateUntilExplicitReplacement() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = activate(f, config)
            val neighbor = f.configuration(enabled = true); val neighborRef = activate(f, neighbor)
            val neighborBefore = ordinary(f, neighbor.providerId); val old = material(f, ref); val bytes = old.second.readBytes()
            loseAes(f, ref); val before = rows(f); val desired = ordinary(f, config.providerId)
            failure(VaultJournalFailure.ReauthenticationRequired, f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { _, _ ->
                fail("Missing AES must never invoke the consumer")
            })
            assertEquals(before, rows(f)); assertEquals(desired, ordinary(f, config.providerId)); assertArrayEquals(bytes, old.second.readBytes())
            f.reopen(); val replacement = activate(f, config, ref)
            assertEquals(2L, replacement.secretRevision); assertNotEquals(ref.generation, replacement.generation)
            assertNotEquals(old.first.id, material(f, replacement).first.id)
            failure(VaultJournalFailure.Revoked, f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { _, _ -> fail("Old generation") })
            success(f.owner.retireReplacedProvider(ref.generation, f.ordinary)); assertFalse(old.second.exists())
            use(f, config.providerId, replacement); use(f, neighbor.providerId, neighborRef)
            assertEquals(neighborBefore, ordinary(f, neighbor.providerId))
        }
    }

    @Test fun corruptActiveRecordCanBeExplicitlyReplacedWithoutAuthenticatingOldBytes() = runBlocking {
        fixture { f -> val config = f.configuration(enabled = true); val ref = activate(f, config); val old = material(f, ref)
            val bytes = old.second.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            android.system.Os.chmod(old.second.path, 384); old.second.writeBytes(bytes); android.system.Os.chmod(old.second.path, 256)
            val desired = ordinary(f, config.providerId); val before = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { _, _ -> fail("Corrupt plaintext") })
            assertEquals(before, rows(f)); assertEquals(desired, ordinary(f, config.providerId))
            val next = activate(f, config, ref); success(f.owner.retireReplacedProvider(ref.generation, f.ordinary))
            assertFalse(old.second.exists()); use(f, config.providerId, next)
        }
    }

    @Test fun simultaneousMacAndAesLossRestoresAdmissionBeforeExplicitReentry() = runBlocking {
        fixture { f -> val config = f.configuration(enabled = true); val ref = activate(f, config)
            val epoch = success(f.owner.status()).epoch; val desired = ordinary(f, config.providerId); loseAes(f, ref)
            assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(f.vault.epochKey()) is VaultCryptoResult.Success)
            f.vault.closeOwner(); success(f.vault.open(recovery = true))
            success(f.owner.restoreAdmissionAfterKeyLoss(epoch)); assertEquals(desired, ordinary(f, config.providerId))
            failure(VaultJournalFailure.ReauthenticationRequired, f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { _, _ -> fail("Missing AES") })
            val next = activate(f, config, ref); success(f.owner.retireReplacedProvider(ref.generation, f.ordinary))
            success(f.owner.retireAdmissionEpoch(f.ordinary)); use(f, config.providerId, next)
            assertEquals(2L, VaultRevisionFixtures.highWater(f, config.providerId))
        }
    }

    @Test fun missingAesForgetResumesEachLostReplyAndKeepsLaterReentry() = runBlocking {
        for (step in listOf(VaultJournalStep.BeforeForgetFenceCommit, VaultJournalStep.ForgetFenced,
            VaultJournalStep.ForgetOrdinaryCleared, VaultJournalStep.ForgetKeyDeleted, VaultJournalStep.ForgetFilesRemoved,
            VaultJournalStep.BeforeForgetCommit, VaultJournalStep.ForgetCommitted)) fixture { f ->
            val config = f.configuration(enabled = true); val ref = activate(f, config); loseAes(f, ref)
            val target = checkNotNull(success(f.owner.observeProviderForget(config.providerId, f.ordinary)))
            target.request(UUID.randomUUID()).use { request ->
                arm(step); failure(VaultJournalFailure.OutcomeUnknown, f.owner.forgetProvider(request, f.ordinary))
                VaultJournalProbe.callback = null; f.reopen(); success(f.owner.forgetProvider(request, f.ordinary))
                assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
                val next = activate(f, config, ref); val before = rows(f); val desired = ordinary(f, config.providerId)
                success(f.owner.forgetProvider(request, f.ordinary)); assertEquals(before, rows(f))
                assertEquals(desired, ordinary(f, config.providerId)); use(f, config.providerId, next)
            }
        }
    }

    @Test fun failedFreshStagingNeverClearsTheUnusableButDesiredOldReference() = runBlocking {
        fixture { f -> val config = f.configuration(enabled = true); val ref = activate(f, config); loseAes(f, ref)
            val row = checkNotNull(f.ordinary.read(config.providerId).record); val desired = ordinary(f, config.providerId)
            f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()),
                expectedBinding = row.revision, expectedSecret = ref.secretRevision).use { request ->
                arm(VaultJournalStep.BeforeStageCommit); failure(VaultJournalFailure.OutcomeUnknown, f.vault.stage(request))
                VaultJournalProbe.callback = null; assertEquals(desired, ordinary(f, config.providerId))
                success(f.owner.abandonReservation(request)); assertEquals(desired, ordinary(f, config.providerId))
                val next = activate(f, config, ref); use(f, config.providerId, next)
            }
        }
    }

    @Test fun newerOrdinaryConfigurationPreventsStaleRecoveryPublication() = runBlocking {
        fixture { f -> val config = f.configuration(enabled = true); val ref = activate(f, config); loseAes(f, ref)
            val row = checkNotNull(f.ordinary.read(config.providerId).record)
            f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()),
                expectedBinding = row.revision, expectedSecret = ref.secretRevision).use { request ->
                success(f.vault.stage(request))
                val edited = f.configuration(config.providerId, "Newer chosen source", true)
                assertTrue(f.put(edited, ref, row.revision) is ProviderResult.Durable)
                assertTrue(f.put(config, ref, row.revision, request.identity.operation) is ProviderResult.Conflict)
                val desired = ordinary(f, config.providerId)
                assertTrue(f.reconcile(request) is VaultJournalResult.Failure); assertEquals(desired, ordinary(f, config.providerId))
                success(f.owner.abandonProvider(request.identity.epoch, request.identity.operation, f.ordinary))
                val next = activate(f, edited, ref); use(f, edited.providerId, next)
            }
        }
    }

    @Test fun keyLossDoesNotLetCleanupSkipAnAlreadyOwnedPlaintextLease() = runBlocking {
        fixture { f -> val config = f.configuration(enabled = true); val ref = activate(f, config); val old = material(f, ref)
            val ready = CompletableDeferred<Unit>(); val draining = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            var held: ByteArray? = null
            val worker = launch { f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { _, bytes ->
                held = bytes; ready.complete(Unit)
                try { awaitCancellation() } finally { withContext(NonCancellable) {
                    draining.complete(Unit); release.await(); assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
                } }
            } }
            val next: ProviderCredentialReference
            try { ready.await(); loseAes(f, ref); next = activate(f, config, ref); draining.await()
                failure(VaultJournalFailure.Busy, f.owner.retireReplacedProvider(ref.generation, f.ordinary))
                assertTrue(old.second.exists()); use(f, config.providerId, next)
            } finally { release.complete(Unit); worker.join() }
            assertTrue(checkNotNull(held).all { it == 0.toByte() })
            success(f.owner.retireReplacedProvider(ref.generation, f.ordinary)); assertFalse(old.second.exists())
            use(f, config.providerId, next)
        }
    }
}
