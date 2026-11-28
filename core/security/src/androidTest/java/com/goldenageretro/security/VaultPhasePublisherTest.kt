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
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*
import java.io.FileInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** First publication and historical completion have distinct readiness/recovery requirements. */
class VaultPhasePublisherTest {
    @After fun clearProbes() { VaultPhaseProbe.callback = null; VaultPublicationProbe.callback = null }

    @Test fun actualSelectionThenCompletionPreservesCandidateKeysAndSources() = runBlocking<Unit> {
        VaultPhaseFixture.create(VaultPhaseKind.Selection).use { f ->
            val row = f.prepared.row()
            for (kind in VaultPhaseKind.entries) {
                success(f.publish(kind)); f.checkPublished(kind)
                success(f.publish(kind)); f.checkPublished(kind)
                assertEquals(row, f.prepared.row())
            }
            assertNull(VaultPhasePublication.create(f.layout.observe(), f.intent, VaultPhaseKind.Selection))
        }
    }

    @Test fun everyPublicationFaultRetainsExactMaterialAndFreshRequestResumes() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) for (cut in VaultPublicationStep.entries) {
            VaultPhaseFixture.create(kind).use { f ->
                var hit = false
                VaultPublicationProbe.callback = { if (it == cut) { hit = true; throw IOException("synthetic") } }
                failure(VaultJournalFailure.OutcomeUnknown, f.publish(kind))
                VaultPublicationProbe.callback = null
                assertTrue("$kind/$cut", hit); f.checkPreserved()
                success(f.publish(kind)); f.checkPublished(kind)
            }
        }
    }

    @Test fun readinessAndSynchronizationFaultsNeverSelectAnUnreadyCandidate() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) for (cut in VaultPhaseStep.entries) {
            VaultPhaseFixture.create(kind).use { f ->
                var hit = false
                VaultPhaseProbe.callback = { if (it == cut) { hit = true; throw IOException("synthetic") } }
                failure(VaultJournalFailure.OutcomeUnknown, f.publish(kind))
                VaultPhaseProbe.callback = null
                assertTrue("$kind/$cut", hit); assertFalse(f.target(kind).exists()); f.checkPreserved()
                success(f.publish(kind)); f.checkPublished(kind)
            }
        }
    }

    @Test fun historicalCompletionPreservesPopulatedCandidateAndMissingFormerKey() = runBlocking<Unit> {
        VaultPhaseFixture.create(VaultPhaseKind.Completion).use { f ->
            success(f.publish(VaultPhaseKind.Completion))
            val row = checkNotNull(f.prepared.row())
            val later = File(f.root, "records/${java.util.UUID.randomUUID()}.record")
            VaultArchiveFixture.mkdir(later)
            val bytes = byteArrayOf(9, 8, 7, 6)
            VaultArchiveFixture.write(File(later, "envelope.bin"), bytes)
            assertTrue(KeystoreRequestMac(f.context).deleteRetired(EpochKey(row.key)) is VaultCryptoResult.Success)
            val before = f.layout.observe().roots.map { it.manifest }
            val stage = f.layout.source(VaultControlSlot.CompletedPending, null)
            val inode = Os.lstat(f.target(VaultPhaseKind.Completion).path).st_ino
            success(f.publish(VaultPhaseKind.Completion)); f.checkPublished(VaultPhaseKind.Completion)
            assertFalse(stage.exists()); assertEquals(inode, Os.lstat(f.target(VaultPhaseKind.Completion).path).st_ino)
            assertEquals(before, f.layout.observe().roots.map { it.manifest })
            assertArrayEquals(bytes, File(later, "envelope.bin").readBytes())
            assertEquals(CryptoFailure.MissingKey,
                (KeystoreRequestMac(f.context).inspect(EpochKey(row.key)) as VaultCryptoResult.Failure).reason)
        }
    }

    @Test fun everyPrefixOfMaximumControlsPublishesInTheObservedFileInode() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) VaultPhaseFixture.create(kind, maximum = true).use { f ->
            val bytes = kind.bytes(f.intent)
            assertEquals(3, f.intent.sources.size)
            for (length in 0..bytes.size) {
                val stage = f.layout.source(kind.pending, bytes.copyOf(length))
                val inode = Os.lstat(File(stage, "record.bin").path).st_ino
                success(f.publish(kind)); f.checkPublished(kind)
                assertEquals(inode, Os.lstat(f.target(kind).path).st_ino)
                check(f.target(kind).delete()) // Exact successful synthetic result; reset only this fixture's control.
            }
        }
    }

    @Test fun existingValidPriorControlPairIsReplacedOnlyInItsOwnPhase() = runBlocking<Unit> {
        VaultPhaseFixture.create(VaultPhaseKind.Selection, prior = true).use { f ->
            val oldCompletion = File(f.layout.container, "completed.bin").readBytes()
            success(f.publish(VaultPhaseKind.Selection)); f.checkPublished(VaultPhaseKind.Selection)
            assertArrayEquals(oldCompletion, File(f.layout.container, "completed.bin").readBytes())
            success(f.publish(VaultPhaseKind.Completion)); f.checkPublished(VaultPhaseKind.Completion)
        }
    }

    @Test fun changedPrefixAndSimultaneousStagesAreNeverReinterpreted() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) VaultPhaseFixture.create(kind).use { f ->
            val bytes = kind.bytes(f.intent).copyOf(12)
            val stage = f.layout.source(kind.pending, bytes)
            val request = f.request(kind)
            val wrong = bytes.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
            VaultArchiveFixture.write(File(stage, "record.bin"), wrong)
            failure(VaultJournalFailure.Conflict, VaultJournal.publishReplacementPhase(f.context, request))
            assertNull(VaultPhasePublication.create(f.layout.observe(), f.intent, kind))
            assertArrayEquals(wrong, File(stage, "record.bin").readBytes())
        }
        VaultPhaseFixture.create(VaultPhaseKind.Completion).use { f ->
            f.layout.source(VaultControlSlot.SelectedPending, null)
            assertNull(VaultPhasePublication.create(f.layout.observe(), f.intent, VaultPhaseKind.Completion))
            success(f.publish(VaultPhaseKind.Selection)) // Finish only the exact leftover selected stage first.
            f.layout.source(VaultControlSlot.CompletedPending, null)
            f.layout.source(VaultControlSlot.SelectedPending, null)
            assertNull(VaultPhasePublication.create(f.layout.observe(), f.intent, VaultPhaseKind.Completion))
            assertNull(VaultPhasePublication.create(f.layout.observe(), f.intent, VaultPhaseKind.Selection))
        }
    }

    @Test fun changedRetainedSourceOrOtherControlBeforeRenameRefusesAndPreservesChanges() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) for (control in listOf(false, true)) VaultPhaseFixture.create(kind).use { f ->
            val target = if (control) File(f.layout.container, "replacement.bin")
                else File(f.layout.container, "${java.util.UUID(0, 10)}/journal.db")
            val changed = byteArrayOf(66, 77, 88)
            VaultPublicationProbe.callback = { if (it == VaultPublicationStep.BeforePublish) {
                VaultArchiveFixture.write(target, changed)
            } }
            failure(VaultJournalFailure.OutcomeUnknown, f.publish(kind)); VaultPublicationProbe.callback = null
            assertArrayEquals(changed, target.readBytes()); assertFalse(f.target(kind).exists())
            assertTrue(f.stage(kind).exists())
        }
    }

    @Test fun identicalDatabaseBytesInANewInodeCannotCrossPublication() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) VaultPhaseFixture.create(kind).use { f ->
            val db = f.prepared.database; val retained = File(f.layout.sandbox, "retained-db")
            VaultPublicationProbe.callback = { if (it == VaultPublicationStep.BeforePublish) {
                Os.rename(db.path, retained.path); VaultArchiveFixture.write(db, retained.readBytes())
            } }
            failure(VaultJournalFailure.OutcomeUnknown, f.publish(kind)); VaultPublicationProbe.callback = null
            assertFalse(f.target(kind).exists()); assertTrue(retained.exists())
        }
    }

    @Test fun missingAndDamagedCandidateJournalsAreNeverInitializedByPublication() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) for (missing in listOf(false, true)) VaultPhaseFixture.create(kind).use { f ->
            val db = f.prepared.database
            if (missing) check(db.delete()) else VaultArchiveFixture.write(db, byteArrayOf(1, 3, 5))
            failure(VaultJournalFailure.OutcomeUnknown, f.publish(kind))
            assertFalse(f.target(kind).exists()); assertFalse(f.stage(kind).exists())
            if (missing) assertFalse(db.exists()) else assertArrayEquals(byteArrayOf(1, 3, 5), db.readBytes())
        }
    }

    @Test fun keyLossBeforeRenameOrAcknowledgmentNeverProvisionsOrReportsSuccess() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) for (cut in listOf(VaultPublicationStep.BeforePublish,
            VaultPublicationStep.Verified)) VaultPhaseFixture.create(kind).use { f ->
            val row = checkNotNull(f.prepared.row())
            VaultPublicationProbe.callback = { if (it == cut) {
                assertTrue(KeystoreRequestMac(f.context).deleteRetired(EpochKey(row.key)) is VaultCryptoResult.Success)
            } }
            failure(VaultJournalFailure.OutcomeUnknown, f.publish(kind)); VaultPublicationProbe.callback = null
            assertEquals(cut == VaultPublicationStep.Verified, f.target(kind).exists())
            assertEquals(CryptoFailure.MissingKey,
                (KeystoreRequestMac(f.context).inspect(EpochKey(row.key)) as VaultCryptoResult.Failure).reason)
            assertEquals(row, f.prepared.row()); f.checkPreserved()
        }
    }

    @Test fun substitutedOrNonemptyStageCannotBeRemovedAsCleanup() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) for (substitute in listOf(false, true)) VaultPhaseFixture.create(kind).use { f ->
            VaultPublicationProbe.callback = { if (it == VaultPublicationStep.BeforeStageRemoval) {
                if (substitute) {
                    Os.rename(f.stage(kind).path, File(f.layout.sandbox, "retained-stage").path)
                    VaultArchiveFixture.mkdir(f.stage(kind))
                } else VaultArchiveFixture.write(File(f.stage(kind), "record.bin"), byteArrayOf(99))
            } }
            failure(VaultJournalFailure.OutcomeUnknown, f.publish(kind)); VaultPublicationProbe.callback = null
            assertTrue(f.stage(kind).exists()); assertArrayEquals(kind.bytes(f.intent), f.target(kind).readBytes())
        }
    }

    @Test fun actualDirectoryDenialAndInjectedNoSpaceRetainRecoverableControl() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) VaultPhaseFixture.create(kind).use { f ->
            val request = f.request(kind)
            Os.chmod(f.layout.container.path, 320) // 0500 permits observation but forbids stage creation.
            try { failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.publishReplacementPhase(f.context, request)) }
            finally { Os.chmod(f.layout.container.path, 448) }
            assertFalse(f.target(kind).exists())
            VaultPublicationProbe.callback = { if (it == VaultPublicationStep.BeforeFileSync) {
                throw android.system.ErrnoException("synthetic", android.system.OsConstants.ENOSPC)
            } }
            failure(VaultJournalFailure.OutcomeUnknown, f.publish(kind)); VaultPublicationProbe.callback = null
            assertTrue(f.stage(kind).exists()); f.checkPreserved()
            success(f.publish(kind)); f.checkPublished(kind)
        }
    }

    @Test fun cancelledAdmissionAndConcurrentOwnerPreserveOnePublicationLane() = runBlocking<Unit> {
        VaultPhaseFixture.create(VaultPhaseKind.Selection).use { f ->
            val kind = VaultPhaseKind.Selection; val request = f.request(kind)
            launch { currentCoroutineContext().cancel(); VaultJournal.publishReplacementPhase(f.context, request) }.join()
            assertFalse(f.stage(kind).exists()); assertFalse(f.target(kind).exists())
            val reached = CountDownLatch(1); val release = CountDownLatch(1)
            VaultPhaseProbe.callback = { if (it == VaultPhaseStep.CandidateSynced) {
                reached.countDown(); check(release.await(10, TimeUnit.SECONDS))
            } }
            val writer = launch(Dispatchers.Default) { VaultJournal.publishReplacementPhase(f.context, request) }
            try {
                assertTrue(reached.await(10, TimeUnit.SECONDS))
                failure(VaultJournalFailure.Busy, VaultJournal.publishReplacementPhase(f.context, request))
                failure(VaultJournalFailure.Busy, VaultJournal.open(f.context)); writer.cancel()
            } finally { release.countDown(); writer.join() }
            VaultPhaseProbe.callback = null; f.checkPublished(kind)
        }
        VaultJournalFixture().use { owner ->
            success(owner.open())
            VaultPhaseFixture.create(VaultPhaseKind.Selection).use { f ->
                failure(VaultJournalFailure.Busy, VaultJournal.publishReplacementPhase(owner.context,
                    f.request(VaultPhaseKind.Selection)))
            }
        }
    }

    @Test fun historicalRetryNeverResurrectsMissingDatabaseOrRevertsLaterControl() = runBlocking<Unit> {
        VaultPhaseFixture.create(VaultPhaseKind.Completion).use { f ->
            val kind = VaultPhaseKind.Completion; success(f.publish(kind))
            check(f.prepared.database.delete())
            success(f.publish(kind)); assertFalse(f.prepared.database.exists())
            val request = f.request(kind)
            val later = kind.bytes(f.intent).copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
            VaultArchiveFixture.write(f.target(kind), later)
            failure(VaultJournalFailure.Conflict, VaultJournal.publishReplacementPhase(f.context, request))
            assertArrayEquals(later, f.target(kind).readBytes()); assertFalse(f.prepared.database.exists())
        }
    }

    @Test fun canonicalPositiveControlProvesDescriptorsCloseAcrossRepeatedPublication() = runBlocking<Unit> {
        VaultPhaseFixture.create(VaultPhaseKind.Selection).use { f ->
            val path = f.layout.sandbox.canonicalPath
            FileInputStream(f.prepared.database).use { assertTrue(descriptors(path) > 0) }
            assertEquals(0, descriptors(path))
            repeat(3) {
                success(f.publish(VaultPhaseKind.Selection)); assertEquals(0, descriptors(path))
            }
            success(f.publish(VaultPhaseKind.Completion)); assertEquals(0, descriptors(path))
        }
    }

    @Test fun alreadyPublishedRequestRefusesIdenticalBytesFromASubstitutedFinalFile() = runBlocking<Unit> {
        for (kind in VaultPhaseKind.entries) VaultPhaseFixture.create(kind).use { f ->
            success(f.publish(kind))
            val request = f.request(kind)
            val target = f.target(kind); val retained = File(f.layout.sandbox, "retained-control")
            Os.rename(target.path, retained.path); VaultArchiveFixture.write(target, retained.readBytes())
            failure(VaultJournalFailure.Conflict, VaultJournal.publishReplacementPhase(f.context, request))
            assertArrayEquals(kind.bytes(f.intent), target.readBytes()); assertTrue(retained.exists())
            success(f.publish(kind)); f.checkPublished(kind) // A new explicit observation can bind the safe final record.
        }
    }

    @Test fun readinessAcquisitionCannotRebindASubstitutedCandidateDatabase() = runBlocking<Unit> {
        handoffSubstitution(control = false)
    }

    @Test fun readinessAcquisitionCannotRebindASubstitutedIntentControl() = runBlocking<Unit> {
        handoffSubstitution(control = true)
    }

    private suspend fun handoffSubstitution(control: Boolean) {
        for (kind in VaultPhaseKind.entries) VaultPhaseFixture.create(kind).use { f ->
            val request = f.request(kind)
            val target = if (control) File(f.layout.container, "replacement.bin") else f.prepared.database
            val retained = File(f.layout.sandbox, "retained-handoff")
            var acquisitions = 0
            var changed = false
            val context = object : android.content.ContextWrapper(f.context) {
                override fun getNoBackupFilesDir(): File {
                    // Opening identity, caller layout, then the inspector's pre-SQLite layout acquisition.
                    if (++acquisitions == 3) {
                        Os.rename(target.path, retained.path)
                        VaultArchiveFixture.write(target, retained.readBytes())
                        changed = true
                    }
                    return f.context.noBackupFilesDir
                }
            }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.publishReplacementPhase(context, request))
            assertTrue(changed); assertFalse(f.target(kind).exists()); assertFalse(f.stage(kind).exists())
            assertArrayEquals(retained.readBytes(), target.readBytes()); f.checkPreserved()
            success(f.publish(kind)); f.checkPublished(kind) // New complete observation may bind the safe replacement.
        }
    }

    private fun descriptors(path: String): Int = checkNotNull(File("/proc/self/fd").list()).count { name ->
        try { Os.readlink("/proc/self/fd/$name").startsWith("$path/") }
        catch (_: android.system.ErrnoException) { false }
    }

}
