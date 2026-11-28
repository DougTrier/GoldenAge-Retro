/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.system.Os
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Injected boundary failures are not process-death, disk-power-loss or reference-CAS qualification. */
class VaultJournalRecoveryTest {
    @Test fun beforeBootstrapCommitRequiresRecoveryWithoutReset() = bootstrapCut(VaultJournalStep.BeforeBootstrapCommit, false)
    @Test fun bootstrapReservedMissingKeyIsNeverRegenerated() = bootstrapCut(VaultJournalStep.BootstrapReserved, false)
    @Test fun epochKeyCreatedCanFinishItsReservedTransition() = bootstrapCut(VaultJournalStep.EpochKeyCreated, true)
    @Test fun beforeEpochOpenCommitReconcilesWithoutNewKey() = bootstrapCut(VaultJournalStep.BeforeEpochOpenCommit, true)
    @Test fun epochOpenLostReplyReopensSameCommittedEpoch() = bootstrapCut(VaultJournalStep.EpochOpened, true)

    /**
     * An interrupted legacy bootstrap, resumed through the door its state actually has.
     *
     * Normal opening no longer adopts a v1 layout at all, and it no longer finishes a Preparing
     * epoch for any layout, so each state has exactly one entry: a Preparing epoch is completed
     * by explicit repair, an Open one by existing-only recovery, and a rolled-back bootstrap has
     * nothing to admit. The anchor and operation-count assertions are unchanged, because what
     * the resumption must not do has not changed.
     */
    private fun bootstrapCut(step: VaultJournalStep, resumable: Boolean) = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            f.createLegacyVault(when (step) {
                VaultJournalStep.BeforeBootstrapCommit -> VaultJournalFixture.LegacyStage.NoRows
                VaultJournalStep.BootstrapReserved -> VaultJournalFixture.LegacyStage.RowsWithoutKey
                // The open-commit rolled back, so the durable state is the one the key
                // creation left behind: a Preparing epoch whose key already exists.
                VaultJournalStep.EpochKeyCreated,
                VaultJournalStep.BeforeEpochOpenCommit -> VaultJournalFixture.LegacyStage.RowsWithKey
                VaultJournalStep.EpochOpened -> VaultJournalFixture.LegacyStage.RowsOpenWithKey
                else -> error("No legacy stage corresponds to $step")
            })
            val anchor = File(f.directory, "journal.anchor").readBytes()
            // Whatever the state, a legacy layout is never adopted by normal opening.
            failure(VaultJournalFailure.RecoveryRequired, f.open())
            if (resumable) {
                val key = f.epochKey()
                if (step == VaultJournalStep.EpochOpened) {
                    success(f.open(recovery = true))
                } else {
                    val owner = success(f.open(bootstrapRecovery = true))
                    success(owner.repairBootstrap(success(owner.inspectBootstrapRecovery()).epoch))
                }
                assertEquals(key.id, f.epochKey().id)
                assertEquals(1L, f.count("admission_epochs"))
                f.closeOwner()
            } else if (step == VaultJournalStep.BeforeBootstrapCommit) {
                failure(VaultJournalFailure.RecoveryRequired, f.open(bootstrapRecovery = true))
            } else {
                // A reserved epoch whose key never existed is inspectable, and repairing it mints
                // a fresh identity rather than regenerating the alias that was never created.
                val owner = success(f.open(bootstrapRecovery = true))
                val observed = success(owner.inspectBootstrapRecovery())
                assertNotEquals(observed.epoch, success(owner.repairBootstrap(observed.epoch)).epoch)
                f.closeOwner()
            }
            assertArrayEquals(anchor, File(f.directory, "journal.anchor").readBytes())
            assertEquals(0L, f.count("secret_operations"))
        }
    }

    @Test fun reservedGenerationBeforeKeyCreationRequiresReentry() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.OperationReserved) throw IOException("synthetic boundary") }
                failure(VaultJournalFailure.OutcomeUnknown, f.stage(request))
                VaultJournalProbe.callback = null
                val key = f.generationKey(); val generation = f.generationId()
                success(f.reopen())
                failure(VaultJournalFailure.ReauthenticationRequired, f.stage(request))
                assertEquals(generation, f.generationId())
                assertEquals(CryptoFailure.MissingKey, (KeystoreRecords(f.context).inspect(key) as VaultCryptoResult.Failure).reason)
            }
        }
    }

    @Test fun keyCreationLostReplyResumesSameGeneration() = stageCut(VaultJournalStep.GenerationKeyCreated)
    @Test fun publishedRecordBeforeStageTransactionResumesExactly() = stageCut(VaultJournalStep.RecordPublished)
    @Test fun stageCommitRollbackPreservesPublishedCiphertext() = stageCut(VaultJournalStep.BeforeStageCommit)
    @Test fun committedStageLostReplyReturnsSameHistoricalStage() = stageCut(VaultJournalStep.StageCommitted)

    private fun stageCut(cut: VaultJournalStep) = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("synthetic boundary") }
                failure(VaultJournalFailure.OutcomeUnknown, f.stage(request))
                VaultJournalProbe.callback = null
                val generation = f.generationId(); val key = f.generationKey()
                val bytes = f.record().takeIf { it.exists() }?.readBytes()
                success(f.reopen())
                assertEquals(generation, success(f.stage(request)).context.generation)
                assertEquals(key.id, f.generationKey().id)
                if (bytes != null) assertArrayEquals(bytes, f.record().readBytes())
                assertEquals(1L, f.count("secret_operations"))
            }
        }
    }

    @Test fun emptyPendingBundleRemainsExplicitRecovery() = fileCut(VaultFileStep.PendingCreated, false)
    @Test fun partialCiphertextRemainsExplicitRecovery() = fileCut(VaultFileStep.PartialWritten, false)
    @Test fun syncedPendingCiphertextResumesWithoutReencryption() = fileCut(VaultFileStep.FileSynced, true)
    @Test fun renameLostReplyResumesWithoutReencryption() = fileCut(VaultFileStep.Renamed, true)
    @Test fun directorySyncLostReplyResumesWithoutReencryption() = fileCut(VaultFileStep.PublicationSynced, true)

    private fun fileCut(cut: VaultFileStep, resumable: Boolean) = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                VaultFileProbe.callback = { if (it == cut) throw IOException("synthetic boundary") }
                failure(VaultJournalFailure.OutcomeUnknown, f.stage(request))
                VaultFileProbe.callback = null
                val generation = f.generationId(); val final = f.record()
                val pending = File(final.parentFile!!.path.replace(".record", ".pending"), "envelope.bin")
                val retained = if (final.exists()) final else pending
                val before = if (retained.exists()) retained.readBytes() else null
                success(f.reopen())
                if (resumable) {
                    assertEquals(generation, success(f.stage(request)).context.generation)
                    assertArrayEquals(before, final.readBytes())
                } else {
                    failure(VaultJournalFailure.RecoveryRequired, f.stage(request))
                    assertTrue(retained.parentFile!!.exists())
                    if (before != null) assertArrayEquals(before, retained.readBytes())
                }
            }
        }
    }

    @Test fun lockSidecarCannotBeASymlink() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            val victim = File(f.sandbox, "synthetic-neighbor"); val bytes = byteArrayOf(1, 6, 7); victim.writeBytes(bytes)
            val lock = File(f.directory, "journal.db.lck")
            assertTrue(lock.delete()); Os.symlink(victim.path, lock.path)
            failure(VaultJournalFailure.RecoveryRequired, f.owner!!.status())
            assertArrayEquals(bytes, victim.readBytes())
        }
    }

    @Test fun unexpectedJournalMemberIsPreservedAndRejected() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val extra = File(f.directory, "unexpected"); extra.writeBytes(byteArrayOf(7))
            failure(VaultJournalFailure.RecoveryRequired, f.owner!!.status())
            assertArrayEquals(byteArrayOf(7), extra.readBytes())
        }
    }

    @Test fun cancellationBeforeAdmissionCreatesNoOperation() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                val job = launch { currentCoroutineContext().cancel(); f.owner!!.stage(request) }
                job.join(); assertTrue(job.isCancelled); assertEquals(0L, f.count("secret_operations"))
            }
        }
    }

    @Test fun admittedCancellationFinishesFrozenRequestAndRefusesConcurrentCall() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                f.request().use { second ->
                    val retry = checkNotNull(request.frozenCopy())
                    retry.use {
                        val entered = CountDownLatch(1); val release = CountDownLatch(1); val committed = CountDownLatch(1)
                        VaultJournalProbe.callback = { step, _ ->
                            if (step == VaultJournalStep.GenerationKeyCreated) {
                                entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
                            }
                            if (step == VaultJournalStep.StageCommitted) committed.countDown()
                        }
                        val job = launch(Dispatchers.IO) { f.owner!!.stage(request) }
                        try {
                            assertTrue(entered.await(10, TimeUnit.SECONDS))
                            failure(VaultJournalFailure.Busy, f.owner!!.stage(second))
                            request.close(); job.cancel()
                        } finally { release.countDown() }
                        job.join(); assertTrue(committed.await(10, TimeUnit.SECONDS)); assertTrue(job.isCancelled)
                        VaultJournalProbe.callback = null
                        success(f.stage(retry)); assertEquals(1L, f.count("secret_operations"))
                    }
                }
            }
        }
    }
}
