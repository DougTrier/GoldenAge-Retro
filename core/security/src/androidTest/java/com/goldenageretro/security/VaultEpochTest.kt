/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Epoch expiry is an authority boundary; receipt deletion never precedes it. */
class VaultEpochTest {
    @Test fun emptyEpochRotatesAndReclaimsWithoutChangingVault() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val before = success(f.owner!!.status()); val oldKey = key(f, 2)
            val after = success(f.owner!!.rotateAdmissionEpoch(before.epoch))
            assertEquals(before.vault, after.vault); assertNotEquals(before.epoch, after.epoch)
            assertEquals(2L, f.count("admission_epochs"))
            assertTrue(KeystoreRequestMac(f.context).inspect(oldKey) is VaultCryptoResult.Success)
            failure(VaultJournalFailure.Expired, f.owner!!.rotateAdmissionEpoch(before.epoch))
            val cleaned = success(f.owner!!.retireAdmissionEpoch())
            assertEquals(0, cleaned.removedReceipts); assertFalse(cleaned.more)
            assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.context).inspect(oldKey) as VaultCryptoResult.Failure).reason)
            assertEquals(1L, f.count("admission_epochs"))
            val revision = success(f.owner!!.status()).revision
            success(f.owner!!.retireAdmissionEpoch())
            assertEquals(revision, success(f.owner!!.status()).revision)
        }
    }

    @Test fun nonterminalStageBlocksRotationWithoutNewEpoch() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val before = success(f.owner!!.status())
            f.request().use { request ->
                success(f.stage(request)); val bytes = f.record().readBytes()
                failure(VaultJournalFailure.Busy, f.owner!!.rotateAdmissionEpoch(before.epoch))
                assertEquals(1L, f.count("admission_epochs")); assertArrayEquals(bytes, f.record().readBytes())
                success(f.stage(request))
            }
        }
    }

    @Test fun abandonedReceiptExpiresBeforeReclamation() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                abandon(f, request)
                val after = success(f.owner!!.rotateAdmissionEpoch(request.identity.epoch))
                failure(VaultJournalFailure.Expired, f.stage(request))
                assertEquals(1L, f.count("secret_operations"))
                failure(VaultJournalFailure.Busy, f.owner!!.rotateAdmissionEpoch(after.epoch))
                val result = success(f.owner!!.retireAdmissionEpoch())
                assertEquals(1, result.removedReceipts); assertFalse(result.more)
                for (table in listOf("secret_operations", "secret_generations")) assertEquals(0L, f.count(table))
                assertEquals(1L, f.count("secret_bindings")) // No ordinary owner proves provider absence here.
                success(f.reopen()); failure(VaultJournalFailure.Expired, f.stage(request))
            }
        }
    }

    @Test fun reservedMissingEpochKeyIsNotRecreatedAndBlocksNewWork() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { old ->
                abandon(f, old)
                cutRotate(f, old.identity.epoch, VaultJournalStep.EpochReserved)
                val reserved = key(f, 1)
                success(f.reopen())
                failure(VaultJournalFailure.EpochKeyUnavailable, f.owner!!.rotateAdmissionEpoch(old.identity.epoch))
                assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.context).inspect(reserved) as VaultCryptoResult.Failure).reason)
                f.request().use { failure(VaultJournalFailure.Busy, f.stage(it)) }
                failure(VaultJournalFailure.Revoked, f.stage(old))
                assertEquals(2L, f.count("admission_epochs"))
            }
        }
    }

    @Test fun beforeReservationCommitRollbackLeavesAdmissionsAvailable() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val before = success(f.owner!!.status())
            cutRotate(f, before.epoch, VaultJournalStep.BeforeEpochReservationCommit)
            assertEquals(1L, f.count("admission_epochs")); assertEquals(before.revision, success(f.owner!!.status()).revision)
            f.request().use { success(f.stage(it)) }
        }
    }

    @Test fun provisionedEpochRecoveryUsesSameReservedKey() = runBlocking<Unit> {
        for (cut in listOf(VaultJournalStep.RotationKeyReady, VaultJournalStep.BeforeEpochFenceCommit)) {
            VaultJournalFixture().use { f ->
                success(f.open()); val before = success(f.owner!!.status())
                cutRotate(f, before.epoch, cut); val reserved = key(f, 1)
                success(f.reopen()); val after = success(f.owner!!.rotateAdmissionEpoch(before.epoch))
                assertEquals(reserved.id, key(f, 2).id); assertNotEquals(before.epoch, after.epoch)
                assertEquals(2L, f.count("admission_epochs"))
            }
        }
    }

    @Test fun fenceLostReplyDoesNotRotateAgainOnRetry() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val before = success(f.owner!!.status())
            cutRotate(f, before.epoch, VaultJournalStep.EpochFenced)
            val after = success(f.owner!!.status()); assertNotEquals(before.epoch, after.epoch)
            success(f.reopen()); failure(VaultJournalFailure.Expired, f.owner!!.rotateAdmissionEpoch(before.epoch))
            assertEquals(after.epoch, success(f.owner!!.status()).epoch)
            success(f.owner!!.retireAdmissionEpoch())
        }
    }

    @Test fun reclamationFaultsKeepOldEpochExpiredAndResumeExactly() = runBlocking<Unit> {
        for (cut in listOf(VaultJournalStep.RetirementKeyDeleted, VaultJournalStep.BeforeRetirementBatchCommit,
            VaultJournalStep.RetirementBatchCommitted)) VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { old ->
                abandon(f, old); success(f.owner!!.rotateAdmissionEpoch(old.identity.epoch))
                VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("synthetic cut") }
                failure(VaultJournalFailure.OutcomeUnknown, f.owner!!.retireAdmissionEpoch()); VaultJournalProbe.callback = null
                failure(VaultJournalFailure.Expired, f.stage(old))
                success(f.reopen()); success(f.owner!!.retireAdmissionEpoch())
                assertEquals(0L, f.count("secret_operations")); assertEquals(0L, f.count("secret_generations"))
                assertEquals(1L, f.count("admission_epochs"))
            }
        }
    }

    @Test fun reclamationUsesBoundedBatches() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val before = success(f.owner!!.status())
            repeat(33) { f.request().use { abandon(f, it) } }
            success(f.owner!!.rotateAdmissionEpoch(before.epoch))
            val first = success(f.owner!!.retireAdmissionEpoch())
            assertEquals(32, first.removedReceipts); assertTrue(first.more)
            assertEquals(1L, f.count("secret_operations")); assertEquals(2L, f.count("admission_epochs"))
            success(f.reopen()); val second = success(f.owner!!.retireAdmissionEpoch())
            assertEquals(1, second.removedReceipts); assertFalse(second.more)
            assertEquals(33L, f.count("secret_bindings")); assertEquals(1L, f.count("admission_epochs"))
        }
    }

    @Test fun reclamationPreservesNewGenerationOnSameBinding() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { old ->
                abandon(f, old); success(f.owner!!.rotateAdmissionEpoch(old.identity.epoch))
                f.request(binding = old.identity.binding).use { newer ->
                    val staged = success(f.stage(newer)); val generation = staged.context.generation
                    val file = f.query { db -> db.prepare("SELECT recordId FROM secret_generations WHERE generation=?").use {
                        it.bindBlob(1, VaultSql.bytes(generation)); check(it.step())
                        File(f.directory, "records/${VaultSql.id(it.getBlob(0))}.record/envelope.bin")
                    } }
                    val bytes = file.readBytes(); success(f.owner!!.retireAdmissionEpoch())
                    assertEquals(generation, success(f.stage(newer)).context.generation)
                    assertArrayEquals(bytes, file.readBytes()); assertEquals(1L, f.count("secret_bindings"))
                    assertEquals(1L, f.count("secret_generations")); failure(VaultJournalFailure.Expired, f.stage(old))
                }
            }
        }
    }

    @Test fun leftoverRecordRefusesTombstoneReclamation() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { old ->
                abandon(f, old); val bundle = f.record().parentFile!!; assertTrue(bundle.mkdir())
                success(f.owner!!.rotateAdmissionEpoch(old.identity.epoch)); val oldKey = key(f, 3)
                failure(VaultJournalFailure.RecoveryRequired, f.owner!!.retireAdmissionEpoch())
                assertTrue(bundle.exists()); assertEquals(1L, f.count("secret_operations"))
                assertTrue(KeystoreRequestMac(f.context).inspect(oldKey) is VaultCryptoResult.Success)
            }
        }
    }

    private suspend fun abandon(f: VaultJournalFixture, request: SecretRequest) {
        VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.OperationReserved) throw IOException("synthetic reservation") }
        failure(VaultJournalFailure.OutcomeUnknown, f.stage(request)); VaultJournalProbe.callback = null
        success(f.owner!!.abandonReservation(request))
    }

    private suspend fun cutRotate(f: VaultJournalFixture, epoch: java.util.UUID, cut: VaultJournalStep) {
        VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("synthetic cut") }
        failure(VaultJournalFailure.OutcomeUnknown, f.owner!!.rotateAdmissionEpoch(epoch)); VaultJournalProbe.callback = null
    }

    private fun key(f: VaultJournalFixture, state: Int): EpochKey = f.query { db ->
        db.prepare("SELECT keyId FROM admission_epochs WHERE state=?").use {
            it.bindLong(1, state.toLong()); check(it.step()); EpochKey(VaultSql.id(it.getBlob(0)))
        }
    }
}
