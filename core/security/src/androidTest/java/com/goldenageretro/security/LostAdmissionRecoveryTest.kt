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
import com.goldenageretro.persistence.*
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

/** Lost request equality never substitutes for original ordinary intent or authenticated AES scope. */
class LostAdmissionRecoveryTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); withTimeout(60_000) { action(f) }; passed = true } finally { f.finish(passed) }
    }
    private fun cut(step: VaultJournalStep) {
        VaultJournalProbe.callback = { reached, _ -> if (reached == step) throw IOException("synthetic lost-admission cut") }
    }
    private suspend fun lose(f: ProviderActivationFixture): EpochKey {
        val key = f.vault.epochKey()
        assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(key) is VaultCryptoResult.Success)
        f.vault.closeOwner(); failure(VaultJournalFailure.EpochKeyUnavailable, f.vault.open())
        success(f.vault.open(recovery = true)); return key
    }
    private suspend fun recover(f: ProviderActivationFixture, request: SecretRequest) =
        f.owner.reconcileProviderAfterKeyLoss(request.identity.epoch, request.identity.operation, f.ordinary)
    private suspend fun discard(f: ProviderActivationFixture, request: SecretRequest) =
        f.owner.abandonProviderAfterKeyLoss(request.identity.epoch, request.identity.operation, f.ordinary)
    private suspend fun reserve(f: ProviderActivationFixture, request: SecretRequest, step: VaultJournalStep = VaultJournalStep.OperationReserved) {
        cut(step); failure(VaultJournalFailure.OutcomeUnknown, f.vault.stage(request)); VaultJournalProbe.callback = null
    }
    private suspend fun use(f: ProviderActivationFixture, provider: UUID, reference: ProviderCredentialReference) {
        success(f.owner.withProviderSecret(f.ordinary, provider, reference) { _, bytes ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
        })
    }

    @Test fun coldInspectionPreservesRowsAndDoesNotReopenAdmission() = runBlocking {
        fixture { f -> f.request(f.configuration()).use { request ->
            reserve(f, request); val key = lose(f); val before = rows(f)
            val observed = success(f.owner.inspectAdmissionRecovery())
            assertEquals(request.identity.vault, observed.vault); assertEquals(request.identity.epoch, observed.epoch)
            assertEquals(1, observed.pending.size); assertEquals(request.identity.operation, observed.pending.single().operation)
            assertEquals(VaultSql.RESERVED, observed.pending.single().phase); assertEquals(before, rows(f))
            assertEquals("VaultAdmissionRecovery", observed.toString()); assertEquals("VaultPendingRecovery", observed.pending.single().toString())
            failure(VaultJournalFailure.EpochKeyUnavailable, f.vault.stage(request))
            assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.vault.context).inspect(key) as VaultCryptoResult.Failure).reason)
        } }
    }

    @Test fun healthyKeyAndStaleEpochRefuseEveryRecoveryAction() = runBlocking {
        fixture { f -> f.request(f.configuration()).use { request ->
            reserve(f, request); val before = rows(f)
            failure(VaultJournalFailure.Conflict, f.owner.inspectAdmissionRecovery())
            failure(VaultJournalFailure.Conflict, f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
            failure(VaultJournalFailure.Conflict, recover(f, request)); failure(VaultJournalFailure.Conflict, discard(f, request))
            assertEquals(before, rows(f)); lose(f); val lost = rows(f)
            failure(VaultJournalFailure.Expired, f.owner.abandonReservationAfterKeyLoss(UUID.randomUUID(), request.identity.operation))
            failure(VaultJournalFailure.Expired, f.owner.reconcileProviderAfterKeyLoss(UUID.randomUUID(), request.identity.operation, f.ordinary))
            failure(VaultJournalFailure.Expired, f.owner.abandonProviderAfterKeyLoss(UUID.randomUUID(), request.identity.operation, f.ordinary))
            assertEquals(lost, rows(f))
        } }
    }

    @Test fun unsupportedExistingAliasIsNotTreatedAsMissing() = runBlocking {
        fixture { f -> f.request(f.configuration()).use { request ->
            reserve(f, request); val key = lose(f)
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(key.alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generator.generateKey(); val before = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, f.owner.inspectAdmissionRecovery())
            failure(VaultJournalFailure.RecoveryRequired, f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
            failure(VaultJournalFailure.RecoveryRequired, recover(f, request)); failure(VaultJournalFailure.RecoveryRequired, discard(f, request))
            assertEquals(before, rows(f))
        } }
    }

    @Test fun neverStagedDraftReservationCanBeDiscardedWithoutInventingDraftActivation() = runBlocking {
        fixture { f -> f.vault.request(purpose = SecretPurpose.SecretDraft, kind = SecretOperationKind.Draft).use { request ->
            reserve(f, request); lose(f)
            val pending = success(f.owner.inspectAdmissionRecovery()).pending.single()
            assertEquals(SecretOperationKind.Draft, pending.kind); assertEquals(SecretPurpose.SecretDraft, pending.context.purpose)
            success(f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
            assertTrue(success(f.owner.inspectAdmissionRecovery()).pending.isEmpty())
        } }
    }

    @Test fun reservedCleanupHandlesMissingKeyPartialAndPublishedBytes() = runBlocking {
        for (step in listOf(VaultJournalStep.OperationReserved, VaultJournalStep.GenerationKeyCreated, VaultJournalStep.BeforeStageCommit)) {
            fixture { f -> f.request(f.configuration()).use { request ->
                reserve(f, request, step); val key = f.vault.generationKey(); val record = f.vault.record(); lose(f)
                success(f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
                assertEquals(CryptoFailure.MissingKey, (KeystoreRecords(f.vault.context).inspect(key) as VaultCryptoResult.Failure).reason)
                assertFalse(record.exists()); assertTrue(success(f.owner.inspectAdmissionRecovery()).pending.isEmpty())
                val after = rows(f); success(f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
                assertEquals(after, rows(f)); assertEquals(1L, f.vault.count("secret_operations"))
                failure(VaultJournalFailure.EpochKeyUnavailable, f.vault.stage(request))
            } }
        }
    }

    @Test fun reservedCleanupLostRepliesResumeExactDurableFence() = runBlocking {
        for (step in listOf(VaultJournalStep.BeforeAbandonFenceCommit, VaultJournalStep.AbandonFenced,
            VaultJournalStep.AbandonKeyDeleted, VaultJournalStep.AbandonFilesRemoved,
            VaultJournalStep.BeforeAbandonCommit, VaultJournalStep.AbandonCommitted)) {
            fixture { f -> f.request(f.configuration()).use { request ->
                reserve(f, request, VaultJournalStep.BeforeStageCommit); lose(f); cut(step)
                failure(VaultJournalFailure.OutcomeUnknown, f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
                VaultJournalProbe.callback = null; f.vault.closeOwner(); success(f.vault.open(recovery = true))
                success(f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
                assertTrue(success(f.owner.inspectAdmissionRecovery()).pending.isEmpty())
            } }
        }
    }

    @Test fun reservedPathRejectsStagedAndUnknownOperationsWithoutDeleting() = runBlocking {
        fixture { f -> f.request(f.configuration()).use { request ->
            success(f.vault.stage(request)); val bytes = f.vault.record().readBytes(); lose(f); val before = rows(f)
            failure(VaultJournalFailure.UnsupportedState, f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
            failure(VaultJournalFailure.Invalid, f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, UUID.randomUUID()))
            assertEquals(before, rows(f)); assertArrayEquals(bytes, f.vault.record().readBytes())
        } }
    }

    @Test fun stagedAndReferencedOriginalCommitsRecoverWithMetadataEditsAndNeighborIntact() = runBlocking {
        for (referenced in listOf(false, true)) fixture { f ->
            val neighbor = f.configuration(enabled = true); val neighborRef = activate(f, neighbor)
            val config = f.configuration(enabled = true)
            f.request(config).use { request ->
                val staged = f.commit(request, config)
                if (referenced) { cut(VaultJournalStep.BeforeActivationCommit); failure(VaultJournalFailure.OutcomeUnknown, f.reconcile(request)); VaultJournalProbe.callback = null }
                val ref = ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
                val old = checkNotNull(f.ordinary.read(config.providerId).record)
                val edited = f.configuration(config.providerId, "Later display label", enabled = true)
                assertTrue(f.put(edited, ref, old.revision) is ProviderResult.Durable)
                val ordinary = checkNotNull(f.ordinary.read(config.providerId).record); lose(f)
                assertEquals(staged.context.generation, success(recover(f, request)).context.generation)
                assertEquals(ordinary.revision, checkNotNull(f.ordinary.read(config.providerId).record).revision)
                assertArrayEquals(ordinary.configuration.encode(), checkNotNull(f.ordinary.read(config.providerId).record).configuration.encode())
                use(f, config.providerId, ref); use(f, neighbor.providerId, neighborRef)
                val after = rows(f); success(recover(f, request)); assertEquals(after, rows(f))
                assertTrue(success(f.owner.inspectAdmissionRecovery()).pending.isEmpty())
            }
        }
    }

    @Test fun mismatchedOriginalProofAndScopeNeverBecomeActivation() = runBlocking {
        for (wrongProof in listOf(false, true)) fixture { f ->
            val config = f.configuration(enabled = true)
            f.request(config).use { request ->
                val staged = success(f.vault.stage(request)); val ref = ProviderCredentialReference(staged.context.vault, staged.context.generation, 1)
                val actual = if (wrongProof) config else f.configuration(config.providerId, enabled = true, origin = "https://different.example")
                assertTrue(f.put(actual, ref, operation = if (wrongProof) UUID.randomUUID() else request.identity.operation) is ProviderResult.Durable)
                val bytes = f.vault.record().readBytes(); lose(f); val before = rows(f)
                failure(VaultJournalFailure.Conflict, recover(f, request)); assertEquals(before, rows(f)); assertArrayEquals(bytes, f.vault.record().readBytes())
            }
        }
    }

    @Test fun missingAesCannotActivateOrAutomaticallyClearOrdinaryReference() = runBlocking {
        fixture { f -> val config = f.configuration(); f.request(config).use { request ->
            f.commit(request, config); val key = f.vault.generationKey(); lose(f)
            assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(key) is VaultCryptoResult.Success)
            val before = rows(f); val ordinary = checkNotNull(f.ordinary.read(config.providerId).record)
            failure(VaultJournalFailure.ReauthenticationRequired, recover(f, request))
            failure(VaultJournalFailure.Conflict, discard(f, request)); assertEquals(before, rows(f))
            assertEquals(ordinary.reference, checkNotNull(f.ordinary.read(config.providerId).record).reference)
        } }
    }

    @Test fun explicitConditionalClearAllowsInactiveDiscardButPreservesConfiguration() = runBlocking {
        fixture { f -> val config = f.configuration(); f.request(config).use { request ->
            val staged = f.commit(request, config); val ref = ProviderCredentialReference(staged.context.vault, staged.context.generation, 1)
            val key = f.vault.generationKey(); lose(f)
            failure(VaultJournalFailure.Conflict, discard(f, request))
            f.ordinary.clearCredentialReference(config.providerId, ref)
            val ordinary = checkNotNull(f.ordinary.read(config.providerId).record)
            success(discard(f, request)); assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
            assertArrayEquals(ordinary.configuration.encode(), checkNotNull(f.ordinary.read(config.providerId).record).configuration.encode())
            assertEquals(ordinary.revision, checkNotNull(f.ordinary.read(config.providerId).record).revision)
            assertEquals(CryptoFailure.MissingKey, (KeystoreRecords(f.vault.context).inspect(key) as VaultCryptoResult.Failure).reason)
            assertTrue(success(f.owner.inspectAdmissionRecovery()).pending.isEmpty())
            val after = rows(f); success(discard(f, request)); assertEquals(after, rows(f))
        } }
    }

    @Test fun aliasWrongStoreAndUnboundLegacyCannotProveAbsence() = runBlocking {
        fixture { f -> val config = f.configuration(); f.request(config).use { request ->
            val staged = success(f.vault.stage(request)); val ref = ProviderCredentialReference(staged.context.vault, staged.context.generation, 99)
            assertTrue(f.put(f.configuration(), ref) is ProviderResult.Durable); lose(f); val before = rows(f)
            failure(VaultJournalFailure.Conflict, discard(f, request))
            f.withOtherStore { other ->
                failure(VaultJournalFailure.Conflict, f.owner.abandonProviderAfterKeyLoss(request.identity.epoch, request.identity.operation, other))
                failure(VaultJournalFailure.Conflict, f.owner.reconcileProviderAfterKeyLoss(request.identity.epoch, request.identity.operation, other))
            }
            assertEquals(before, rows(f)); f.vault.closeOwner(); f.vault.execute("DELETE FROM provider_authority")
            success(f.vault.open(recovery = true)); val legacy = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, discard(f, request)); assertEquals(legacy, rows(f))
        } }
    }

    @Test fun replacementRecoveryPreservesLaterIntentAndFencesPreviousGeneration() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val first = activate(f, config)
            val oldOperation = f.vault.query { db -> db.prepare("SELECT originOperation FROM secret_generations WHERE generation=?").use {
                it.bindBlob(1, VaultSql.bytes(first.generation)); check(it.step()); VaultSql.id(it.getBlob(0))
            } }
            val revision = checkNotNull(f.ordinary.read(config.providerId).record).revision
            f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()), expectedBinding = revision, expectedSecret = 1).use { request ->
                val staged = f.commit(request, config); val second = ProviderCredentialReference(staged.context.vault, staged.context.generation, 2)
                lose(f); success(recover(f, request)); use(f, config.providerId, second)
                failure(VaultJournalFailure.Revoked, f.owner.withProviderSecret(f.ordinary, config.providerId, first) { _, _ -> fail("Old use") })
                success(f.owner.retireReplacedProvider(first.generation, f.ordinary))
                val after = rows(f); success(recover(f, request))
                assertEquals(first.generation, success(f.owner.reconcileProviderAfterKeyLoss(request.identity.epoch, oldOperation, f.ordinary)).context.generation)
                assertEquals(after, rows(f)); use(f, config.providerId, second)
            }
        }
    }

    @Test fun alreadyFencedForgetCanFinishAlongsideOtherPendingRecovery() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config)
            val target = checkNotNull(success(f.owner.observeProviderForget(config.providerId, f.ordinary)))
            f.request(f.configuration()).use { pending ->
                reserve(f, pending)
                target.request(UUID.randomUUID()).use { forget ->
                    cut(VaultJournalStep.ForgetFenced); failure(VaultJournalFailure.OutcomeUnknown, f.owner.forgetProvider(forget, f.ordinary))
                    VaultJournalProbe.callback = null; lose(f)
                    assertEquals(2, success(f.owner.inspectAdmissionRecovery()).pending.size)
                    success(f.owner.resumeProviderForget(forget.identity.epoch, forget.identity.operation, f.ordinary))
                    success(f.owner.abandonReservationAfterKeyLoss(pending.identity.epoch, pending.identity.operation))
                    assertTrue(success(f.owner.inspectAdmissionRecovery()).pending.isEmpty()); assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
                }
            }
        }
    }

    @Test fun malformedCurrentMetadataNeverReturnsEmptyRecovery() = runBlocking {
        for (sql in listOf("UPDATE vault_meta SET revision=0.5", "UPDATE admission_epochs SET ordinal=1.5", "UPDATE vault_meta SET retiredThrough=nextOrdinal")) {
            fixture { f -> lose(f); f.vault.closeOwner(); f.vault.execute(sql); success(f.vault.open(recovery = true))
                val before = rows(f); failure(VaultJournalFailure.RecoveryRequired, f.owner.inspectAdmissionRecovery()); assertEquals(before, rows(f))
            }
        }
    }

    @Test fun pendingInspectionIsBoundedAndRejectsExcess() = runBlocking {
        fixture { f ->
            repeat(24) { f.request(f.configuration()).use { reserve(f, it) } }; lose(f)
            assertEquals(24, success(f.owner.inspectAdmissionRecovery()).pending.size); f.vault.closeOwner()
            repeat(9) { index -> f.vault.execute("INSERT INTO secret_operations SELECT epoch,randomblob(16),${1000 + index},kind,binding," +
                "expectedBindingRevision,expectedSecretRevision,requestMac,generation,phase,ordinaryReferenceReceipt,terminalResult,encodedBytes " +
                "FROM secret_operations LIMIT 1") }
            success(f.vault.open(recovery = true)); val before = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, f.owner.inspectAdmissionRecovery()); assertEquals(before, rows(f))
        }
    }

    @Test fun foreignPendingEpochAndWrongProvenanceAreRefusedWithoutCleanup() = runBlocking {
        for (foreign in listOf(false, true)) fixture { f -> f.request(f.configuration()).use { request ->
            reserve(f, request); lose(f); f.vault.closeOwner()
            f.vault.execute(if (foreign) "UPDATE secret_operations SET epoch=randomblob(16)"
                else "UPDATE secret_generations SET originOperation=randomblob(16)")
            success(f.vault.open(recovery = true)); val before = rows(f)
            failure(VaultJournalFailure.RecoveryRequired, f.owner.inspectAdmissionRecovery())
            if (!foreign) failure(VaultJournalFailure.RecoveryRequired,
                f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
            assertEquals(before, rows(f))
        } }
    }

    @Test fun malformedEnvelopeAndUnavailableOrdinaryPreservePendingEvidence() = runBlocking {
        fixture { f -> val config = f.configuration(); f.request(config).use { request ->
            f.commit(request, config); val record = f.vault.record(); val bytes = record.readBytes()
            android.system.Os.chmod(record.path, 384)
            record.writeBytes(bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
            android.system.Os.chmod(record.path, 256); lose(f); val before = rows(f)
            assertTrue(recover(f, request) is VaultJournalResult.Failure); assertEquals(before, rows(f))
            f.ordinary.close(); assertTrue(discard(f, request) is VaultJournalResult.Failure); assertEquals(before, rows(f))
            assertTrue(record.exists())
        } }
    }

    @Test fun exhaustedRevisionRefusesCleanupBeforeFenceOrKeyDeletion() = runBlocking {
        fixture { f -> f.request(f.configuration()).use { request ->
            reserve(f, request, VaultJournalStep.GenerationKeyCreated); val key = f.vault.generationKey(); lose(f)
            f.vault.closeOwner(); f.vault.execute("UPDATE vault_meta SET revision=${Long.MAX_VALUE - 1}"); success(f.vault.open(recovery = true))
            val before = rows(f)
            failure(VaultJournalFailure.BudgetExceeded, f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation))
            assertEquals(before, rows(f)); assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
        } }
    }

    @Test fun cancelledCallerCannotAbandonAnAdmittedRecoveryAndConcurrentCallsStayBusy() = runBlocking {
        fixture { f -> f.request(f.configuration()).use { request ->
            reserve(f, request); lose(f); val before = rows(f); var cancelled = false
            launch { cancel(); try { f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation) }
                catch (_: CancellationException) { cancelled = true } }.join()
            assertTrue(cancelled); assertEquals(before, rows(f))
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.AbandonFenced) {
                entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
            } }
            val worker = launch(Dispatchers.IO) { f.owner.abandonReservationAfterKeyLoss(request.identity.epoch, request.identity.operation) }
            try { assertTrue(entered.await(10, TimeUnit.SECONDS)); worker.cancel(); failure(VaultJournalFailure.Busy, f.owner.inspectAdmissionRecovery()) }
            finally { release.countDown(); worker.join(); VaultJournalProbe.callback = null }
            assertTrue(success(f.owner.inspectAdmissionRecovery()).pending.isEmpty())
        } }
    }
}
