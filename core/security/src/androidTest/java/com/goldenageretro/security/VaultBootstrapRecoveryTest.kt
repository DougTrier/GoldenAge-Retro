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
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Real never-admitted journals and platform keys; refusal preserves the exact observed durable state. */
class VaultBootstrapRecoveryTest {
    @Test fun inspectionCreatesNoKeyAndMissingRepairUsesFreshIdentity() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            prepare(f); val oldKey = f.epochKey(); val before = snapshot(f)
            val owner = success(f.open(bootstrapRecovery = true))
            val observed = success(owner.inspectBootstrapRecovery())
            assertEquals(before, snapshot(f)); missing(f, oldKey)
            val repaired = success(owner.repairBootstrap(observed.epoch))
            assertEquals(observed.vault, repaired.vault); assertNotEquals(observed.epoch, repaired.epoch)
            assertEquals(observed.revision + 2, repaired.revision); assertNotEquals(oldKey.id, f.epochKey().id)
            assertEquals(listOf(2L, 3L, 1L, 2L), counters(f)); missing(f, oldKey)
            assertTrue(KeystoreRequestMac(f.context).inspect(f.epochKey()) is VaultCryptoResult.Success)
            // A repaired legacy vault is rescued, not promoted. Normal opening no longer adopts
            // a v1 layout, and bootstrap recovery admits only a Preparing epoch, so a repaired
            // one is reached through existing-only recovery: three doors, three states.
            f.closeOwner(); success(f.open(recovery = true))
            f.request().use { success(f.stage(it)) }
        }
    }

    @Test fun presentKeyFinishesOriginalEpochWithOneRevision() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            prepare(f, VaultJournalStep.EpochKeyCreated); val key = f.epochKey()
            val owner = success(f.open(bootstrapRecovery = true)); val before = success(owner.inspectBootstrapRecovery())
            val after = success(owner.repairBootstrap(before.epoch))
            assertEquals(before.epoch, after.epoch); assertEquals(before.revision + 1, after.revision)
            assertEquals(key.id, f.epochKey().id); assertEquals(listOf(1L, 2L, 0L, 2L), counters(f))
        }
    }

    @Test fun repeatedLostReservationsNeverReuseAnAliasOrAcceptStaleTargets() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            prepare(f); val seenEpochs = mutableSetOf<UUID>(); val keys = mutableListOf<EpochKey>()
            repeat(3) {
                val owner = success(f.open(bootstrapRecovery = true)); val observed = success(owner.inspectBootstrapRecovery())
                assertTrue(seenEpochs.add(observed.epoch)); keys.add(f.epochKey())
                cut(f, observed.epoch, VaultJournalStep.BootstrapReplacementReserved)
                val unchanged = snapshot(f)
                failure(VaultJournalFailure.Expired, owner.repairBootstrap(observed.epoch))
                assertEquals(unchanged, snapshot(f)); f.closeOwner()
                // Normal opening refuses a legacy layout outright now, so it never reaches
                // the key check that previously reported EpochKeyUnavailable.
                failure(VaultJournalFailure.RecoveryRequired, f.open())
            }
            val owner = success(f.open(bootstrapRecovery = true)); val current = success(owner.inspectBootstrapRecovery())
            success(owner.repairBootstrap(current.epoch))
            assertEquals(1L, f.count("admission_epochs")); assertEquals(3, keys.map { it.id }.toSet().size)
            keys.forEach { missing(f, it); assertNotEquals(it.id, f.epochKey().id) }
            assertEquals(listOf(5L, 6L, 4L, 2L), counters(f))
        }
    }

    @Test fun staleRepairDoesNotMutatePreparingState() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            prepare(f); val owner = success(f.open(bootstrapRecovery = true)); val before = snapshot(f)
            failure(VaultJournalFailure.Expired, owner.repairBootstrap(UUID.randomUUID()))
            assertEquals(before, snapshot(f)); missing(f, f.epochKey())
        }
    }

    @Test fun openReplayPreservesSubsequentStagedRecordsAndCiphertext() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            prepare(f); val owner = success(f.open(bootstrapRecovery = true))
            val repaired = success(owner.repairBootstrap(success(owner.inspectBootstrapRecovery()).epoch))
            f.request().use { request ->
                val staged = success(f.stage(request)); val bytes = f.record().readBytes(); val before = snapshot(f)
                val status = success(owner.repairBootstrap(repaired.epoch))
                assertEquals(success(owner.status()).revision, status.revision); assertEquals(before, snapshot(f))
                assertArrayEquals(bytes, f.record().readBytes())
                assertEquals(staged.context.generation, success(f.stage(request)).context.generation)
            }
        }
    }

    @Test fun eachUncertainBoundaryResumesWithoutReset() = runBlocking<Unit> {
        for (step in listOf(VaultJournalStep.BeforeBootstrapReplacementCommit, VaultJournalStep.BootstrapReplacementReserved,
            VaultJournalStep.BootstrapReplacementKeyCreated, VaultJournalStep.BeforeBootstrapRecoveryOpenCommit,
            VaultJournalStep.BootstrapRecoveryOpened)) {
            VaultJournalFixture().use { f ->
                prepare(f); val oldKey = f.epochKey(); val owner = success(f.open(bootstrapRecovery = true))
                val old = success(owner.inspectBootstrapRecovery()); cut(f, old.epoch, step); f.closeOwner()
                if (step == VaultJournalStep.BootstrapRecoveryOpened) success(f.open(recovery = true)) else {
                    val recovery = success(f.open(bootstrapRecovery = true))
                    success(recovery.repairBootstrap(success(recovery.inspectBootstrapRecovery()).epoch))
                }
                missing(f, oldKey); assertEquals(1L, f.count("admission_epochs"))
                f.request().use { success(f.stage(it)) }
            }
        }
    }

    @Test fun malformedCountersAndExtraEpochAreRefusedUnchanged() = runBlocking<Unit> {
        val mutations = listOf("UPDATE vault_meta SET nextOrdinal=3", "UPDATE vault_meta SET retiredThrough=1",
            "UPDATE vault_meta SET revision=0.5", "UPDATE vault_meta SET nextOrdinal=2.5",
            "UPDATE admission_epochs SET ordinal=1.5", "UPDATE admission_epochs SET state=1.5",
            "UPDATE admission_epochs SET state=4",
            "INSERT INTO admission_epochs SELECT randomblob(16),3,randomblob(16),1 FROM admission_epochs")
        for (sql in mutations) VaultJournalFixture().use { f ->
            prepare(f); f.execute(sql); val before = snapshot(f)
            failure(VaultJournalFailure.RecoveryRequired, f.open(bootstrapRecovery = true)); assertEquals(before, snapshot(f))
        }
    }

    @Test fun populatedJournalCannotBeReclassifiedAsInitialPreparation() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            // Must stay on a legacy vault: on a generation layout the recovery entry refuses
            // at the layout guard, so this would pass without testing reclassification at all.
            prepare(f)
            val opened = success(f.open(bootstrapRecovery = true))
            success(opened.repairBootstrap(success(opened.inspectBootstrapRecovery()).epoch))
            f.request().use { success(f.stage(it)) }; val bytes = f.record().readBytes()
            f.closeOwner(); f.execute("UPDATE admission_epochs SET state=1")
            f.execute("UPDATE vault_meta SET nextOrdinal=2"); val before = snapshot(f)
            failure(VaultJournalFailure.RecoveryRequired, f.open(bootstrapRecovery = true))
            assertEquals(before, snapshot(f)); assertArrayEquals(bytes, f.record().readBytes())
        }
    }

    @Test fun evenEmptyBindingOrProviderOwnershipRefusesInitialRepair() = runBlocking<Unit> {
        for (sql in listOf("INSERT INTO secret_bindings VALUES(randomblob(16),1,0,NULL,0)",
            "INSERT INTO provider_authority VALUES(1,randomblob(32))")) VaultJournalFixture().use { f ->
            prepare(f); f.execute(sql); val before = snapshot(f)
            failure(VaultJournalFailure.RecoveryRequired, f.open(bootstrapRecovery = true)); assertEquals(before, snapshot(f))
        }
    }

    @Test fun absentJournalOrMetadataNeverBootstrapsDuringRecovery() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            assertTrue(f.open(bootstrapRecovery = true) is VaultJournalResult.Failure)
            assertFalse(f.database.exists()); assertFalse(File(f.directory, "journal.anchor").exists())
        }
        VaultJournalFixture().use { f ->
            prepare(f, VaultJournalStep.BeforeBootstrapCommit); val before = snapshot(f)
            failure(VaultJournalFailure.RecoveryRequired, f.open(bootstrapRecovery = true)); assertEquals(before, snapshot(f))
        }
        VaultJournalFixture().use { f ->
            prepare(f); val saved = File(f.directory, "saved-journal")
            check(f.database.renameTo(saved))
            try { failure(VaultJournalFailure.RecoveryRequired, f.open(bootstrapRecovery = true)); assertFalse(f.database.exists()) }
            finally { check(saved.renameTo(f.database)) }
        }
    }

    @Test fun openKeyLossDoesNotAuthorizeBootstrapReplacement() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val owner = success(f.open()); val status = success(owner.status()); val key = f.epochKey()
            assertTrue(KeystoreRequestMac(f.context).deleteRetired(key) is VaultCryptoResult.Success)
            val before = snapshot(f)
            failure(VaultJournalFailure.EpochKeyUnavailable, owner.repairBootstrap(status.epoch)); f.closeOwner()
            failure(VaultJournalFailure.RecoveryRequired, f.open(bootstrapRecovery = true)); assertEquals(before, snapshot(f))
            success(f.open(recovery = true)); missing(f, key)
        }
    }

    @Test fun exhaustedCountersRefuseBeforeReplacingOrProvisioning() = runBlocking<Unit> {
        for (sql in listOf("UPDATE vault_meta SET revision=${Long.MAX_VALUE - 1}", "UPDATE vault_meta SET revision=${Long.MAX_VALUE}")) {
            VaultJournalFixture().use { f ->
                prepare(f); f.execute(sql); val owner = success(f.open(bootstrapRecovery = true)); val before = snapshot(f)
                failure(VaultJournalFailure.BudgetExceeded, owner.repairBootstrap(success(owner.inspectBootstrapRecovery()).epoch))
                assertEquals(before, snapshot(f)); missing(f, f.epochKey())
            }
        }
        VaultJournalFixture().use { f ->
            prepare(f); f.execute("UPDATE admission_epochs SET ordinal=${Long.MAX_VALUE - 1}")
            f.execute("UPDATE vault_meta SET nextOrdinal=${Long.MAX_VALUE}")
            val owner = success(f.open(bootstrapRecovery = true)); val before = snapshot(f)
            failure(VaultJournalFailure.BudgetExceeded, owner.repairBootstrap(success(owner.inspectBootstrapRecovery()).epoch))
            assertEquals(before, snapshot(f)); missing(f, f.epochKey())
        }
    }

    @Test fun existingValidKeyNeedsOnlyOneRemainingRevision() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            prepare(f, VaultJournalStep.EpochKeyCreated); f.execute("UPDATE vault_meta SET revision=${Long.MAX_VALUE - 1}")
            val owner = success(f.open(bootstrapRecovery = true)); val before = success(owner.inspectBootstrapRecovery())
            assertEquals(Long.MAX_VALUE, success(owner.repairBootstrap(before.epoch)).revision)
            assertEquals(Long.MAX_VALUE, success(owner.repairBootstrap(before.epoch)).revision)
        }
    }

    @Test fun cancellationBeforeAdmissionDoesNothingAndAcceptedRepairFinishesWhileBusy() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            prepare(f); val owner = success(f.open(bootstrapRecovery = true)); val epoch = success(owner.inspectBootstrapRecovery()).epoch
            val before = snapshot(f)
            var attempted = false
            val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
                coroutineContext.cancel(); attempted = true; owner.repairBootstrap(epoch)
            }
            cancelled.cancelAndJoin(); assertTrue(attempted); assertTrue(cancelled.isCancelled); assertEquals(before, snapshot(f))
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.BootstrapReplacementReserved) {
                entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
            } }
            val accepted = launch(Dispatchers.IO) { owner.repairBootstrap(epoch) }
            try {
                check(entered.await(10, TimeUnit.SECONDS)); accepted.cancel()
                failure(VaultJournalFailure.Busy, owner.inspectBootstrapRecovery())
            } finally { release.countDown(); accepted.join(); VaultJournalProbe.callback = null }
            f.closeOwner(); success(f.open(recovery = true))
            assertEquals(2L, counters(f).last()); f.request().use { success(f.stage(it)) }
        }
    }

    @Test fun automaticFinishSharesShapeAndOverflowGuards() = runBlocking<Unit> {
        for (sql in listOf("UPDATE vault_meta SET revision=${Long.MAX_VALUE}",
            "INSERT INTO secret_bindings VALUES(randomblob(16),1,0,NULL,0)", "UPDATE vault_meta SET revision=0.5")) {
            VaultJournalFixture().use { f ->
                prepare(f, VaultJournalStep.EpochKeyCreated); f.execute(sql); val before = snapshot(f)
                if (sql.contains(Long.MAX_VALUE.toString())) {
                    // Normal opening no longer finishes a Preparing epoch for any layout, so the
                    // overflow guard is exercised where the finish still happens: explicit repair.
                    val owner = success(f.open(bootstrapRecovery = true))
                    val pending = success(owner.inspectBootstrapRecovery()).epoch
                    failure(VaultJournalFailure.BudgetExceeded, owner.repairBootstrap(pending))
                    f.closeOwner()
                } else {
                    failure(VaultJournalFailure.RecoveryRequired, f.open(bootstrapRecovery = true))
                }
                assertEquals(before, snapshot(f))
                assertTrue(KeystoreRequestMac(f.context).inspect(f.epochKey()) is VaultCryptoResult.Success)
            }
        }
    }

    @Test fun unsupportedExistingKeyIsNotClassifiedAsMissingOrReplaced() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            prepare(f); val key = f.epochKey()
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(key.alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generator.generateKey()
            val owner = success(f.open(bootstrapRecovery = true)); val before = snapshot(f)
            failure(VaultJournalFailure.RecoveryRequired, owner.repairBootstrap(success(owner.inspectBootstrapRecovery()).epoch))
            assertEquals(before, snapshot(f))
            assertEquals(CryptoFailure.CorruptOrUnsupported, (KeystoreRequestMac(f.context).inspect(key) as VaultCryptoResult.Failure).reason)
        }
    }

    /**
     * The repair was cut after its replacement key was provisioned, so the epoch is still
     * Preparing. Normal opening used to finish it; it no longer finishes a Preparing epoch for
     * any layout, so the resumption happens where the finish still lives — the explicit repair.
     * What matters is unchanged: it adopts the key already provisioned rather than minting a
     * second identity, which would strand the first.
     */
    @Test fun interruptedRepairResumesOnTheProvisionedKeyWithoutAnotherIdentity() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            prepare(f); val owner = success(f.open(bootstrapRecovery = true))
            cut(f, success(owner.inspectBootstrapRecovery()).epoch, VaultJournalStep.BootstrapReplacementKeyCreated)
            val pending = success(owner.inspectBootstrapRecovery()); val key = f.epochKey()
            f.closeOwner(); val reopened = success(f.open(bootstrapRecovery = true))
            val ready = success(reopened.repairBootstrap(pending.epoch))
            assertEquals(pending.epoch, ready.epoch); assertEquals(pending.revision + 1, ready.revision)
            assertEquals(key.id, f.epochKey().id); assertEquals(1L, f.count("admission_epochs"))
        }
    }

    /**
     * Builds the interrupted legacy vault these cases repair.
     *
     * It used to be made by interrupting a normal open, which no longer bootstraps v1 — normal
     * opening requires a generation layout now, so production cannot create this shape at all.
     * The fixture writes the same durable rows instead, which keeps the retained recovery
     * protocol tested without putting a test-only door into the vault's opening path.
     */
    private suspend fun prepare(f: VaultJournalFixture, step: VaultJournalStep = VaultJournalStep.BootstrapReserved) {
        f.createLegacyVault(when (step) {
            VaultJournalStep.BeforeBootstrapCommit -> VaultJournalFixture.LegacyStage.NoRows
            VaultJournalStep.BootstrapReserved -> VaultJournalFixture.LegacyStage.RowsWithoutKey
            VaultJournalStep.EpochKeyCreated -> VaultJournalFixture.LegacyStage.RowsWithKey
            else -> error("No legacy stage corresponds to $step")
        })
    }

    private suspend fun cut(f: VaultJournalFixture, epoch: UUID, step: VaultJournalStep) {
        VaultJournalProbe.callback = { actual, _ -> if (actual == step) throw IOException("synthetic repair interruption") }
        try { failure(VaultJournalFailure.OutcomeUnknown, f.owner!!.repairBootstrap(epoch)) } finally { VaultJournalProbe.callback = null }
    }

    private fun missing(f: VaultJournalFixture, key: EpochKey) {
        assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.context).inspect(key) as VaultCryptoResult.Failure).reason)
    }

    private fun counters(f: VaultJournalFixture): List<Long> = f.query { db ->
        db.prepare("SELECT e.ordinal,m.nextOrdinal,m.retiredThrough,e.state FROM vault_meta m JOIN admission_epochs e ON e.epoch=m.admissionEpoch").use {
            check(it.step()); List(4) { index -> it.getLong(index) }
        }
    }

    private fun snapshot(f: VaultJournalFixture): List<String> = f.query { db ->
        buildList {
            for (sql in listOf("SELECT hex(vaultId)||':'||hex(admissionEpoch)||':'||quote(revision)||':'||quote(nextOrdinal)||':'||quote(retiredThrough) FROM vault_meta ORDER BY id",
                "SELECT hex(epoch)||':'||hex(keyId)||':'||quote(ordinal)||':'||quote(state) FROM admission_epochs ORDER BY ordinal")) {
                db.prepare(sql).use { while (it.step()) add(it.getText(0)) }
            }
            for (table in listOf("secret_operations", "secret_generations", "secret_bindings", "provider_authority")) {
                db.prepare("SELECT COUNT(*) FROM $table").use { check(it.step()); add("$table:${it.getLong(0)}") }
            }
        }
    }
}
