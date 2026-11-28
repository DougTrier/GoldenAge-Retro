/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.os.Bundle
import androidx.sqlite.execSQL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.OwnedSqliteDriver
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Production candidate creation/repair under actual admission, filesystem, Room and Keystore adapters. */
class VaultCandidatePreparerTest {
    @After fun clearProbes() { VaultPreparationProbe.callback = null; VaultJournalProbe.callback = null }

    @Test fun emptyCandidateBecomesReadyWithPredeterminedIdentityAndBoundedFullWriter() = runBlocking<Unit> {
        VaultPreparationFixture.create().use { f ->
            val request = f.request()
            val steps = mutableListOf<VaultPreparationStep>()
            val pages = mutableListOf<Long>()
            var largestSample = 0L
            VaultPreparationProbe.callback = { step, count ->
                steps.add(step)
                if (count > 0) pages.add(count)
                largestSample = maxOf(largestSample, f.root.listFiles()!!.filter { it.isFile }.sumOf { it.length() })
            }
            val ready = success(f.prepare(request))
            VaultPreparationProbe.callback = null
            assertEquals(VaultPreparationStep.entries, steps)
            assertEquals(f.intent.candidate.vault, ready.status.vault)
            assertEquals(1L, ready.status.revision)
            assertTrue(pages.isNotEmpty() && pages.all { it in 1..128 })
            assertTrue(largestSample < VaultCandidateDatabase.WORK_BYTES)
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("stream", "\nPREPARATION pages=$pages sampledPeakBytes=$largestSample " +
                    "allowance=${VaultCandidateDatabase.WORK_BYTES}\n")
            })
            assertEquals(256, Os.lstat(File(f.root, "journal.anchor").path).st_mode and 511)
            assertTrue(File(f.root, "records").list()!!.isEmpty())
            f.assertPreserved()
            assertEquals(0, descriptors(f))
            failure(VaultJournalFailure.Conflict, f.prepare(request))
            val repeated = success(f.prepare())
            assertEquals(ready.status.epoch, repeated.status.epoch)
            assertEquals(ready.status.revision, repeated.status.revision)
            assertEquals(0, descriptors(f))
        }
    }

    @Test fun everyInjectedBoundaryRetainsMaterialAndFreshObservationResumes() = runBlocking<Unit> {
        for (cut in VaultPreparationStep.entries) VaultPreparationFixture.create().use { f ->
            var reached = false
            VaultPreparationProbe.callback = { step, _ ->
                if (step == cut) { reached = true; throw IOException("synthetic preparation interruption") }
            }
            failure(VaultJournalFailure.OutcomeUnknown, f.prepare())
            VaultPreparationProbe.callback = null
            assertTrue(cut.name, reached)
            f.assertPreserved()
            assertEquals(0, descriptors(f))
            val ready = success(f.prepare())
            assertEquals(f.intent.candidate.vault, ready.status.vault)
            f.assertPreserved()
            assertEquals(0, descriptors(f))
        }
    }

    @Test fun existingOnlyRoomDriverCannotCreateMissingOrFollowFinalLink() {
        VaultArchiveFixture().use { f ->
            val absent = File(f.sandbox.canonicalFile, "missing.db")
            OwnedSqliteDriver(existingOnly = true).use { driver ->
                try { driver.open(absent.path).close(); fail("Missing database created") }
                catch (_: android.database.SQLException) { }
                assertFalse(absent.exists())
                Os.symlink(f.marker.path, absent.path)
                try { driver.open(absent.path).close(); fail("Final link followed") }
                catch (_: android.database.SQLException) { }
                assertArrayEquals(f.retained, f.marker.readBytes())
            }
        }
    }

    @Test fun everyExactAnchorPrefixFinishesInTheSameInode() = runBlocking<Unit> {
        for (length in 0..21) VaultPreparationFixture.create().use { f ->
            stoppedSeed(f)
            val before = checkNotNull(f.row())
            val anchor = File(f.root, "journal.anchor")
            val vault = checkNotNull(f.intent.candidate.vault)
            val bytes = ByteBuffer.allocate(21).putInt(0x47525649).put(1)
                .putLong(vault.mostSignificantBits).putLong(vault.leastSignificantBits).array()
            VaultArchiveFixture.write(anchor, bytes.copyOf(length))
            val inode = Os.lstat(anchor.path).st_ino
            val result = success(f.prepare())
            assertEquals(inode, Os.lstat(anchor.path).st_ino)
            assertArrayEquals(bytes, anchor.readBytes())
            assertNotEquals(before.epoch, result.status.epoch)
            assertEquals(CryptoFailure.MissingKey,
                (KeystoreRequestMac(f.context).inspect(EpochKey(before.key)) as VaultCryptoResult.Failure).reason)
            f.assertPreserved()
        }
    }

    @Test fun wrongPrefixSealedPartialAndUnexpectedModeRefuseWithoutReplacingBytes() = runBlocking<Unit> {
        for (kind in 0..2) VaultPreparationFixture.create().use { f ->
            stoppedSeed(f)
            val anchor = File(f.root, "journal.anchor")
            val bytes = if (kind == 0) byteArrayOf(99) else byteArrayOf(0x47)
            VaultArchiveFixture.write(anchor, bytes)
            val readable = f.request()
            if (kind > 0) Os.chmod(anchor.path, if (kind == 1) 256 else 128)
            val inode = Os.lstat(anchor.path).st_ino
            try {
                assertTrue(f.prepare(if (kind == 2) readable else f.request()) is VaultJournalResult.Failure)
                assertEquals(inode, Os.lstat(anchor.path).st_ino)
            } finally { Os.chmod(anchor.path, 384) }
            assertArrayEquals(bytes, anchor.readBytes())
            f.assertPreserved()
        }
    }

    @Test fun lostOpenAnchorOrAnchoredDatabaseNeverBecomesFresh() = runBlocking<Unit> {
        for (anchorLost in listOf(false, true)) VaultPreparationFixture.create().use { f ->
            val ready = success(f.prepare())
            val before = checkNotNull(f.row())
            val lost = if (anchorLost) File(f.root, "journal.anchor") else f.database
            val retained = File(f.layout.sandbox, "retained-lost-file")
            Os.rename(lost.path, retained.path)
            val bytes = retained.readBytes()
            assertTrue(f.prepare() is VaultJournalResult.Failure)
            assertFalse(lost.exists())
            assertArrayEquals(bytes, retained.readBytes())
            assertEquals(ready.status.epoch, before.epoch)
            assertTrue(KeystoreRequestMac(f.context).inspect(EpochKey(before.key)) is VaultCryptoResult.Success)
            f.assertPreserved()
        }
    }

    @Test fun missingCommittedMetadataAndNonemptyRecordsAreNeverReset() = runBlocking<Unit> {
        for (records in listOf(false, true)) VaultPreparationFixture.create().use { f ->
            stoppedSeed(f)
            if (records) {
                val bundle = File(f.root, "records/${java.util.UUID.randomUUID()}.record")
                VaultArchiveFixture.mkdir(bundle)
            } else BundledSQLiteDriver().open(f.database.path).use { it.execSQL("DELETE FROM vault_meta") }
            val bytes = f.database.readBytes()
            assertTrue(f.prepare() is VaultJournalResult.Failure)
            assertArrayEquals(bytes, f.database.readBytes())
            assertFalse(File(f.root, "journal.anchor").exists())
            f.assertPreserved()
        }
    }

    @Test fun preservedSourcesAndControlsAreRecheckedBeforeAnchorAndKeyCreation() = runBlocking<Unit> {
        for (control in listOf(false, true)) VaultPreparationFixture.create().use { f ->
            val changed = if (control) File(f.layout.container, "replacement.bin") else
                File(f.layout.container, "${java.util.UUID(0, 10)}/journal.db")
            VaultPreparationProbe.callback = { step, _ ->
                if (step == VaultPreparationStep.SeedSynced) VaultArchiveFixture.write(changed, byteArrayOf(99))
            }
            failure(VaultJournalFailure.OutcomeUnknown, f.prepare())
            VaultPreparationProbe.callback = null
            assertArrayEquals(byteArrayOf(99), changed.readBytes())
            assertFalse(File(f.root, "journal.anchor").exists())
            val row = checkNotNull(f.row())
            assertEquals(CryptoFailure.MissingKey,
                (KeystoreRequestMac(f.context).inspect(EpochKey(row.key)) as VaultCryptoResult.Failure).reason)
        }
    }

    @Test fun substitutedCandidateBeforeProvisioningCannotReceiveOrCreateAKey() = runBlocking<Unit> {
        VaultPreparationFixture.create().use { f ->
            val retained = File(f.layout.sandbox, "retained-candidate")
            var seed: VaultPreparationFixture.Row? = null
            VaultPreparationProbe.callback = { step, _ -> if (step == VaultPreparationStep.BeforeKeyProvision) {
                seed = f.row()
                Os.rename(f.root.path, retained.path)
                VaultArchiveFixture.mkdir(f.root)
            } }
            failure(VaultJournalFailure.OutcomeUnknown, f.prepare())
            VaultPreparationProbe.callback = null
            assertTrue(f.root.list()!!.isEmpty())
            assertTrue(File(retained, "journal.db").isFile)
            assertEquals(CryptoFailure.MissingKey,
                (KeystoreRequestMac(f.context).inspect(EpochKey(checkNotNull(seed).key)) as VaultCryptoResult.Failure).reason)
            f.assertPreserved()
            assertEquals(0, descriptors(f))
        }
    }

    @Test fun actualPermissionDenialAndInjectedEnospcRetainRecoverablePreparation() = runBlocking<Unit> {
        VaultPreparationFixture.create().use { f ->
            Os.chmod(f.root.path, 320)
            try { failure(VaultJournalFailure.OutcomeUnknown, f.prepare()) }
            finally { Os.chmod(f.root.path, 448) }
            assertTrue(f.root.list()!!.isEmpty())
            success(f.prepare()); f.assertPreserved()
        }
        VaultPreparationFixture.create().use { f ->
            VaultPreparationProbe.callback = { step, _ -> if (step == VaultPreparationStep.BeforeSeedRows) {
                throw ErrnoException("synthetic", OsConstants.ENOSPC)
            } }
            failure(VaultJournalFailure.OutcomeUnknown, f.prepare())
            VaultPreparationProbe.callback = null
            success(f.prepare()); f.assertPreserved()
        }
    }

    @Test fun candidateAndAggregateByteLimitsRefuseWithoutAutomaticDeletion() = runBlocking<Unit> {
        VaultPreparationFixture.create(sourceSize = VaultSourceInspection.MAX_JOURNAL_BYTES -
            VaultCandidateDatabase.WORK_BYTES + 1, historicalIntent = true).use { f ->
            failure(VaultJournalFailure.BudgetExceeded, f.prepare())
            assertTrue(f.root.list()!!.isEmpty())
            assertEquals(f.intent.sources.single().manifest, f.layout.observe().roots
                .single { it.identity.root != f.intent.candidate.root }.manifest)
        }
        VaultPreparationFixture.create().use { f ->
            stoppedSeed(f)
            val excess = File(f.root, "journal.db-journal")
            java.io.RandomAccessFile(excess, "rw").use { it.setLength(VaultCandidateDatabase.MAX_FILES_BYTES) }
            Os.chmod(excess.path, 384)
            failure(VaultJournalFailure.BudgetExceeded, f.prepare())
            assertEquals(VaultCandidateDatabase.MAX_FILES_BYTES, excess.length())
            assertFalse(File(f.root, "journal.anchor").exists())
            f.assertPreserved()
        }
    }

    @Test fun populatedFreelistBeyondPageLimitCannotProvisionAKey() = runBlocking<Unit> {
        VaultPreparationFixture.create().use { f ->
            stoppedSeed(f)
            val before = checkNotNull(f.row())
            BundledSQLiteDriver().open(f.database.path).use { db ->
                val autoVacuum = db.prepare("PRAGMA auto_vacuum").use {
                    assertTrue(it.step()); it.getLong(0)
                }
                // Disable automatic page reclamation in this synthetic bloated fixture only.
                db.execSQL("PRAGMA auto_vacuum=NONE")
                db.execSQL("VACUUM")
                db.execSQL("WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<20000) " +
                    "INSERT INTO secret_bindings SELECT randomblob(16),1,0,NULL,0 FROM n")
                db.execSQL("DELETE FROM secret_bindings")
                db.prepare("PRAGMA page_count").use {
                    assertTrue(it.step()); assertTrue("Bloated fixture pages=${it.getLong(0)}", it.getLong(0) > 128)
                    InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                        putString("stream", "\nPREPARATION_BUDGET autoVacuumBefore=$autoVacuum " +
                            "oversizedPages=${it.getLong(0)} maximumPages=128\n")
                    })
                }
            }
            failure(VaultJournalFailure.BudgetExceeded, f.prepare())
            assertEquals(before, f.row())
            assertEquals(CryptoFailure.MissingKey,
                (KeystoreRequestMac(f.context).inspect(EpochKey(before.key)) as VaultCryptoResult.Failure).reason)
            f.assertPreserved()
        }
    }

    @Test fun cancelledAdmissionHasNoEffectsAndAdmittedCancellationKeepsOpeningExclusive() = runBlocking<Unit> {
        VaultPreparationFixture.create().use { f ->
            val request = f.request()
            launch { currentCoroutineContext().cancel(); f.prepare(request) }.join()
            assertTrue(f.root.list()!!.isEmpty())
            val reached = CountDownLatch(1); val release = CountDownLatch(1)
            VaultPreparationProbe.callback = { step, _ -> if (step == VaultPreparationStep.SeedSynced) {
                reached.countDown(); check(release.await(10, TimeUnit.SECONDS))
            } }
            val writer = launch(Dispatchers.Default) { f.prepare(request) }
            try {
                assertTrue(reached.await(10, TimeUnit.SECONDS))
                failure(VaultJournalFailure.Busy, VaultJournal.open(f.context))
                failure(VaultJournalFailure.Busy, f.prepare(request))
                writer.cancel()
            } finally { release.countDown(); writer.join() }
            VaultPreparationProbe.callback = null
            val row = checkNotNull(f.row())
            assertEquals(row.epoch, success(f.prepare()).status.epoch)
            FileInputStream(f.layout.marker).use { assertTrue(descriptors(f) > 0) }
            assertEquals(0, descriptors(f))
            f.assertPreserved()
        }
    }

    @Test fun cachedOwnerRefusesPreparationBeforeAnyCandidateAccess() = runBlocking<Unit> {
        VaultJournalFixture().use { owner -> VaultPreparationFixture.create().use { f ->
            success(owner.open())
            failure(VaultJournalFailure.Busy, VaultJournal.prepareReplacementCandidate(owner.context, f.request()))
            assertTrue(f.root.list()!!.isEmpty())
            owner.closeOwner()
            success(f.prepare()); f.assertPreserved()
        } }
    }

    @Test fun anchorLossImmediatelyBeforeFreshOrRepairProvisioningNeverCreatesAKey() = runBlocking<Unit> {
        for (repair in listOf(false, true)) VaultPreparationFixture.create().use { f ->
            if (repair) stoppedSeed(f)
            if (repair) VaultJournalProbe.callback = { step, _ ->
                if (step == VaultJournalStep.BootstrapReplacementReserved) {
                    check(File(f.root, "journal.anchor").delete())
                }
            } else VaultPreparationProbe.callback = { step, _ ->
                if (step == VaultPreparationStep.BeforeKeyProvision) {
                    check(File(f.root, "journal.anchor").delete())
                }
            }
            failure(VaultJournalFailure.OutcomeUnknown, f.prepare())
            VaultPreparationProbe.callback = null; VaultJournalProbe.callback = null
            val row = checkNotNull(f.row())
            val key = KeystoreRequestMac(f.context).inspect(EpochKey(row.key))
            assertTrue("No key may be provisioned after its anchor disappears", key is VaultCryptoResult.Failure)
            assertEquals(CryptoFailure.MissingKey, (key as VaultCryptoResult.Failure).reason)
            f.assertPreserved()
        }
    }

    @Test fun replacingAnchorWithIdenticalBytesStillRefusesBeforeProvisioning() = runBlocking<Unit> {
        VaultPreparationFixture.create().use { f ->
            val anchor = File(f.root, "journal.anchor")
            val retained = File(f.layout.sandbox, "retained-anchor")
            VaultPreparationProbe.callback = { step, _ -> if (step == VaultPreparationStep.BeforeKeyProvision) {
                val bytes = anchor.readBytes()
                Os.rename(anchor.path, retained.path)
                VaultArchiveFixture.write(anchor, bytes)
                Os.chmod(anchor.path, 256)
            } }
            failure(VaultJournalFailure.OutcomeUnknown, f.prepare())
            VaultPreparationProbe.callback = null
            assertArrayEquals(retained.readBytes(), anchor.readBytes())
            assertNotEquals(Os.lstat(retained.path).st_ino, Os.lstat(anchor.path).st_ino)
            val row = checkNotNull(f.row())
            assertEquals(CryptoFailure.MissingKey,
                (KeystoreRequestMac(f.context).inspect(EpochKey(row.key)) as VaultCryptoResult.Failure).reason)
            f.assertPreserved()
        }
    }

    @Test fun anchorLossBeforeOpenCommitRollsBackOpenAndKeepsTheAlreadyProvisionedKey() = runBlocking<Unit> {
        VaultPreparationFixture.create().use { f ->
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.BeforeBootstrapRecoveryOpenCommit) {
                check(File(f.root, "journal.anchor").delete())
            } }
            failure(VaultJournalFailure.OutcomeUnknown, f.prepare())
            VaultJournalProbe.callback = null
            val before = checkNotNull(f.row())
            BundledSQLiteDriver().open(f.database.path).use { db ->
                db.prepare("SELECT state FROM admission_epochs").use { assertTrue(it.step()); assertEquals(1L, it.getLong(0)) }
            }
            assertTrue(KeystoreRequestMac(f.context).inspect(EpochKey(before.key)) is VaultCryptoResult.Success)
            val ready = success(f.prepare())
            assertEquals(before.epoch, ready.status.epoch)
            assertEquals(before.key, checkNotNull(f.row()).key)
            f.assertPreserved()
        }
    }

    private suspend fun stoppedSeed(f: VaultPreparationFixture) {
        VaultPreparationProbe.callback = { step, _ -> if (step == VaultPreparationStep.SeedSynced) {
            throw IOException("synthetic lost reservation")
        } }
        failure(VaultJournalFailure.OutcomeUnknown, f.prepare())
        VaultPreparationProbe.callback = null
    }

    private fun descriptors(f: VaultPreparationFixture): Int {
        val prefix = f.layout.sandbox.canonicalPath + "/"
        return checkNotNull(File("/proc/self/fd").list()).count { name ->
            try { Os.readlink("/proc/self/fd/$name").startsWith(prefix) } catch (_: ErrnoException) { false }
        }
    }
}
