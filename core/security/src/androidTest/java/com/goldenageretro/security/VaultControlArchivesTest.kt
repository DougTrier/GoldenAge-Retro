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
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Actual admitted archive effects and failure retention, independently inspecting bytes and inodes. */
class VaultControlArchivesTest {
    private val directory = VaultControlSlot.ReplacementPending
    private val final = VaultControlSlot.Replacement

    @Test fun directoryCapturePreservesEmptyPartialAndCanonicalStages() = runBlocking<Unit> {
        val canonical = VaultControlCodec.encode(VaultControlRecord.Completion(UUID(0, 1),
            VaultControlDigest(ByteArray(32)), VaultControlDigest(ByteArray(32))))
        for (bytes in listOf(null, byteArrayOf(1, 2), canonical)) VaultArchiveFixture().use { f ->
            val source = f.source(directory, bytes)
            val inode = Os.lstat(source.path).st_ino
            val request = f.request(directory)
            success(VaultJournal.preserveControl(f.context, request))
            val archive = File(f.container, request.archive.fileName)
            assertFalse(source.exists()); assertEquals(inode, Os.lstat(archive.path).st_ino)
            if (bytes == null) assertTrue(archive.list()!!.isEmpty())
            else assertArrayEquals(bytes, File(archive, "record.bin").readBytes())
            assertEquals(VaultCaptureState.Complete, request.state(f.observe()))
            success(VaultJournal.preserveControl(f.context, request))
            assertEquals(1, f.container.list()!!.size)
        }
    }

    @Test fun finalCaptureCreatesOrUsesExactEmptyReservation() = runBlocking<Unit> {
        for (reserved in listOf(false, true)) VaultArchiveFixture().use { f ->
            val source = f.source(final, byteArrayOf())
            val inode = Os.lstat(source.path).st_ino
            val target = File(f.container, VaultControlSlot.Retained0.fileName)
            if (reserved) VaultArchiveFixture.mkdir(target)
            val targetInode = if (reserved) Os.lstat(target.path).st_ino else null
            val request = f.request(final)
            success(VaultJournal.preserveControl(f.context, request))
            assertFalse(source.exists()); assertEquals(inode, Os.lstat(File(target, "record.bin").path).st_ino)
            if (targetInode != null) assertEquals(targetInode, Os.lstat(target.path).st_ino)
            success(VaultJournal.preserveControl(f.context, request))
        }
    }

    @Test fun everyBoundaryFailureRetainsExactMaterialAndAllowsOnlyExplicitRecovery() = runBlocking<Unit> {
        for (slot in listOf(directory, final)) for (step in VaultArchiveStep.entries) {
            if (slot.directory && step.name.startsWith("Reservation")) continue
            VaultArchiveFixture().use { f ->
                val original = f.source(slot)
                val inode = Os.lstat(if (slot.directory) File(original, "record.bin").path else original.path).st_ino
                val request = f.request(slot)
                var reached = false
                VaultArchiveProbe.callback = { if (it == step) { reached = true; throw IOException("synthetic") } }
                failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.preserveControl(f.context, request))
                VaultArchiveProbe.callback = null
                assertTrue(step.name, reached)
                val current = f.observe()
                val source = current.controls[slot]
                val archive = current.controls[request.archive]
                val file = (source ?: archive)!!.file!!
                assertEquals(inode, file.inode); assertArrayEquals(f.retained, file.copyBytes())
                if (source != null && archive != null) {
                    assertEquals(VaultCaptureState.Conflict, request.state(current))
                    failure(VaultJournalFailure.Conflict, VaultJournal.preserveControl(f.context, request))
                    success(VaultJournal.preserveControl(f.context, f.request(slot)))
                } else success(VaultJournal.preserveControl(f.context, request))
                assertEquals(1, f.observe().controls.size)
            }
        }
    }

    @Test fun staleSourceOccupiedSlotAndRecreatedSourceRefuseWithoutChangingEither() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val source = f.source(directory)
            val request = f.request(directory)
            val occupied = f.source(VaultControlSlot.Retained0, byteArrayOf(55))
            failure(VaultJournalFailure.Conflict, VaultJournal.preserveControl(f.context, request))
            assertArrayEquals(f.retained, File(source, "record.bin").readBytes())
            assertArrayEquals(byteArrayOf(55), File(occupied, "record.bin").readBytes())
        }
        VaultArchiveFixture().use { f ->
            f.source(final)
            val request = f.request(final)
            success(VaultJournal.preserveControl(f.context, request))
            val newer = f.source(final, byteArrayOf(99))
            failure(VaultJournalFailure.Conflict, VaultJournal.preserveControl(f.context, request))
            assertArrayEquals(byteArrayOf(99), newer.readBytes())
            assertArrayEquals(f.retained, File(f.container, "retained-control-0/record.bin").readBytes())
        }
    }

    @Test fun sourceMutationAtLastBoundaryIsRetainedAndNeverMoved() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val source = f.source(directory)
            val request = f.request(directory)
            VaultArchiveProbe.callback = { if (it == VaultArchiveStep.BeforeRename) {
                VaultArchiveFixture.write(File(source, "record.bin"), byteArrayOf(99, 98, 97))
            } }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.preserveControl(f.context, request))
            assertArrayEquals(byteArrayOf(99, 98, 97), File(source, "record.bin").readBytes())
            assertFalse(File(f.container, request.archive.fileName).exists())
        }
    }

    @Test fun deniedAndFullStorageErrorsNeverDeleteReservationOrPayload() = runBlocking<Unit> {
        for (errno in listOf(OsConstants.ENOSPC, OsConstants.EACCES, OsConstants.EIO)) VaultArchiveFixture().use { f ->
            val source = f.source(final)
            val request = f.request(final)
            VaultArchiveProbe.callback = { if (it == VaultArchiveStep.ReservationCreated) throw ErrnoException("synthetic", errno) }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.preserveControl(f.context, request))
            assertArrayEquals(f.retained, source.readBytes())
            assertTrue(File(f.container, request.archive.fileName).list()!!.isEmpty())
        }
    }

    @Test fun unsafeSourceLinkAndDeniedTraversalNeverBecomeAbsence() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val source = f.source(final)
            val request = f.request(final)
            Os.rename(source.path, File(f.sandbox, "preserved").path)
            Os.symlink(f.marker.path, source.path)
            failure(VaultJournalFailure.RecoveryRequired, VaultJournal.preserveControl(f.context, request))
            assertArrayEquals(f.retained, File(f.sandbox, "preserved").readBytes())
            assertFalse(File(f.container, request.archive.fileName).exists())
        }
        VaultArchiveFixture().use { f ->
            f.source(final); val request = f.request(final)
            Os.chmod(f.container.path, 0)
            try { failure(VaultJournalFailure.TemporarilyUnavailable, VaultJournal.preserveControl(f.context, request)) }
            finally { Os.chmod(f.container.path, 448) }
            assertEquals(VaultCaptureState.Ready, request.state(f.observe()))
        }
    }

    @Test fun substitutedLiveReservationCannotBeAdoptedOrMovedInto() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val source = f.source(final); val request = f.request(final)
            val archive = File(f.container, request.archive.fileName)
            VaultArchiveProbe.callback = { if (it == VaultArchiveStep.ReservationCreated) {
                Os.rename(archive.path, File(f.sandbox, "original-reservation").path)
                VaultArchiveFixture.mkdir(archive)
            } }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.preserveControl(f.context, request))
            assertArrayEquals(f.retained, source.readBytes())
            assertTrue(archive.list()!!.isEmpty())
            assertTrue(File(f.sandbox, "original-reservation").list()!!.isEmpty())
        }
    }

    @Test fun actualReservationWriteDenialRetainsSourceWithoutInventingAnArchive() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val source = f.source(final); val request = f.request(final)
            Os.chmod(f.container.path, 320) // 0500: enumerate/read allowed, mkdir forbidden.
            try { failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.preserveControl(f.context, request)) }
            finally { Os.chmod(f.container.path, 448) }
            assertArrayEquals(f.retained, source.readBytes())
            assertFalse(File(f.container, request.archive.fileName).exists())
            success(VaultJournal.preserveControl(f.context, request))
        }
    }

    @Test fun oversizedChangedControlRefusesBeforeAnyArchiveWrite() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val source = f.source(final); val request = f.request(final)
            val oversized = ByteArray(513) { 99 }
            VaultArchiveFixture.write(source, oversized)
            failure(VaultJournalFailure.BudgetExceeded, VaultJournal.preserveControl(f.context, request))
            assertArrayEquals(oversized, source.readBytes())
            assertFalse(File(f.container, request.archive.fileName).exists())
        }
    }

    @Test fun cancellationBeforeAdmissionCreatesNothing() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            f.source(final); val request = f.request(final)
            val job = launch {
                currentCoroutineContext().cancel()
                try { VaultJournal.preserveControl(f.context, request); fail("Cancelled admission") }
                catch (_: CancellationException) { /* Expected before any writer capability. */ }
            }
            job.join()
            assertEquals(VaultCaptureState.Ready, request.state(f.observe()))
        }
    }

    @Test fun admittedCancellationCompletesAndConcurrentOpeningRefuses() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            f.source(final); val request = f.request(final)
            val reached = CountDownLatch(1); val release = CountDownLatch(1)
            VaultArchiveProbe.callback = { if (it == VaultArchiveStep.ReservationCreated) {
                reached.countDown(); check(release.await(10, TimeUnit.SECONDS))
            } }
            val job = launch(Dispatchers.Default) { VaultJournal.preserveControl(f.context, request) }
            try {
                assertTrue(reached.await(10, TimeUnit.SECONDS))
                failure(VaultJournalFailure.Busy, VaultJournal.inspectRecoveryLayout(f.context))
                failure(VaultJournalFailure.Busy, VaultJournal.open(f.context))
                failure(VaultJournalFailure.Busy, VaultJournal.preserveControl(f.context, request))
                job.cancel()
            } finally { release.countDown(); job.join() }
            VaultArchiveProbe.callback = null
            assertEquals(VaultCaptureState.Complete, request.state(f.observe()))
            success(VaultJournal.preserveControl(f.context, request))
        }
    }

    @Test fun cachedOwnerMustBeExplicitlyClosedBeforePreservation() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            f.source(final); val request = f.request(final)
            VaultJournalFixture().use { live ->
                success(live.open())
                failure(VaultJournalFailure.Busy, VaultJournal.preserveControl(live.context, request))
                live.closeOwner()
                failure(VaultJournalFailure.Conflict, VaultJournal.preserveControl(live.context, request))
            }
            assertEquals(VaultCaptureState.Ready, request.state(f.observe()))
        }
    }
}
