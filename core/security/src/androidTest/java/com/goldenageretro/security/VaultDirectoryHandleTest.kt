/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * R4d platform experiment only: scoped descriptor mechanics, not a production observer or publisher.
 * Exact synthetic trees and deliberately hostile links never point outside this fixture.
 */
class VaultDirectoryHandleTest {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var sandbox: File
    private lateinit var directory: File
    private lateinit var outside: File
    private val originalBytes = byteArrayOf(1, 4, 9)
    private val outsideBytes = byteArrayOf(5, 8, 13)

    @Before fun prepare() {
        sandbox = File(real.noBackupFilesDir, "vault-directory-handle-test-${UUID.randomUUID()}")
        Os.mkdir(sandbox.path, 448)
        directory = File(sandbox, "original"); Os.mkdir(directory.path, 448)
        outside = File(sandbox, "outside"); Os.mkdir(outside.path, 448)
        write(File(directory, "source.bin"), originalBytes)
        write(File(outside, "source.bin"), outsideBytes)
        write(File(outside, "selected.bin"), outsideBytes)
    }

    @After fun cleanup() {
        assertArrayEquals(outsideBytes, File(outside, "source.bin").readBytes())
        assertArrayEquals(outsideBytes, File(outside, "selected.bin").readBytes())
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

    @Test fun descriptorSupportsBoundedEnumerationAndPrivateRead() {
        openDirectory(directory).use { handle ->
            val stat = Os.fstat(handle.fileDescriptor)
            assertEquals(Os.lstat(directory.path).st_ino, stat.st_ino)
            assertEquals(Os.lstat(directory.path).st_dev, stat.st_dev)
            assertEquals(listOf("source.bin"), entries(handle, 1))
            assertArrayEquals(originalBytes, read(handle, "source.bin"))
            assertEquals(OsConstants.FD_CLOEXEC,
                Os.fcntlInt(handle.fileDescriptor, OsConstants.F_GETFD, 0) and OsConstants.FD_CLOEXEC)
        }
    }

    @Test fun parentPathSubstitutionCannotRedirectAnOpenedDirectory() {
        openDirectory(directory).use { handle ->
            val before = Os.fstat(handle.fileDescriptor)
            substituteParent()
            assertArrayEquals(originalBytes, read(handle, "source.bin"))
            assertEquals(before.st_ino, Os.fstat(handle.fileDescriptor).st_ino)
            assertTrue(OsConstants.S_ISLNK(Os.lstat(directory.path).st_mode))
            assertEquals(listOf("source.bin"), entries(handle, 1))
        }
    }

    @Test fun finalSymlinkIsRefusedBeforeReadingItsTarget() {
        Os.symlink(File(outside, "source.bin").path, File(directory, "link.bin").path)
        openDirectory(directory).use { handle ->
            val failure = assertThrows(ErrnoException::class.java) { read(handle, "link.bin") }
            assertEquals(OsConstants.ELOOP, failure.errno)
        }
    }

    @Test fun intermediateDirectorySymlinkCannotBeOpenedAsAChildHandle() {
        Os.symlink(outside.path, File(directory, "linked").path)
        openDirectory(directory).use { handle ->
            val failure = assertThrows(ErrnoException::class.java) { openDirectory(child(handle, "linked")).close() }
            assertTrue(failure.errno in listOf(OsConstants.ELOOP, OsConstants.ENOTDIR))
        }
    }

    @Test fun hardLinkAttemptIsBlockedOrInspectedWithAnExplicitBranchResult() {
        try {
            Os.link(File(directory, "source.bin").path, File(directory, "hard.bin").path)
        } catch (error: ErrnoException) {
            assertTrue(error.errno in listOf(OsConstants.EACCES, OsConstants.EPERM))
            assertFalse(File(directory, "hard.bin").exists())
            assertEquals(1L, Os.lstat(File(directory, "source.bin").path).st_nlink)
            assertArrayEquals(originalBytes, File(directory, "source.bin").readBytes())
            report("DIRECTORY_LINK platform=denied opened-link-count-branch=NOT_RUN")
            return
        }
        openDirectory(directory).use { handle ->
            assertThrows(IllegalStateException::class.java) { read(handle, "hard.bin") }
            assertThrows(IllegalStateException::class.java) { read(handle, "source.bin") }
        }
        report("DIRECTORY_LINK platform=allowed opened-link-count-branch=PASS")
    }

    @Test fun nonregularAndNonprivateFilesAreRefused() {
        Os.mkdir(File(directory, "child").path, 448)
        write(File(directory, "mode.bin"), originalBytes)
        Os.chmod(File(directory, "mode.bin").path, 420)
        openDirectory(directory).use { handle ->
            assertThrows(IllegalStateException::class.java) { read(handle, "child") }
            assertThrows(IllegalStateException::class.java) { read(handle, "mode.bin") }
        }
    }

    @Test fun fileSubstitutionKeepsTheOpenedBytesButChangesTheNamedIdentity() {
        openDirectory(directory).use { handle ->
            val source = child(handle, "source.bin")
            val fd = Os.open(source.path, READ_FLAGS, 0)
            FileInputStream(fd).use { input ->
                val before = Os.fstat(fd)
                Os.rename(source.path, child(handle, "retained.bin").path)
                write(source, outsideBytes)
                assertArrayEquals(originalBytes, input.readBytes())
                assertEquals(before.st_ino, Os.fstat(fd).st_ino)
                assertNotEquals(before.st_ino, Os.lstat(source.path).st_ino)
            }
        }
    }

    @Test fun directoryWorkLimitRefusesInsteadOfReturningPartialNames() {
        repeat(20) { write(File(directory, "entry-$it"), byteArrayOf()) }
        openDirectory(directory).use { handle ->
            assertThrows(IllegalStateException::class.java) { entries(handle, 4) }
            assertEquals(21, entries(handle, 21).size)
        }
    }

    @Test fun controlPublicationAndFsyncStayOnThePinnedDirectoryAfterSubstitution() {
        val operation = UUID.randomUUID()
        val record = VaultControlRecord.Selection(operation,
            VaultRootIdentity(UUID.randomUUID(), UUID.randomUUID()), emptyList())
        val encoded = VaultControlCodec.encode(record)
        openDirectory(directory).use { handle ->
            substituteParent()
            val pending = child(handle, "selected.pending")
            val fd = Os.open(pending.path, WRITE_FLAGS, 384)
            FileOutputStream(fd).use { output ->
                output.write(encoded); Os.fchmod(fd, 256); Os.fsync(fd)
            }
            Os.rename(pending.path, child(handle, "selected.bin").path)
            Os.fsync(handle.fileDescriptor)
            val observed = read(handle, "selected.bin")
            assertArrayEquals(encoded, observed)
            val decoded = VaultControlCodec.decode(observed) as VaultControlRecord.Selection
            assertEquals(operation, decoded.operation)
            assertEquals(record.current, decoded.current)
            assertFalse(child(handle, "selected.pending").exists())
            assertEquals(256, Os.lstat(child(handle, "selected.bin").path).st_mode and 511)
        }
        assertArrayEquals(encoded, File(sandbox, "retained/selected.bin").readBytes())
    }

    @Test fun childComponentsCannotInjectAPathOrChooseAnotherDescriptor() {
        openDirectory(directory).use { handle ->
            for (name in listOf("", ".", "..", "../outside", "/proc/self/fd/0", "a/b", "a\\b", "a\u0000b")) {
                assertThrows(IllegalArgumentException::class.java) { child(handle, name) }
            }
        }
    }

    @Test fun directoryDescriptorClosesWithoutClosingAnIndependentDuplicate() {
        val first = openDirectory(directory)
        val fd = first.fileDescriptor
        ParcelFileDescriptor.dup(fd).use { other ->
            first.close()
            assertThrows(ErrnoException::class.java) { Os.fstat(fd) }
            assertArrayEquals(originalBytes, read(other, "source.bin"))
        }
    }

    private fun substituteParent() {
        Os.rename(directory.path, File(sandbox, "retained").path)
        Os.symlink(outside.path, directory.path)
    }

    /** Public API only; the duplicate owns its lifetime and no raw descriptor is leaked. */
    private fun openDirectory(path: File): ParcelFileDescriptor {
        // O_DIRECTORY is not an exposed OsConstants SDK field; classify the opened handle before use.
        val fd = Os.open(path.path, READ_FLAGS, 0)
        try {
            val stat = Os.fstat(fd)
            check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_mode and 63 == 0)
            val duplicate = ParcelFileDescriptor.dup(fd)
            var ready = false
            try {
                Os.fcntlInt(duplicate.fileDescriptor, OsConstants.F_SETFD, OsConstants.FD_CLOEXEC)
                ready = true
                return duplicate
            } finally { if (!ready) duplicate.close() }
        } finally { Os.close(fd) }
    }

    private fun child(handle: ParcelFileDescriptor, name: String): File {
        require(name.matches(Regex("[a-z0-9.-]{1,40}")) && name != "." && name != "..")
        return File("/proc/self/fd/${handle.fd}", name)
    }

    /** Only this fixture's already-owned descriptor path is allowed; no caller path is enumerated. */
    private fun entries(handle: ParcelFileDescriptor, limit: Int): List<String> {
        val result = mutableListOf<String>()
        Files.newDirectoryStream(File("/proc/self/fd/${handle.fd}").toPath()).use { stream ->
            val iterator = stream.iterator()
            while (iterator.hasNext()) {
                check(result.size < limit) { "Enumeration budget exceeded" }
                result += iterator.next().fileName.toString()
            }
        }
        return result.sorted()
    }

    private fun read(handle: ParcelFileDescriptor, name: String): ByteArray {
        val fd = Os.open(child(handle, name).path, READ_FLAGS, 0)
        return FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_nlink == 1L)
            check(stat.st_mode and 511 in listOf(256, 384) && stat.st_size in 0..4096)
            val bytes = ByteArray(stat.st_size.toInt())
            var offset = 0
            while (offset < bytes.size) {
                val count = input.read(bytes, offset, bytes.size - offset); check(count > 0); offset += count
            }
            check(input.read() == -1)
            bytes
        }
    }

    private fun write(file: File, bytes: ByteArray) {
        val fd = Os.open(file.path, WRITE_FLAGS, 384)
        FileOutputStream(fd).use { it.write(bytes) }
    }

    private fun report(text: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0,
            android.os.Bundle().apply { putString("stream", "\n$text\n") })
    }

    companion object {
        private val READ_FLAGS = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
            OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC
        private val WRITE_FLAGS = OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or
            OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC
    }
}
