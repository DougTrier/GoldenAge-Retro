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
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Explicit repair removes only a never-admitted reservation; current authority survives every cut. */
class VaultEpochRepairTest {
    @Test fun missingPreparationRepairPreservesCurrentAuthorityAndNeverReusesIdentity() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val before = success(f.owner!!.status()); val currentKey = f.epochKey()
            val candidate = prepare(f, before.epoch); val abandonedKey = key(f, candidate)
            val counters = counters(f)
            assertEquals(VaultEpochRepair.Repaired, success(f.owner!!.repairEpochPreparation(before.epoch, candidate)))
            assertEquals(before.epoch, success(f.owner!!.status()).epoch)
            assertEquals(counters, counters(f)); assertEquals(1L, f.count("admission_epochs"))
            assertEquals(currentKey.id, f.epochKey().id)
            assertTrue(KeystoreRequestMac(f.context).inspect(currentKey) is VaultCryptoResult.Success)
            assertMissing(f, abandonedKey)
            val revision = success(f.owner!!.status()).revision
            assertEquals(VaultEpochRepair.NoPreparation, success(f.owner!!.repairEpochPreparation(before.epoch, candidate)))
            assertEquals(revision, success(f.owner!!.status()).revision)
            assertNull(success(f.owner!!.inspectEpochPreparation()).candidate)
            val next = prepare(f, before.epoch)
            assertNotEquals(candidate, next); assertNotEquals(abandonedKey.id, key(f, next).id)
            assertTrue(counters(f).first > counters.first)
            success(f.owner!!.repairEpochPreparation(before.epoch, next))
            f.request().use { success(f.stage(it)) }
        }
    }

    @Test fun provisionedCandidateMustResumeRotationWithoutDeletion() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val current = success(f.owner!!.status()).epoch
            val candidate = prepare(f, current, VaultJournalStep.RotationKeyReady); val reserved = key(f, candidate)
            val before = success(f.owner!!.status()).revision
            assertEquals(VaultEpochRepair.ReadyToResume, success(f.owner!!.repairEpochPreparation(current, candidate)))
            assertEquals(before, success(f.owner!!.status()).revision)
            assertTrue(KeystoreRequestMac(f.context).inspect(reserved) is VaultCryptoResult.Success)
            assertEquals(candidate, success(f.owner!!.rotateAdmissionEpoch(current)).epoch)
            assertEquals(reserved.id, key(f, candidate).id)
        }
    }

    @Test fun wrongCurrentAndCandidateCannotRepairOrDeleteAnotherReservation() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val current = success(f.owner!!.status()).epoch
            assertEquals(VaultEpochRepair.NoPreparation, success(f.owner!!.repairEpochPreparation(current, UUID.randomUUID())))
            val candidate = prepare(f, current); val before = success(f.owner!!.status()).revision
            failure(VaultJournalFailure.Invalid, f.owner!!.repairEpochPreparation(current, current))
            failure(VaultJournalFailure.Expired, f.owner!!.repairEpochPreparation(UUID.randomUUID(), candidate))
            failure(VaultJournalFailure.Conflict, f.owner!!.repairEpochPreparation(current, UUID.randomUUID()))
            assertEquals(before, success(f.owner!!.status()).revision)
            assertEquals(candidate, success(f.owner!!.inspectEpochPreparation()).candidate)
            assertEquals(2L, f.count("admission_epochs"))
        }
    }

    @Test fun everyRepairFaultReopensAndReconcilesWithoutRotatingCurrentEpoch() = runBlocking<Unit> {
        for (cut in listOf(VaultJournalStep.BeforeEpochRepairFenceCommit, VaultJournalStep.EpochRepairFenced,
            VaultJournalStep.EpochRepairKeyDeleted, VaultJournalStep.BeforeEpochRepairCommit, VaultJournalStep.EpochRepairCommitted)) {
            VaultJournalFixture().use { f ->
                success(f.open()); val current = success(f.owner!!.status()).epoch
                val candidate = prepare(f, current); val reserved = key(f, candidate); val counters = counters(f)
                VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("synthetic repair cut") }
                failure(VaultJournalFailure.OutcomeUnknown, f.owner!!.repairEpochPreparation(current, candidate))
                VaultJournalProbe.callback = null
                success(f.reopen())
                val inspection = success(f.owner!!.inspectEpochPreparation())
                assertEquals(current, inspection.current)
                assertEquals(cut !in setOf(VaultJournalStep.BeforeEpochRepairFenceCommit, VaultJournalStep.EpochRepairCommitted),
                    inspection.repairing)
                if (inspection.candidate != null) {
                    f.request().use { failure(VaultJournalFailure.Busy, f.stage(it)) }
                    if (inspection.repairing) failure(VaultJournalFailure.Busy, f.owner!!.rotateAdmissionEpoch(current))
                }
                val expected = if (cut == VaultJournalStep.EpochRepairCommitted) VaultEpochRepair.NoPreparation else VaultEpochRepair.Repaired
                assertEquals(expected, success(f.owner!!.repairEpochPreparation(current, candidate)))
                assertEquals(current, success(f.owner!!.status()).epoch); assertEquals(counters, counters(f))
                assertEquals(1L, f.count("admission_epochs")); assertMissing(f, reserved)
                f.request().use { success(f.stage(it)) }
            }
        }
    }

    @Test fun repairPreservesExistingAbandonedReceiptAndBinding() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { old ->
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.OperationReserved) throw IOException("synthetic setup") }
                failure(VaultJournalFailure.OutcomeUnknown, f.stage(old)); VaultJournalProbe.callback = null
                success(f.owner!!.abandonReservation(old))
                val generation = f.generationId(); val record = f.record()
                val candidate = prepare(f, old.identity.epoch)
                success(f.owner!!.repairEpochPreparation(old.identity.epoch, candidate))
                failure(VaultJournalFailure.Revoked, f.stage(old))
                for (table in listOf("secret_operations", "secret_generations", "secret_bindings")) assertEquals(1L, f.count(table))
                assertEquals(generation, f.generationId()); assertFalse(record.exists())
                f.query { db -> db.prepare("SELECT currentGeneration,bindingRevision FROM secret_bindings").use {
                    check(it.step()); assertTrue(it.isNull(0)); assertEquals(0L, it.getLong(1))
                } }
            }
        }
    }

    @Test fun insufficientRevisionCapacityRefusesBeforeRepairFence() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val current = success(f.owner!!.status()).epoch; val candidate = prepare(f, current)
            f.mutate("UPDATE vault_meta SET revision=${Long.MAX_VALUE - 1} WHERE id=1")
            failure(VaultJournalFailure.BudgetExceeded, f.owner!!.repairEpochPreparation(current, candidate))
            assertFalse(success(f.owner!!.inspectEpochPreparation()).repairing)
            assertEquals(candidate, success(f.owner!!.inspectEpochPreparation()).candidate)
            assertEquals(Long.MAX_VALUE - 1, success(f.owner!!.status()).revision)
        }
    }

    @Test fun missingCurrentMacNeverAuthorizesPreparationCleanup() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val current = success(f.owner!!.status()).epoch; val currentKey = f.epochKey()
            val candidate = prepare(f, current)
            assertTrue(KeystoreRequestMac(f.context).deleteRetired(currentKey) is VaultCryptoResult.Success)
            failure(VaultJournalFailure.EpochKeyUnavailable, f.owner!!.repairEpochPreparation(current, candidate))
            assertEquals(2L, f.count("admission_epochs"))
            assertEquals(candidate, success(f.owner!!.inspectEpochPreparation()).candidate)
            assertFalse(success(f.owner!!.inspectEpochPreparation()).repairing)
        }
    }

    @Test fun previouslyOpenRetiringEpochIsNotAPreparation() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val old = success(f.owner!!.status()).epoch; val oldKey = f.epochKey()
            val current = success(f.owner!!.rotateAdmissionEpoch(old)).epoch
            assertEquals(VaultEpochRepair.NoPreparation, success(f.owner!!.repairEpochPreparation(current, old)))
            assertEquals(2L, f.count("admission_epochs"))
            assertTrue(KeystoreRequestMac(f.context).inspect(oldKey) is VaultCryptoResult.Success)
            success(f.owner!!.retireAdmissionEpoch())
        }
    }

    private suspend fun prepare(f: VaultJournalFixture, current: UUID, cut: VaultJournalStep = VaultJournalStep.EpochReserved): UUID {
        VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("synthetic reservation") }
        failure(VaultJournalFailure.OutcomeUnknown, f.owner!!.rotateAdmissionEpoch(current)); VaultJournalProbe.callback = null
        return checkNotNull(success(f.owner!!.inspectEpochPreparation()).candidate)
    }

    private fun key(f: VaultJournalFixture, epoch: UUID): EpochKey = f.query { db ->
        db.prepare("SELECT keyId FROM admission_epochs WHERE epoch=?").use {
            it.bindBlob(1, VaultSql.bytes(epoch)); check(it.step()); EpochKey(VaultSql.id(it.getBlob(0)))
        }
    }

    private fun counters(f: VaultJournalFixture): Pair<Long, Long> = f.query { db ->
        db.prepare("SELECT nextOrdinal,retiredThrough FROM vault_meta WHERE id=1").use {
            check(it.step()); it.getLong(0) to it.getLong(1)
        }
    }

    private fun assertMissing(f: VaultJournalFixture, key: EpochKey) {
        assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.context).inspect(key) as VaultCryptoResult.Failure).reason)
    }
}
