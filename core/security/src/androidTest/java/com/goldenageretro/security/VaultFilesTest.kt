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
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Disposable synthetic namespace; fault hooks inject errors after actual filesystem boundaries. */
class VaultFilesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val realContext = instrumentation.targetContext
    private lateinit var sandbox: File
    private lateinit var fixtureContext: ContextWrapper
    private lateinit var files: VaultFiles
    private lateinit var records: File
    private lateinit var marker: File
    private val markerBytes = byteArrayOf(5, 6, 7)

    @Before fun prepare() {
        VaultFileProbe.failure = { error ->
            val errno = (error as? android.system.ErrnoException)?.errno
            val syscall = (error as? android.system.ErrnoException)?.message?.substringBefore(' ')
            println("VAULT_FILE_FAULT type=${error.javaClass.simpleName} errno=$errno syscall=$syscall")
        }
        sandbox = File(realContext.noBackupFilesDir, "vault-files-test-${UUID.randomUUID()}")
        Os.mkdir(sandbox.path, 448)
        fixtureContext = object : ContextWrapper(realContext) {
            override fun getNoBackupFilesDir(): File = sandbox
        }
        files = success(VaultFiles.open(fixtureContext))
        records = File(sandbox, "credential-vault/v1/records")
        marker = File(sandbox, "nonsecret-control")
        marker.writeBytes(markerBytes)
    }

    @After fun cleanup() {
        VaultFileProbe.callback = null
        VaultFileProbe.failure = null
        assertArrayEquals(markerBytes, marker.readBytes())
        check(sandbox.canonicalFile.parentFile == realContext.noBackupFilesDir.canonicalFile)
        // No FOLLOW_LINKS: synthetic hostile links are removed, never traversed.
        Files.walkFileTree(sandbox.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    @Test fun publishesImmutableBoundedRecordAndReopens() {
        val id = UUID.randomUUID()
        val envelope = envelope()
        failure(VaultFileFailure.Missing, files.read(id))
        success(files.publish(id, envelope))
        val final = finalFile(id)
        assertEquals(256, Os.lstat(final.path).st_mode and 511)
        assertEquals(1L, Os.lstat(final.path).st_nlink)
        assertFalse(pendingFile(id).exists())
        assertArrayEquals(envelope, success(VaultFiles.open(fixtureContext)).let { success(it.read(id)) })
        assertEquals("VaultFiles", files.toString())
    }

    @Test fun exactRetryPreservesFinalInode() {
        val id = UUID.randomUUID()
        success(files.publish(id, envelope()))
        val inode = Os.lstat(finalFile(id).path).st_ino
        success(files.publish(id, envelope()))
        assertEquals(inode, Os.lstat(finalFile(id).path).st_ino)
        assertArrayEquals(envelope(), success(files.read(id)))
    }

    @Test fun conflictingFinalNeverOverwritesPriorBytes() {
        val id = UUID.randomUUID()
        success(files.publish(id, envelope()))
        failure(VaultFileFailure.Conflict, files.publish(id, envelope(9)))
        assertArrayEquals(envelope(), success(files.read(id)))
    }

    @Test fun matchingCompletePendingResumesAndSeals() {
        val id = UUID.randomUUID()
        write(pendingFile(id), envelope(), 384)
        success(files.publish(id, envelope()))
        assertArrayEquals(envelope(), success(files.read(id)))
        assertFalse(pendingFile(id).exists())
    }

    @Test fun conflictingPendingPreservesBytesAndPermissions() {
        val id = UUID.randomUUID()
        val old = envelope(9)
        write(pendingFile(id), old, 384)
        failure(VaultFileFailure.Conflict, files.publish(id, envelope()))
        assertArrayEquals(old, pendingFile(id).readBytes())
        assertEquals(384, Os.lstat(pendingFile(id).path).st_mode and 511)
        assertFalse(finalFile(id).exists())
    }

    @Test fun partialPendingIsRetainedForExplicitRecovery() {
        val id = UUID.randomUUID()
        val partial = envelope().copyOf(23)
        write(pendingFile(id), partial, 384)
        failure(VaultFileFailure.CorruptOrUnsafe, files.publish(id, envelope()))
        assertArrayEquals(partial, pendingFile(id).readBytes())
        assertFalse(finalFile(id).exists())
    }

    @Test fun symlinkFinalCannotReadOrOverwriteOtherFile() {
        val id = UUID.randomUUID()
        Os.mkdir(finalFile(id).parentFile!!.path, 448)
        Os.symlink(marker.path, finalFile(id).path)
        failure(VaultFileFailure.CorruptOrUnsafe, files.read(id))
        failure(VaultFileFailure.CorruptOrUnsafe, files.publish(id, envelope()))
        assertArrayEquals(markerBytes, marker.readBytes())
    }

    @Test fun symlinkPendingCannotModifyOtherFile() {
        val id = UUID.randomUUID()
        Os.mkdir(pendingFile(id).parentFile!!.path, 448)
        Os.symlink(marker.path, pendingFile(id).path)
        failure(VaultFileFailure.CorruptOrUnsafe, files.publish(id, envelope()))
        assertFalse(finalFile(id).exists())
        assertArrayEquals(markerBytes, marker.readBytes())
    }

    @Test fun nonregularAndOversizedRecordsAreRejected() {
        val directory = UUID.randomUUID()
        Os.mkdir(finalFile(directory).parentFile!!.path, 448)
        Os.mkdir(finalFile(directory).path, 448)
        failure(VaultFileFailure.CorruptOrUnsafe, files.read(directory))
        val huge = UUID.randomUUID()
        write(finalFile(huge), ByteArray(65_559), 256)
        failure(VaultFileFailure.CorruptOrUnsafe, files.read(huge))
        val writable = UUID.randomUUID()
        write(finalFile(writable), envelope(), 384)
        failure(VaultFileFailure.CorruptOrUnsafe, files.read(writable))
    }

    @Test(timeout = 5000) fun fifoIsRejectedWithoutWaitingForWriter() {
        val id = UUID.randomUUID()
        Os.mkdir(finalFile(id).parentFile!!.path, 448)
        Os.mkfifo(finalFile(id).path, 256)
        failure(VaultFileFailure.CorruptOrUnsafe, files.read(id))
    }

    @Test fun platformOrVaultRejectsForeignHardLink() {
        val id = UUID.randomUUID()
        val foreign = File(sandbox, "foreign-encrypted-file")
        write(foreign, envelope(), 384)
        Os.mkdir(pendingFile(id).parentFile!!.path, 448)
        try { Os.link(foreign.path, pendingFile(id).path) } catch (error: android.system.ErrnoException) {
            assertTrue(error.errno in listOf(android.system.OsConstants.EACCES, android.system.OsConstants.EPERM))
            assertArrayEquals(envelope(), foreign.readBytes())
            assertEquals(384, Os.lstat(foreign.path).st_mode and 511)
            println("VAULT_LINK_GUARD platform=denied; vault-link-count-branch=NOT_RUN")
            return
        }
        failure(VaultFileFailure.CorruptOrUnsafe, files.publish(id, envelope()))
        assertEquals(384, Os.lstat(foreign.path).st_mode and 511)
        assertArrayEquals(envelope(), foreign.readBytes())
        assertTrue(pendingFile(id).exists())
    }

    @Test fun changedDirectoryIdentityIsRefused() {
        val old = File(records.parentFile, "old-records")
        Os.rename(records.path, old.path)
        Os.mkdir(records.path, 448)
        failure(VaultFileFailure.CorruptOrUnsafe, files.publish(UUID.randomUUID(), envelope()))
        assertEquals(0, records.list()!!.size)
    }

    @Test fun symlinkRootCannotRedirectPublication() {
        val old = File(records.parentFile, "old-records")
        Os.rename(records.path, old.path)
        Os.symlink(sandbox.path, records.path)
        failure(VaultFileFailure.CorruptOrUnsafe, files.publish(UUID.randomUUID(), envelope()))
        failure(VaultFileFailure.CorruptOrUnsafe, VaultFiles.open(fixtureContext))
    }

    @Test fun invalidEnvelopeCreatesNoFile() {
        val before = records.list()!!.toSet()
        failure(VaultFileFailure.InvalidInput, files.publish(UUID.randomUUID(), ByteArray(65_559)))
        failure(VaultFileFailure.InvalidInput, files.publish(UUID.randomUUID(), byteArrayOf(1)))
        assertEquals(before, records.list()!!.toSet())
    }

    @Test fun maximumEnvelopeRoundTrips() {
        val id = UUID.randomUUID()
        val maximum = SecretEnvelope.encode(ByteArray(12), ByteArray(65_536) { 7 })!!
        success(files.publish(id, maximum))
        assertArrayEquals(maximum, success(files.read(id)))
    }

    @Test fun everyPublicationCutRemainsHonestAndRecoverable() {
        for (cut in listOf(VaultFileStep.PendingCreated, VaultFileStep.PartialWritten, VaultFileStep.FileSynced,
            VaultFileStep.Renamed, VaultFileStep.PublicationSynced)) {
            val id = UUID.randomUUID()
            VaultFileProbe.callback = { if (it == cut) throw IOException("synthetic-filesystem-fault") }
            val result = files.publish(id, envelope())
            failure(VaultFileFailure.OutcomeUnknown, result)
            assertFalse(result.toString().contains("synthetic-filesystem-fault"))
            VaultFileProbe.callback = null
            val reopened = success(VaultFiles.open(fixtureContext))
            if (cut in listOf(VaultFileStep.PendingCreated, VaultFileStep.PartialWritten)) {
                failure(VaultFileFailure.Missing, reopened.read(id))
                failure(VaultFileFailure.CorruptOrUnsafe, reopened.publish(id, envelope()))
                assertTrue(pendingFile(id).exists())
            } else {
                success(reopened.publish(id, envelope()))
                assertArrayEquals(envelope(), success(reopened.read(id)))
                assertFalse(pendingFile(id).exists())
            }
            assertArrayEquals(markerBytes, marker.readBytes())
        }
    }

    @Test fun matchingFinalDoesNotReclaimDifferentPending() {
        val id = UUID.randomUUID()
        success(files.publish(id, envelope()))
        write(pendingFile(id), envelope(8), 384)
        failure(VaultFileFailure.Conflict, files.publish(id, envelope()))
        assertArrayEquals(envelope(8), pendingFile(id).readBytes())
        assertEquals(384, Os.lstat(pendingFile(id).path).st_mode and 511)
        assertArrayEquals(envelope(), success(files.read(id)))
    }

    @Test fun replacementDuringPublicationIsDetected() {
        val id = UUID.randomUUID()
        val old = File(records.parentFile, "old-records")
        VaultFileProbe.callback = {
            if (it == VaultFileStep.FileSynced) {
                Os.rename(records.path, old.path)
                Os.mkdir(records.path, 448)
            }
        }
        failure(VaultFileFailure.CorruptOrUnsafe, files.publish(id, envelope()))
        assertEquals(0, records.list()!!.size)
        assertTrue(File(old, "$id.pending").exists())
    }

    @Test fun mainThreadAndDeviceProtectedUseAreRefused() {
        instrumentation.runOnMainSync {
            failure(VaultFileFailure.InvalidInput, files.read(UUID.randomUUID()))
            failure(VaultFileFailure.InvalidInput, VaultFiles.open(fixtureContext))
        }
        failure(VaultFileFailure.InvalidInput, VaultFiles.open(realContext.createDeviceProtectedStorageContext()))
    }

    @Test fun contentionIsImmediateAndDoesNotCreateAnotherRecord() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        VaultFileProbe.callback = {
            if (it == VaultFileStep.PendingCreated) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
        }
        val job = executor.submit<VaultFileResult<Unit>> { files.publish(first, envelope()) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            failure(VaultFileFailure.Busy, files.publish(second, envelope()))
            failure(VaultFileFailure.Busy, files.read(first))
            assertFalse(pendingFile(second).exists())
        } finally {
            release.countDown()
            success(job.get(5, TimeUnit.SECONDS))
            executor.shutdownNow()
            VaultFileProbe.callback = null
        }
        success(files.publish(second, envelope()))
    }

    @Test fun duplicateCleanupCutsRecoverWithoutReplacingFinal() {
        for (cut in listOf(VaultFileStep.PendingFileRemoved, VaultFileStep.PendingRemoved, VaultFileStep.CleanupSynced)) {
            val id = UUID.randomUUID()
            success(files.publish(id, envelope()))
            val inode = Os.lstat(finalFile(id).path).st_ino
            write(pendingFile(id), envelope(), 256)
            VaultFileProbe.callback = { if (it == cut) throw IOException("synthetic-cleanup-fault") }
            failure(VaultFileFailure.OutcomeUnknown, files.publish(id, envelope()))
            VaultFileProbe.callback = null
            success(success(VaultFiles.open(fixtureContext)).publish(id, envelope()))
            assertEquals(inode, Os.lstat(finalFile(id).path).st_ino)
            assertArrayEquals(envelope(), success(files.read(id)))
            assertFalse(pendingFile(id).parentFile!!.exists())
        }
    }

    @Test fun emptyFinalBundleIsNotReplaced() {
        val id = UUID.randomUUID()
        val bundle = finalFile(id).parentFile!!
        Os.mkdir(bundle.path, 448)
        val inode = Os.lstat(bundle.path).st_ino
        failure(VaultFileFailure.CorruptOrUnsafe, files.publish(id, envelope()))
        assertEquals(inode, Os.lstat(bundle.path).st_ino)
        assertEquals(0, bundle.list()!!.size)
    }

    @Test fun unexpectedBundleMemberIsPreserved() {
        val id = UUID.randomUUID()
        write(pendingFile(id), envelope(), 384)
        val other = File(pendingFile(id).parentFile, "unexpected")
        other.writeBytes(markerBytes)
        failure(VaultFileFailure.CorruptOrUnsafe, files.publish(id, envelope()))
        assertArrayEquals(markerBytes, other.readBytes())
        assertEquals(384, Os.lstat(pendingFile(id).path).st_mode and 511)
    }

    @Test fun actualPermissionDenialKeepsPublishedAndNonsecretData() {
        val existing = UUID.randomUUID()
        success(files.publish(existing, envelope()))
        Os.chmod(records.path, 320) // 0500: this app UID cannot create a new bundle.
        try {
            failure(VaultFileFailure.OutcomeUnknown, files.publish(UUID.randomUUID(), envelope()))
            assertArrayEquals(envelope(), success(files.read(existing)))
            assertArrayEquals(markerBytes, marker.readBytes())
        } finally { Os.chmod(records.path, 448) }
    }

    @Test fun wrappedDirectoryIoFailureKeepsUnknownOutcomeAndAllowsExactRetry() {
        val id = UUID.randomUUID()
        VaultFileProbe.callback = {
            if (it == VaultFileStep.FileSynced) {
                throw java.nio.file.DirectoryIteratorException(IOException("synthetic-directory-fault"))
            }
        }
        val result = files.publish(id, envelope())
        failure(VaultFileFailure.OutcomeUnknown, result)
        assertFalse(result.toString().contains("synthetic-directory-fault"))
        VaultFileProbe.callback = null
        success(files.publish(id, envelope()))
        assertArrayEquals(envelope(), success(files.read(id)))
    }

    private fun envelope(value: Int = 3): ByteArray =
        SecretEnvelope.encode(ByteArray(12) { 1 }, ByteArray(32) { value.toByte() })!!
    private fun finalFile(id: UUID) = File(records, "$id.record/envelope.bin")
    private fun pendingFile(id: UUID) = File(records, "$id.pending/envelope.bin")
    private fun write(file: File, bytes: ByteArray, mode: Int) {
        if (!file.parentFile!!.exists()) Os.mkdir(file.parentFile!!.path, 448)
        file.writeBytes(bytes)
        Os.chmod(file.path, mode)
    }
    private fun failure(expected: VaultFileFailure, result: VaultFileResult<*>) {
        assertTrue("Expected fixed failure but received $result", result is VaultFileResult.Failure)
        assertEquals(expected, (result as VaultFileResult.Failure).reason)
    }
    private fun <T> success(result: VaultFileResult<T>): T {
        assertTrue("Expected success but received $result", result is VaultFileResult.Success)
        return (result as VaultFileResult.Success<T>).value
    }
}
