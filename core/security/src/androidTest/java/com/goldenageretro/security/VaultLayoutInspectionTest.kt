/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.ContextWrapper
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Complete synthetic layout, admitted through the actual journal opening gate; no imported authority. */
class VaultLayoutInspectionTest {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var sandbox: File
    private val context = object : ContextWrapper(real) { override fun getNoBackupFilesDir() = sandbox }

    @Before fun setup() {
        sandbox = File(real.noBackupFilesDir, "vault-layout-test-${UUID.randomUUID()}")
        mkdir(sandbox); write(File(sandbox, "nonsecret.marker"), byteArrayOf(8, 5, 3))
    }

    @After fun cleanup() {
        VaultObservationProbe.callback = null
        assertArrayEquals(byteArrayOf(8, 5, 3), File(sandbox, "nonsecret.marker").readBytes())
        check(sandbox.canonicalFile.parentFile == real.noBackupFilesDir.canonicalFile)
        Files.walkFileTree(sandbox.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file); return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir); return FileVisitResult.CONTINUE
            }
        })
    }

    @Test fun absentParentAndAbsentContainerRemainDistinctWithoutCreation() = runBlocking<Unit> {
        val absent = observe(); assertNull(absent.parent); assertNull(absent.container)
        assertFalse(File(sandbox, "credential-vault").exists())
        parent()
        val parent = observe(); assertNotNull(parent.parent); assertNull(parent.container)
        container()
        val present = observe(); assertNotNull(present.container); assertTrue(present.roots.isEmpty())
        assertTrue(present.controls.isEmpty())
    }

    @Test fun completeRootSetIsOrderedAndKnownAnchorsRemainOnlyObservations() = runBlocking<Unit> {
        val ids = listOf(UUID(0, 3), UUID(0, 1), UUID(0, 2))
        for (id in ids) write(File(root(id), "journal.anchor"), anchor(id))
        root()
        val snapshot = observe()
        assertEquals(listOf(null, UUID(0, 1), UUID(0, 2), UUID(0, 3)), snapshot.roots.map { it.identity.root })
        assertEquals(listOf(null, UUID(0, 1), UUID(0, 2), UUID(0, 3)), snapshot.roots.map { it.identity.vault })
        assertEquals(4, snapshot.roots.size)
    }

    @Test fun malformedAndZeroAnchorsNeverInventVaultIdentity() = runBlocking<Unit> {
        val anchor = File(root(), "journal.anchor")
        for (bytes in listOf(byteArrayOf(), ByteArray(21), anchor(UUID(0, 0)), anchor(UUID(0, 1)).also { it[4] = 2 })) {
            write(anchor, bytes)
            assertNull(observe().roots.single().identity.vault)
            assertArrayEquals(bytes, anchor.readBytes())
        }
    }

    @Test fun allNineControlSlotsAreObservedAndCounted() = runBlocking<Unit> {
        for (slot in VaultControlSlot.entries) {
            if (slot.directory) mkdir(File(container(), slot.fileName))
            else write(File(container(), slot.fileName), byteArrayOf(1, 2))
        }
        val snapshot = observe()
        assertEquals(9, snapshot.controls.size); assertEquals(6L, snapshot.controlBytes)
        for (slot in VaultControlSlot.entries) {
            val entry = snapshot.controls.getValue(slot)
            if (slot.directory) { assertNotNull(entry.stage); assertNull(entry.file) }
            else { assertNull(entry.stage); assertNull(entry.file!!.record()) }
        }
    }

    @Test fun absentEmptyStageEmptyFilePartialAndCanonicalBytesDiffer() = runBlocking<Unit> {
        container(); assertNull(observe().controls[VaultControlSlot.ReplacementPending])
        val stage = File(container(), "replacement.pending"); mkdir(stage)
        val empty = observe().controls.getValue(VaultControlSlot.ReplacementPending)
        assertNull(empty.file)
        val file = File(stage, "record.bin"); write(file, byteArrayOf())
        val emptyFile = observe().controls.getValue(VaultControlSlot.ReplacementPending)
        assertNotEquals(empty.stageManifest, emptyFile.stageManifest); assertEquals(0, emptyFile.file!!.size)
        write(file, byteArrayOf(0x47, 0x52))
        val partial = observe().controls.getValue(VaultControlSlot.ReplacementPending)
        assertNull(partial.file!!.record()); assertNotEquals(emptyFile.stageManifest, partial.stageManifest)
        val bytes = selection(); write(file, bytes)
        val complete = observe().controls.getValue(VaultControlSlot.ReplacementPending)
        // A valid record of the wrong kind remains evidence, never a successful replacement.
        assertTrue(complete.file!!.record() is VaultControlRecord.Selection)
        complete.file.copyBytes().fill(0); assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun survivingControlsWithNoRootsDoNotDisappearFromSnapshot() = runBlocking<Unit> {
        write(File(container(), "selected.bin"), selection())
        val snapshot = observe()
        assertTrue(snapshot.roots.isEmpty())
        assertTrue(snapshot.controls.getValue(VaultControlSlot.Selected).file!!.record() is VaultControlRecord.Selection)
    }

    @Test fun fifthRootRefusesWithoutDroppingAnyDirectory() = runBlocking<Unit> {
        root(); repeat(4) { root(UUID(0, it + 1L)) }
        failure(VaultJournalFailure.BudgetExceeded)
        assertEquals(4, container().list()!!.size)
    }

    @Test fun unknownParentAndContainerNamesRefuseWithoutCleanup() = runBlocking<Unit> {
        val unknown = File(parent(), "unknown"); write(unknown, byteArrayOf(1))
        failure(VaultJournalFailure.RecoveryRequired); Files.delete(unknown.toPath())
        for (name in listOf("extra.bin", "00000000-0000-0000-0000-000000000000", "1-1-1-1-1")) {
            val invalid = File(container(), name); mkdir(invalid)
            failure(VaultJournalFailure.RecoveryRequired); assertTrue(invalid.exists()); Files.delete(invalid.toPath())
        }
    }

    @Test fun controlsAndStagesRefuseLinksOrWrongShapes() = runBlocking<Unit> {
        val final = File(container(), "selected.bin"); mkdir(final)
        failure(VaultJournalFailure.RecoveryRequired); Files.delete(final.toPath())
        val stage = File(container(), "selected.pending"); write(stage, byteArrayOf())
        failure(VaultJournalFailure.RecoveryRequired); Files.delete(stage.toPath())
        Os.symlink(File(sandbox, "nonsecret.marker").path, final.path)
        failure(VaultJournalFailure.RecoveryRequired); Files.delete(final.toPath())
        mkdir(stage); Os.symlink(File(sandbox, "nonsecret.marker").path, File(stage, "record.bin").path)
        failure(VaultJournalFailure.RecoveryRequired)
    }

    @Test fun stageChildAndControlByteBoundsAreCompleteOrRefused() = runBlocking<Unit> {
        val final = File(container(), "selected.bin"); size(final, 512)
        assertEquals(512L, observe().controlBytes)
        size(final, 513); failure(VaultJournalFailure.BudgetExceeded); Files.delete(final.toPath())
        val stage = File(container(), "selected.pending"); mkdir(stage)
        write(File(stage, "unknown.bin"), byteArrayOf(1)); failure(VaultJournalFailure.RecoveryRequired)
        write(File(stage, "record.bin"), byteArrayOf(1)); failure(VaultJournalFailure.BudgetExceeded)
        assertEquals(2, stage.list()!!.size)
    }

    @Test fun journalBudgetIsSharedAcrossLegacyAndGeneratedRoots() = runBlocking<Unit> {
        size(File(root(), "journal.db"), 16L * 1024 * 1024)
        val generated = root(UUID(0, 1)); size(File(generated, "journal.db"), 16L * 1024 * 1024)
        assertEquals(VaultSourceInspection.MAX_JOURNAL_BYTES, observe().journalBytes)
        write(File(generated, "journal.db-wal"), byteArrayOf(1))
        failure(VaultJournalFailure.BudgetExceeded)
    }

    @Test fun ciphertextBudgetIsSharedAcrossRootsAndBothBundleSuffixes() = runBlocking<Unit> {
        for (root in listOf(root(), root(UUID(0, 1)))) {
            val records = File(root, "records"); mkdir(records)
            repeat(192) { index ->
                val bundle = File(records, "${UUID(0, index + 1L)}.${if (index % 2 == 0) "record" else "pending"}")
                mkdir(bundle); size(File(bundle, "envelope.bin"), 65536)
            }
        }
        assertEquals(VaultSourceInspection.MAX_CIPHER_BYTES, observe().cipherBytes)
        val extra = File(root(UUID(0, 1)), "records/${UUID(0, 1000)}.pending"); mkdir(extra)
        write(File(extra, "envelope.bin"), byteArrayOf(1)); failure(VaultJournalFailure.BudgetExceeded)
    }

    @Test fun bundleWorkBudgetIsSharedEvenForEmptyRetainedBundles() = runBlocking<Unit> {
        for (root in listOf(root(), root(UUID(0, 1)))) {
            val records = File(root, "records"); mkdir(records)
            repeat(352) { mkdir(File(records, "${UUID(0, it + 1L)}.pending")) }
        }
        assertEquals(704, observe().bundles)
        mkdir(File(root(UUID(0, 1)), "records/${UUID(0, 1000)}.pending"))
        failure(VaultJournalFailure.BudgetExceeded)
    }

    @Test fun inventoryChangeAfterSourceReadRefusesWholeSnapshot() = runBlocking<Unit> {
        root(UUID(0, 1))
        VaultObservationProbe.callback = { if (it == VaultObservationStep.SourceRead) {
            VaultObservationProbe.callback = null; write(File(container(), "selected.bin"), selection())
        } }
        failure(VaultJournalFailure.RecoveryRequired)
    }

    @Test fun liveOwnerRefusesInspectionWithoutClosingHealthyUse() = runBlocking<Unit> {
        VaultJournalFixture().use { fixture ->
            val owner = VaultJournalFixture.success(fixture.open())
            val before = VaultJournalFixture.success(owner.status())
            VaultJournalFixture.failure(VaultJournalFailure.Busy, VaultJournal.inspectRecoveryLayout(fixture.context))
            assertEquals(before.vault, VaultJournalFixture.success(owner.status()).vault)
            fixture.closeOwner()
            assertEquals(1, VaultJournalFixture.success(VaultJournal.inspectRecoveryLayout(fixture.context)).roots.size)
            VaultJournalFixture.success(fixture.open())
        }
    }

    @Test fun inspectionBlocksBothConcurrentOpeningAndAnotherInspection() = runBlocking<Unit> {
        root()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        VaultObservationProbe.callback = { if (it == VaultObservationStep.SourceRead) {
            VaultObservationProbe.callback = null; entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
        } }
        val worker = async(Dispatchers.IO) { observe() }
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            failure(VaultJournalFailure.Busy)
            VaultJournalFixture.failure(VaultJournalFailure.Busy, VaultJournal.open(context))
            VaultJournalFixture.failure(VaultJournalFailure.Busy, VaultJournal.openForRecovery(context))
        } finally { release.countDown() }
        worker.await(); observe()
    }

    @Test fun cancellationReleasesOpeningGuardAndAllInspectionHandles() = runBlocking<Unit> {
        size(File(root(), "journal.db"), 16384)
        repeat(5) {
            val job = Job()
            VaultObservationProbe.callback = { if (it == VaultObservationStep.FileChunk) {
                VaultObservationProbe.callback = null; job.cancel()
            } }
            try {
                withContext(job) { VaultJournal.inspectRecoveryLayout(context) }
                fail("Cancelled observation returned")
            } catch (_: CancellationException) { /* Caller cancellation remains cancellation. */ }
            assertEquals(16384L, observe().journalBytes)
        }
    }

    @Test fun readFailureReleasesOpeningGuardAndPreservesBytes() = runBlocking<Unit> {
        val file = File(root(), "journal.db"); write(file, byteArrayOf(1)); Os.chmod(file.path, 0)
        try { failure(VaultJournalFailure.TemporarilyUnavailable) } finally { Os.chmod(file.path, 384) }
        assertEquals(1L, observe().journalBytes); assertArrayEquals(byteArrayOf(1), file.readBytes())
    }

    @Test fun actualDirectoryRenameMatchesOnlyItsExactCaptureEffect() = runBlocking<Unit> {
        val source = VaultControlSlot.SelectedPending
        val archives = listOf(VaultControlSlot.Retained0, VaultControlSlot.Retained1, VaultControlSlot.Retained2)
        for ((index, bytes) in listOf(null, byteArrayOf(1, 2), selection()).withIndex()) {
            val from = File(container(), source.fileName); mkdir(from)
            if (bytes != null) write(File(from, "record.bin"), bytes)
            val before = observe()
            val request = checkNotNull(VaultControlCapture.create(before, source, archives[index]))
            assertEquals(VaultCaptureState.Ready, request.state(before))
            val target = File(container(), archives[index].fileName)
            Os.rename(from.path, target.path)
            val after = observe()
            assertEquals(VaultCaptureState.Complete, request.state(after))
            if (bytes != null) assertArrayEquals(bytes, File(target, "record.bin").readBytes())
            mkdir(from)
            assertEquals(VaultCaptureState.Conflict, request.state(observe()))
            Files.delete(from.toPath())
        }
    }

    @Test fun actualSingleFileCaptureRequiresNewObservationAfterEmptyReservation() = runBlocking<Unit> {
        val source = VaultControlSlot.Selected
        val archive = VaultControlSlot.Retained0
        val from = File(container(), source.fileName); write(from, byteArrayOf(1, 3, 5))
        val request = checkNotNull(VaultControlCapture.create(observe(), source, archive))
        val destination = File(container(), archive.fileName); mkdir(destination)
        val reserved = observe()
        assertEquals(VaultCaptureState.Conflict, request.state(reserved))
        val renewed = checkNotNull(VaultControlCapture.create(reserved, source, archive))
        assertEquals(VaultCaptureState.Ready, renewed.state(reserved))
        Os.rename(from.path, File(destination, "record.bin").path)
        val after = observe()
        assertEquals(VaultCaptureState.Complete, request.state(after))
        assertEquals(VaultCaptureState.Complete, renewed.state(after))
        assertArrayEquals(byteArrayOf(1, 3, 5), File(destination, "record.bin").readBytes())
    }

    @Test fun sameBytesAtAnotherInodeCannotStandInForMovedControl() = runBlocking<Unit> {
        val source = VaultControlSlot.Selected
        val archive = VaultControlSlot.Retained0
        val from = File(container(), source.fileName); val bytes = byteArrayOf(7, 9); write(from, bytes)
        val request = checkNotNull(VaultControlCapture.create(observe(), source, archive))
        val destination = File(container(), archive.fileName); mkdir(destination)
        write(File(destination, "record.bin"), bytes)
        // Retain the original outside the observed container but inside this disposable fixture.
        Os.rename(from.path, File(sandbox, "retained-original").path)
        assertEquals(VaultCaptureState.Conflict, request.state(observe()))
        assertArrayEquals(bytes, File(sandbox, "retained-original").readBytes())
    }

    @Test fun modeChangeAfterRelocationIsNotAnExactCaptureEffect() = runBlocking<Unit> {
        val source = VaultControlSlot.Selected
        val archive = VaultControlSlot.Retained0
        val from = File(container(), source.fileName); write(from, byteArrayOf(7, 9))
        val request = checkNotNull(VaultControlCapture.create(observe(), source, archive))
        val destination = File(container(), archive.fileName); mkdir(destination)
        val target = File(destination, "record.bin"); Os.rename(from.path, target.path)
        assertEquals(VaultCaptureState.Complete, request.state(observe()))
        Os.chmod(target.path, 256)
        assertEquals(VaultCaptureState.Conflict, request.state(observe()))
        assertArrayEquals(byteArrayOf(7, 9), target.readBytes())
    }

    private suspend fun observe() = VaultJournalFixture.success(VaultJournal.inspectRecoveryLayout(context))
    private suspend fun failure(reason: VaultJournalFailure) =
        VaultJournalFixture.failure(reason, VaultJournal.inspectRecoveryLayout(context))
    private fun parent() = File(sandbox, "credential-vault").also { if (!it.exists()) mkdir(it) }
    private fun container() = File(parent(), "v2").also { if (!it.exists()) mkdir(it) }
    private fun root(id: UUID? = null) = (if (id == null) File(parent(), "v1") else File(container(), "$id"))
        .also { if (!it.exists()) mkdir(it) }
    private fun anchor(id: UUID) = ByteBuffer.allocate(21).putInt(0x47525649).put(1)
        .putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).array()
    private fun selection() = VaultControlCodec.encode(VaultControlRecord.Selection(UUID(0, 1),
        VaultRootIdentity(UUID(0, 2), UUID(0, 3)), emptyList()))
    private fun mkdir(file: File) { Os.mkdir(file.path, 448) }
    private fun write(file: File, bytes: ByteArray) { file.writeBytes(bytes); Os.chmod(file.path, 384) }
    private fun size(file: File, bytes: Long) {
        RandomAccessFile(file, "rw").use { it.setLength(bytes) }; Os.chmod(file.path, 384)
    }
}
