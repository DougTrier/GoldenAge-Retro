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
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import com.goldenageretro.security.VaultRevisionFixtures.activate
import com.goldenageretro.security.VaultRevisionFixtures.rows
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Actual MAC loss may restore new admission, never erase pending intent or active AES authority. */
class AdmissionRestorationTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); withTimeout(60_000) { action(f) }; passed = true } finally { f.finish(passed) }
    }
    private fun cut(step: VaultJournalStep) {
        VaultJournalProbe.callback = { reached, _ -> if (reached == step) throw IOException("synthetic admission restoration cut") }
    }
    private fun key(f: ProviderActivationFixture, epoch: UUID): EpochKey = f.vault.query { db ->
        db.prepare("SELECT keyId FROM admission_epochs WHERE epoch=?").use {
            it.bindBlob(1, VaultSql.bytes(epoch)); check(it.step()); EpochKey(VaultSql.id(it.getBlob(0)))
        }
    }
    private suspend fun lose(f: ProviderActivationFixture, epoch: UUID) {
        assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(key(f, epoch)) is VaultCryptoResult.Success)
        f.vault.closeOwner(); failure(VaultJournalFailure.EpochKeyUnavailable, f.vault.open())
        success(f.vault.open(recovery = true))
    }
    private suspend fun prepare(f: ProviderActivationFixture, epoch: UUID,
        step: VaultJournalStep = VaultJournalStep.EpochReserved, normal: Boolean = false): UUID {
        cut(step)
        failure(VaultJournalFailure.OutcomeUnknown, if (normal) f.owner.rotateAdmissionEpoch(epoch)
            else f.owner.restoreAdmissionAfterKeyLoss(epoch))
        VaultJournalProbe.callback = null
        return checkNotNull(success(f.owner.inspectEpochPreparation()).candidate)
    }
    private suspend fun mutate(f: ProviderActivationFixture, sql: String) {
        f.vault.closeOwner(); f.vault.execute(sql); success(f.vault.open(recovery = true))
    }
    private suspend fun use(f: ProviderActivationFixture, provider: UUID, reference: ProviderCredentialReference) {
        success(f.owner.withProviderSecret(f.ordinary, provider, reference) { _, bytes ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
        })
    }

    @Test fun coldRestorationRetainsActiveSecretAndOrdinaryStateThroughReceiptRetirement() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val ref = activate(f, config)
            val ordinary = checkNotNull(f.ordinary.read(config.providerId).record); val record = f.vault.record(); val bytes = record.readBytes()
            val aes = f.vault.generationKey(); val old = success(f.owner.status()); val mac = key(f, old.epoch)
            lose(f, old.epoch); val before = rows(f)
            val restored = success(f.owner.restoreAdmissionAfterKeyLoss(old.epoch))
            assertEquals(old.vault, restored.vault); assertNotEquals(old.epoch, restored.epoch)
            assertEquals(old.revision + 2, restored.revision)
            for (table in listOf("secret_operations", "secret_generations", "secret_bindings", "provider_authority")) {
                assertEquals(before[table], rows(f)[table])
            }
            val retained = checkNotNull(f.ordinary.read(config.providerId).record)
            assertEquals(ordinary.revision, retained.revision); assertEquals(ordinary.reference, retained.reference)
            assertEquals(ordinary.proof, retained.proof); assertArrayEquals(ordinary.configuration.encode(), retained.configuration.encode())
            use(f, config.providerId, ref)
            failure(VaultJournalFailure.Expired, f.owner.restoreAdmissionAfterKeyLoss(old.epoch))
            assertEquals(1, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
            assertEquals(0L, f.vault.count("secret_operations")); assertEquals(1L, f.vault.count("secret_generations"))
            assertArrayEquals(bytes, record.readBytes()); assertTrue(KeystoreRecords(f.vault.context).inspect(aes) is VaultCryptoResult.Success)
            assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.vault.context).inspect(mac) as VaultCryptoResult.Failure).reason)
            use(f, config.providerId, ref); f.reopen(); use(f, config.providerId, ref)
            val next = f.configuration(enabled = true); use(f, next.providerId, activate(f, next))
        }
    }

    @Test fun pendingReservationMustBeResolvedBeforeAdmissionCanReturn() = runBlocking {
        fixture { f -> f.request(f.configuration()).use { request ->
            cut(VaultJournalStep.GenerationKeyCreated); failure(VaultJournalFailure.OutcomeUnknown, f.vault.stage(request))
            VaultJournalProbe.callback = null; lose(f, request.identity.epoch); val before = rows(f)
            failure(VaultJournalFailure.Busy, f.owner.restoreAdmissionAfterKeyLoss(request.identity.epoch)); assertEquals(before, rows(f))
            success(f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
            success(f.owner.restoreAdmissionAfterKeyLoss(request.identity.epoch))
            failure(VaultJournalFailure.Expired, f.vault.stage(request))
            assertEquals(1, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
            assertEquals(0L, f.vault.count("secret_generations")); assertEquals(0L, f.vault.count("secret_bindings"))
        } }
    }

    /**
     * INV-383 through the app's explicit recovery (`VaultRecoveryCoordinator.restoreAdmission`, the
     * step `ProviderCredentials.recover` runs). A saved draft is not pending work: recovery restores
     * admission around it and keeps it, including when an interrupted rotation left a never-admitted
     * successor to repair first. An unfinished draft save is different, and is still never discarded
     * by recovery: it reports Busy and changes nothing until it is resolved explicitly.
     */
    @Test fun explicitRecoveryRestoresAdmissionAroundASavedDraftAndKeepsIt() = runBlocking {
        for (interrupted in listOf(false, true)) fixture { f ->
            val draft = UUID.randomUUID(); val scope = "draft:recovery:base=1".toByteArray()
            val text = "kept passphrase".toByteArray()
            success(f.owner.bindProviderStore(f.ordinary)) // As the app's credential owner does on opening.
            f.vault.request(binding = draft, scope = scope, secret = text, purpose = SecretPurpose.SecretDraft,
                kind = SecretOperationKind.Draft).use { success(f.vault.stage(it)) }
            val epoch = success(f.owner.status()).epoch
            val unfinished = if (interrupted) null else f.vault.request(purpose = SecretPurpose.SecretDraft,
                kind = SecretOperationKind.Draft).use { request ->
                cut(VaultJournalStep.OperationReserved); failure(VaultJournalFailure.OutcomeUnknown, f.vault.stage(request))
                VaultJournalProbe.callback = null; request.identity.operation
            }
            if (interrupted) prepare(f, epoch, normal = true)
            lose(f, epoch)
            if (unfinished != null) {
                val before = rows(f)
                failure(VaultJournalFailure.Busy, VaultRecoveryCoordinator.restoreAdmission(f.owner, f.ordinary))
                assertEquals("an unfinished save is never discarded by recovery", before, rows(f))
                success(f.owner.abandonReservationAfterKeyLoss(epoch, unfinished))
            }
            val restored = success(VaultRecoveryCoordinator.restoreAdmission(f.owner, f.ordinary))
            assertNotEquals(epoch, restored.epoch)
            assertNull(success(f.owner.inspectEpochPreparation()).candidate)
            suspend fun read(): ByteArray? {
                var seen: ByteArray? = null
                success(f.owner.withSecretDraft(draft, scope) { seen = it.copyOf() })
                return seen
            }
            assertArrayEquals("the saved draft survives recovery", text, read())
            assertFalse(success(f.owner.retireAdmissionEpoch(f.ordinary)).more)
            assertArrayEquals(text, read())
            f.reopen()
            assertArrayEquals("and a restart", text, read())
        }
    }

    @Test fun originalOrdinaryCommitMustActivateBeforeRestoration() = runBlocking {
        for (referenced in listOf(false, true)) fixture { f ->
            val config = f.configuration(enabled = true); f.request(config).use { request ->
                val staged = f.commit(request, config)
                if (referenced) {
                    cut(VaultJournalStep.BeforeActivationCommit); failure(VaultJournalFailure.OutcomeUnknown, f.reconcile(request))
                    VaultJournalProbe.callback = null
                }
                lose(f, request.identity.epoch); val before = rows(f)
                failure(VaultJournalFailure.Busy, f.owner.restoreAdmissionAfterKeyLoss(request.identity.epoch)); assertEquals(before, rows(f))
                success(f.owner.reconcileProviderAfterKeyLoss(request.identity.epoch, request.identity.operation, f.ordinary))
                success(f.owner.restoreAdmissionAfterKeyLoss(request.identity.epoch)); success(f.owner.retireAdmissionEpoch(f.ordinary))
                use(f, config.providerId, ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision))
                failure(VaultJournalFailure.Expired, f.vault.stage(request))
            }
        }
    }

    @Test fun healthyCurrentAndStaleTargetsCannotInvokeRecovery() = runBlocking {
        fixture { f -> val epoch = success(f.owner.status()).epoch; val before = rows(f)
            failure(VaultJournalFailure.Conflict, f.owner.restoreAdmissionAfterKeyLoss(epoch))
            failure(VaultJournalFailure.Conflict, f.owner.repairEpochPreparationAfterKeyLoss(epoch, UUID.randomUUID()))
            assertEquals(before, rows(f)); lose(f, epoch); val lost = rows(f)
            failure(VaultJournalFailure.Expired, f.owner.restoreAdmissionAfterKeyLoss(UUID.randomUUID()))
            failure(VaultJournalFailure.Expired, f.owner.repairEpochPreparationAfterKeyLoss(UUID.randomUUID(), epoch))
            failure(VaultJournalFailure.Invalid, f.owner.repairEpochPreparationAfterKeyLoss(epoch, epoch))
            assertEquals(VaultEpochRepair.NoPreparation, success(f.owner.repairEpochPreparationAfterKeyLoss(epoch, UUID.randomUUID())))
            assertEquals(lost, rows(f))
        }
    }

    @Test fun unsupportedCurrentAliasIsNotProofOfLoss() = runBlocking {
        fixture { f -> val epoch = success(f.owner.status()).epoch; val mac = key(f, epoch); lose(f, epoch)
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(mac.alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generator.generateKey(); val before = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, f.owner.restoreAdmissionAfterKeyLoss(epoch))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.repairEpochPreparationAfterKeyLoss(epoch, UUID.randomUUID()))
            assertEquals(before, rows(f))
        }
    }

    @Test fun lostSuccessorRequiresExactRepairAndNeverReusesItsIdentity() = runBlocking {
        fixture { f -> val epoch = success(f.owner.status()).epoch; lose(f, epoch)
            val seen = mutableSetOf<UUID>(); var ordinal = 1L
            repeat(3) {
                val candidate = prepare(f, epoch); val reserved = key(f, candidate)
                assertTrue(seen.add(candidate)); assertTrue(seen.add(reserved.id)); val before = rows(f)
                failure(VaultJournalFailure.EpochKeyUnavailable, f.owner.restoreAdmissionAfterKeyLoss(epoch))
                failure(VaultJournalFailure.Conflict, f.owner.repairEpochPreparationAfterKeyLoss(epoch, UUID.randomUUID()))
                assertEquals(before, rows(f))
                val nextOrdinal = VaultRevisionFixtures.scalar(f, "SELECT nextOrdinal FROM vault_meta")
                assertTrue(nextOrdinal > ordinal); ordinal = nextOrdinal
                assertEquals(VaultEpochRepair.Repaired, success(f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate)))
                assertEquals(nextOrdinal, VaultRevisionFixtures.scalar(f, "SELECT nextOrdinal FROM vault_meta"))
                assertEquals(0L, VaultRevisionFixtures.scalar(f, "SELECT retiredThrough FROM vault_meta"))
                assertEquals(1L, f.vault.count("admission_epochs"))
                assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.vault.context).inspect(reserved) as VaultCryptoResult.Failure).reason)
            }
            assertNotEquals(epoch, success(f.owner.restoreAdmissionAfterKeyLoss(epoch)).epoch)
        }
    }

    @Test fun healthySuccessorResumesSameAliasWithOneRevisionRemaining() = runBlocking {
        fixture { f -> val epoch = success(f.owner.status()).epoch; lose(f, epoch)
            val candidate = prepare(f, epoch, VaultJournalStep.RotationKeyReady); val reserved = key(f, candidate)
            mutate(f, "UPDATE vault_meta SET revision=${Long.MAX_VALUE - 1}"); val before = rows(f)
            assertEquals(VaultEpochRepair.ReadyToResume, success(f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate)))
            assertEquals(before, rows(f)); val restored = success(f.owner.restoreAdmissionAfterKeyLoss(epoch))
            assertEquals(candidate, restored.epoch); assertEquals(Long.MAX_VALUE, restored.revision); assertEquals(reserved.id, key(f, candidate).id)
        }
    }

    @Test fun normalPreparationCanRecoverAfterCurrentKeyIsSubsequentlyLost() = runBlocking {
        for (healthy in listOf(false, true)) fixture { f -> val epoch = success(f.owner.status()).epoch
            val candidate = prepare(f, epoch, if (healthy) VaultJournalStep.RotationKeyReady else VaultJournalStep.EpochReserved, normal = true)
            lose(f, epoch); val before = rows(f)
            failure(VaultJournalFailure.EpochKeyUnavailable, f.owner.rotateAdmissionEpoch(epoch))
            failure(VaultJournalFailure.EpochKeyUnavailable, f.owner.repairEpochPreparation(epoch, candidate)); assertEquals(before, rows(f))
            val result = success(f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate))
            assertEquals(if (healthy) VaultEpochRepair.ReadyToResume else VaultEpochRepair.Repaired, result)
            val restored = success(f.owner.restoreAdmissionAfterKeyLoss(epoch))
            if (healthy) assertEquals(candidate, restored.epoch) else assertNotEquals(candidate, restored.epoch)
        }
    }

    @Test fun everyRepairFaultResumesOnlyTheKnownSuccessor() = runBlocking {
        for (step in listOf(VaultJournalStep.BeforeEpochRepairFenceCommit, VaultJournalStep.EpochRepairFenced,
            VaultJournalStep.EpochRepairKeyDeleted, VaultJournalStep.BeforeEpochRepairCommit, VaultJournalStep.EpochRepairCommitted)) {
            fixture { f -> val epoch = success(f.owner.status()).epoch; lose(f, epoch); val candidate = prepare(f, epoch)
                cut(step); failure(VaultJournalFailure.OutcomeUnknown, f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate))
                VaultJournalProbe.callback = null; f.vault.closeOwner(); success(f.vault.open(recovery = true))
                val inspection = success(f.owner.inspectEpochPreparation())
                if (inspection.repairing) failure(VaultJournalFailure.Busy, f.owner.restoreAdmissionAfterKeyLoss(epoch))
                assertEquals(if (step == VaultJournalStep.EpochRepairCommitted) VaultEpochRepair.NoPreparation else VaultEpochRepair.Repaired,
                    success(f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate)))
                assertEquals(epoch, success(f.owner.inspectAdmissionRecovery()).epoch)
                assertNotEquals(candidate, success(f.owner.restoreAdmissionAfterKeyLoss(epoch)).epoch)
            }
        }
    }

    @Test fun everyRestorationFaultRetainsAtomicEpochAuthorityAndLostReply() = runBlocking {
        for (step in listOf(VaultJournalStep.BeforeEpochReservationCommit, VaultJournalStep.EpochReserved,
            VaultJournalStep.RotationKeyReady, VaultJournalStep.BeforeEpochFenceCommit, VaultJournalStep.EpochFenced)) {
            fixture { f -> val epoch = success(f.owner.status()).epoch; lose(f, epoch)
                cut(step); failure(VaultJournalFailure.OutcomeUnknown, f.owner.restoreAdmissionAfterKeyLoss(epoch))
                VaultJournalProbe.callback = null; f.vault.closeOwner(); success(f.vault.open(recovery = true))
                if (step == VaultJournalStep.EpochFenced) {
                    val restored = success(f.owner.status()); assertNotEquals(epoch, restored.epoch)
                    failure(VaultJournalFailure.Expired, f.owner.restoreAdmissionAfterKeyLoss(epoch))
                    val replay = success(f.owner.status())
                    assertEquals(restored.vault, replay.vault); assertEquals(restored.epoch, replay.epoch)
                    assertEquals(restored.revision, replay.revision)
                } else {
                    assertEquals(epoch, success(f.owner.inspectAdmissionRecovery()).epoch)
                    if (step == VaultJournalStep.EpochReserved) {
                        val candidate = checkNotNull(success(f.owner.inspectEpochPreparation()).candidate)
                        success(f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate))
                    }
                    success(f.owner.restoreAdmissionAfterKeyLoss(epoch))
                }
                success(f.owner.retireAdmissionEpoch()); f.vault.request().use { success(f.vault.stage(it)) }
            }
        }
    }

    @Test fun repeatedCurrentLossMustFinishPriorRetirement() = runBlocking {
        fixture { f -> val config = f.configuration(enabled = true); val ref = activate(f, config)
            val first = success(f.owner.status()).epoch; lose(f, first)
            val second = success(f.owner.restoreAdmissionAfterKeyLoss(first)).epoch; lose(f, second); val before = rows(f)
            failure(VaultJournalFailure.Busy, f.owner.restoreAdmissionAfterKeyLoss(second)); assertEquals(before, rows(f))
            use(f, config.providerId, ref); success(f.owner.retireAdmissionEpoch(f.ordinary))
            val third = success(f.owner.restoreAdmissionAfterKeyLoss(second)).epoch
            assertNotEquals(second, third); use(f, config.providerId, ref)
        }
    }

    @Test fun exhaustedCountersRefuseBeforeReservationOrFence() = runBlocking {
        for (sql in listOf("revision=${Long.MAX_VALUE}", "revision=${Long.MAX_VALUE - 1}", "nextOrdinal=${Long.MAX_VALUE}")) {
            fixture { f -> val epoch = success(f.owner.status()).epoch; lose(f, epoch); mutate(f, "UPDATE vault_meta SET $sql")
                val before = rows(f); failure(VaultJournalFailure.BudgetExceeded, f.owner.restoreAdmissionAfterKeyLoss(epoch))
                assertEquals(before, rows(f))
            }
        }
        fixture { f -> val epoch = success(f.owner.status()).epoch; lose(f, epoch)
            prepare(f, epoch, VaultJournalStep.RotationKeyReady); mutate(f, "UPDATE vault_meta SET revision=${Long.MAX_VALUE}")
            val before = rows(f); failure(VaultJournalFailure.BudgetExceeded, f.owner.restoreAdmissionAfterKeyLoss(epoch))
            assertEquals(before, rows(f))
        }
    }

    @Test fun missingSuccessorCannotBeFencedWithoutTwoRevisions() = runBlocking {
        fixture { f -> val epoch = success(f.owner.status()).epoch; lose(f, epoch); val candidate = prepare(f, epoch)
            mutate(f, "UPDATE vault_meta SET revision=${Long.MAX_VALUE - 1}"); val before = rows(f)
            failure(VaultJournalFailure.BudgetExceeded, f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate))
            assertEquals(before, rows(f)); assertFalse(success(f.owner.inspectEpochPreparation()).repairing)
        }
    }

    @Test fun fractionalMetadataCannotAuthorizeRestorationOrRepair() = runBlocking {
        for (field in listOf("revision", "nextOrdinal", "retiredThrough")) fixture { f ->
            val epoch = success(f.owner.status()).epoch; lose(f, epoch); val candidate = prepare(f, epoch)
            mutate(f, "UPDATE vault_meta SET $field=$field+0.5"); val before = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, f.owner.restoreAdmissionAfterKeyLoss(epoch))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate))
            assertEquals(before, rows(f))
        }
    }

    @Test fun fractionalOrReversedSuccessorOrdinalIsNotAdmittedOrDeleted() = runBlocking {
        for (ordinal in listOf("ordinal+0.5", "0", "99")) fixture { f ->
            val epoch = success(f.owner.status()).epoch; lose(f, epoch); val candidate = prepare(f, epoch, VaultJournalStep.RotationKeyReady)
            mutate(f, "UPDATE admission_epochs SET ordinal=$ordinal WHERE state=1"); val before = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, f.owner.restoreAdmissionAfterKeyLoss(epoch))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate))
            assertEquals(before, rows(f)); assertTrue(KeystoreRequestMac(f.vault.context).inspect(key(f, candidate)) is VaultCryptoResult.Success)
        }
    }

    @Test fun receiptUnderNeverAdmittedSuccessorIsNotSilentlyAccepted() = runBlocking {
        fixture { f -> activate(f, f.configuration()); val epoch = success(f.owner.status()).epoch; lose(f, epoch)
            val candidate = prepare(f, epoch, VaultJournalStep.RotationKeyReady)
            mutate(f, "UPDATE secret_operations SET epoch=(SELECT epoch FROM admission_epochs WHERE state=1)")
            val before = rows(f); failure(VaultJournalFailure.RecoveryRequired, f.owner.restoreAdmissionAfterKeyLoss(epoch))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate))
            assertEquals(before, rows(f))
        }
    }

    @Test fun activeLeaseSurvivesRestorationAndReceiptDetachment() = runBlocking {
        fixture { f -> val config = f.configuration(enabled = true); val ref = activate(f, config)
            val epoch = success(f.owner.status()).epoch
            assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(key(f, epoch)) is VaultCryptoResult.Success)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val lease = async { f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { _, bytes ->
                entered.complete(Unit); release.await(); assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
            } }
            entered.await()
            try { success(f.owner.restoreAdmissionAfterKeyLoss(epoch)); success(f.owner.retireAdmissionEpoch(f.ordinary)); assertTrue(lease.isActive) }
            finally { release.complete(Unit) }
            success(lease.await()); use(f, config.providerId, ref)
        }
    }

    @Test fun restoredEpochRetiresActiveReceiptsInBoundedBatches() = runBlocking {
        fixture { f ->
            val active = (1..33).map { val config = f.configuration(enabled = true); config to activate(f, config) }
            val epoch = success(f.owner.status()).epoch; lose(f, epoch); success(f.owner.restoreAdmissionAfterKeyLoss(epoch))
            val first = success(f.owner.retireAdmissionEpoch(f.ordinary))
            assertEquals(32, first.removedReceipts); assertTrue(first.more); assertEquals(1L, f.vault.count("secret_operations"))
            f.reopen(); val last = success(f.owner.retireAdmissionEpoch(f.ordinary))
            assertEquals(1, last.removedReceipts); assertFalse(last.more); assertEquals(33L, f.vault.count("secret_generations"))
            for ((config, ref) in active) use(f, config.providerId, ref)
        }
    }

    @Test fun fencedForgetMustCompleteAndItsProofSurvivesRestoration() = runBlocking {
        fixture { f -> val config = f.configuration(enabled = true); val ref = activate(f, config)
            val target = checkNotNull(success(f.owner.observeProviderForget(config.providerId, f.ordinary)))
            target.request(UUID.randomUUID()).use { request ->
                cut(VaultJournalStep.ForgetFenced); failure(VaultJournalFailure.OutcomeUnknown, f.owner.forgetProvider(request, f.ordinary))
                VaultJournalProbe.callback = null; lose(f, request.identity.epoch); val before = rows(f)
                failure(VaultJournalFailure.Busy, f.owner.restoreAdmissionAfterKeyLoss(request.identity.epoch)); assertEquals(before, rows(f))
                success(f.owner.resumeProviderForget(request.identity.epoch, request.identity.operation, f.ordinary))
                val ordinary = checkNotNull(f.ordinary.read(config.providerId).record)
                success(f.owner.restoreAdmissionAfterKeyLoss(request.identity.epoch)); success(f.owner.retireAdmissionEpoch(f.ordinary))
                assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
                assertArrayEquals(ordinary.configuration.encode(), checkNotNull(f.ordinary.read(config.providerId).record).configuration.encode())
                val next = activate(f, config, ref)
                assertEquals(ref.secretRevision + 1, next.secretRevision); use(f, config.providerId, next)
            }
        }
    }

    @Test fun unsupportedSuccessorCannotBeDeletedOrAdmitted() = runBlocking {
        fixture { f -> val epoch = success(f.owner.status()).epoch; lose(f, epoch); val candidate = prepare(f, epoch)
            val reserved = key(f, candidate)
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(reserved.alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generator.generateKey(); val before = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, f.owner.restoreAdmissionAfterKeyLoss(epoch))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate))
            assertEquals(before, rows(f)); assertTrue(java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(reserved.alias))
        }
    }

    @Test fun repairRejectsPendingWorkEvenWithAnOtherwiseValidSuccessor() = runBlocking {
        fixture { f -> activate(f, f.configuration()); val epoch = success(f.owner.status()).epoch; lose(f, epoch)
            val candidate = prepare(f, epoch); mutate(f, "UPDATE secret_operations SET terminalResult=NULL")
            val before = rows(f)
            failure(VaultJournalFailure.Busy, f.owner.restoreAdmissionAfterKeyLoss(epoch))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.repairEpochPreparationAfterKeyLoss(epoch, candidate))
            assertEquals(before, rows(f))
        }
    }

    @Test fun cancellationBeforeAdmissionIsInertButAdmittedRestorationFinishes() = runBlocking {
        fixture { f -> val epoch = success(f.owner.status()).epoch; lose(f, epoch); val before = rows(f); var cancelled = false
            launch { cancel(); try { f.owner.restoreAdmissionAfterKeyLoss(epoch) } catch (_: CancellationException) { cancelled = true } }.join()
            assertTrue(cancelled); assertEquals(before, rows(f))
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.EpochReserved) {
                entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
            } }
            val worker = launch(Dispatchers.IO) { f.owner.restoreAdmissionAfterKeyLoss(epoch) }
            try { assertTrue(entered.await(10, TimeUnit.SECONDS)); worker.cancel()
                failure(VaultJournalFailure.Busy, f.owner.restoreAdmissionAfterKeyLoss(epoch))
            } finally { release.countDown(); worker.join(); VaultJournalProbe.callback = null }
            assertNotEquals(epoch, success(f.owner.status()).epoch); assertNull(success(f.owner.inspectEpochPreparation()).candidate)
        }
    }
}
