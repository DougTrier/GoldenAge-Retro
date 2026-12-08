/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.system.ErrnoException
import android.system.StructStat
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Pinned directory adapter; bounded archive mutations require the journal opening owner (INV-113).
 * A handle keeps its exact acquisition role for every revalidation; descendants are always VaultOwned.
 */
internal class VaultReadDirectory private constructor(
    private val handle: ParcelFileDescriptor,
    private val path: File,
    private val initial: StructStat,
    private val role: VaultDirectoryRole,
) : AutoCloseable {
    val identity = VaultDirectoryIdentity(initial.st_dev, initial.st_ino)
    val metadata: ByteArray get() = metadata(initial)
    private val anchored get() = File("/proc/self/fd/${handle.fd}")

    fun child(name: String): VaultReadDirectory = acquire(childPath(name), VaultDirectoryRole.VaultOwned)

    /** Only ENOENT at this pinned parent's one-component child establishes absence. */
    fun optionalChild(name: String): VaultReadDirectory? = try { child(name) } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) null else throw error
    }

    fun entries(limit: Int, coroutine: CoroutineContext): List<String> {
        coroutine.ensureActive()
        val result = mutableListOf<String>()
        Files.newDirectoryStream(anchored.toPath()).use { stream ->
            val iterator = stream.iterator()
            while (iterator.hasNext()) {
                coroutine.ensureActive()
                demand(result.size < limit, VaultFileFailure.BudgetExceeded)
                val name = iterator.next().fileName.toString()
                demand(validName(name), VaultFileFailure.CorruptOrUnsafe)
                result += name
            }
        }
        return result.sorted()
    }

    /** Recheck both pinned handle and its original name; an unlinked handle is not a current source. */
    fun revalidate() {
        demand(metadata.contentEquals(metadata(Os.fstat(handle.fileDescriptor))), VaultFileFailure.Conflict)
        demand(metadata.contentEquals(metadata(Os.lstat(path.path))), VaultFileFailure.Conflict)
    }

    /** Own mkdir/rename changes timestamps; identity, private ownership and mode must still match. */
    fun revalidateIdentity() {
        for (live in listOf(Os.fstat(handle.fileDescriptor), Os.lstat(path.path))) {
            directory(live, role)
            demand(live.st_dev == initial.st_dev && live.st_ino == initial.st_ino &&
                live.st_mode == initial.st_mode && live.st_uid == initial.st_uid && live.st_gid == initial.st_gid,
                VaultFileFailure.Conflict)
        }
    }

    fun synchronize() {
        revalidateIdentity()
        Os.fsync(handle.fileDescriptor)
    }

    /** Synchronize only the exact bounded regular file already acquired by the complete observer. */
    fun synchronizeFile(name: String, expected: VaultControlFileObservation) {
        val child = childPath(name)
        val fd = Os.open(child.path, READ_FLAGS, 0)
        // Android's stream wrapper does not own an externally supplied FileDescriptor; Os.open has its own close.
        try { FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            regular(stat)
            demand(stat.st_size == expected.size.toLong(), VaultFileFailure.Conflict)
            val bytes = ByteArray(expected.size)
            var offset = 0
            while (offset < bytes.size) {
                val count = input.read(bytes, offset, bytes.size - offset)
                demand(count > 0, VaultFileFailure.Conflict)
                offset += count
            }
            demand(input.read() == -1 && VaultControlFileObservation(metadata(stat), bytes).digest == expected.digest,
                VaultFileFailure.Conflict)
            demand(metadata(stat).contentEquals(metadata(Os.lstat(child.path))), VaultFileFailure.Conflict)
            Os.fsync(fd)
        } } finally { Os.close(fd) }
    }

    /** Exclusive creation; EEXIST is never adopted as a reservation made by this writer. */
    fun reserveChild(name: String): VaultReadDirectory {
        Os.mkdir(childPath(name).path, PRIVATE_DIRECTORY_MODE)
        return child(name)
    }

    /** Exclusive empty candidate file; only an admitted preparation may initialize it later. */
    fun createCandidateDatabase() {
        val fd = Os.open(childPath("journal.db").path,
            WRITE_FLAGS or OsConstants.O_CREAT or OsConstants.O_EXCL, PRIVATE_FILE_MODE)
        try {
            regular(Os.fstat(fd))
            VaultPreparationProbe.reached(VaultPreparationStep.DatabaseCreated)
        } finally { Os.close(fd) }
    }

    /** No content writes: synchronize the exact observed private file, including SQLite sidecars. */
    fun synchronizeCandidateFile(name: String, expected: ObservedFile) {
        demand(name in candidateFiles, VaultFileFailure.InvalidInput)
        val path = childPath(name)
        val fd = Os.open(path.path, READ_FLAGS, 0)
        try {
            regular(Os.fstat(fd))
            demand(expected.metadata.contentEquals(metadata(Os.fstat(fd))) &&
                expected.metadata.contentEquals(metadata(Os.lstat(path.path))), VaultFileFailure.Conflict)
            Os.fsync(fd)
            demand(expected.metadata.contentEquals(metadata(Os.fstat(fd))) &&
                expected.metadata.contentEquals(metadata(Os.lstat(path.path))), VaultFileFailure.Conflict)
        } finally { Os.close(fd) }
    }

    /** Exact prefix-only publication. Never repair a lost Open anchor or truncate surviving bytes. */
    fun completeCandidateAnchor(expected: ByteArray, observed: ObservedFile?): ObservedFile {
        demand(expected.size == ANCHOR_BYTES, VaultFileFailure.InvalidInput)
        val path = childPath("journal.anchor")
        val sealed = observed?.let {
            ByteBuffer.wrap(it.metadata).getInt(MODE_OFFSET) and MODE_MASK == SEALED_FILE_MODE
        } == true
        val flags = if (sealed) READ_FLAGS else WRITE_FLAGS or
            if (observed == null) OsConstants.O_CREAT or OsConstants.O_EXCL else 0
        val fd = Os.open(path.path, flags, PRIVATE_FILE_MODE)
        val completed = try {
            val initial = Os.fstat(fd)
            regular(initial)
            demand(initial.st_size <= expected.size, VaultFileFailure.Conflict)
            val prefix = readControl(fd, initial.st_size.toInt())
            demand(if (observed == null) prefix.isEmpty() else
                metadata(initial).contentEquals(observed.metadata) && prefix.contentEquals(observed.copyBytes()),
                VaultFileFailure.Conflict)
            demand(prefix.indices.all { prefix[it] == expected[it] } &&
                metadata(initial).contentEquals(metadata(Os.lstat(path.path))), VaultFileFailure.Conflict)
            demand(if (sealed) prefix.size == expected.size else initial.st_mode and MODE_MASK == PRIVATE_FILE_MODE,
                VaultFileFailure.CorruptOrUnsafe)
            if (observed == null) VaultPreparationProbe.reached(VaultPreparationStep.AnchorCreated)
            VaultPreparationProbe.reached(VaultPreparationStep.AnchorPrefixVerified)
            appendAnchor(fd, expected, prefix.size)
            Os.lseek(fd, 0, OsConstants.SEEK_SET)
            demand(readControl(fd, expected.size).contentEquals(expected), VaultFileFailure.Conflict)
            VaultPreparationProbe.reached(VaultPreparationStep.AnchorComplete)
            if (!sealed) Os.fchmod(fd, SEALED_FILE_MODE)
            VaultPreparationProbe.reached(VaultPreparationStep.AnchorSealed)
            Os.fsync(fd)
            val final = metadata(Os.fstat(fd))
            demand(final.contentEquals(metadata(Os.lstat(path.path))), VaultFileFailure.Conflict)
            VaultPreparationProbe.reached(VaultPreparationStep.AnchorSynced)
            ObservedFile(final, VaultControlDigest(MessageDigest.getInstance("SHA-256").digest(expected)),
                expected.size.toLong(), expected.copyOf())
        } finally { Os.close(fd) }
        synchronize()
        VaultPreparationProbe.reached(VaultPreparationStep.AnchorDirectorySynced)
        return completed
    }

    private fun appendAnchor(fd: java.io.FileDescriptor, expected: ByteArray, prefixBytes: Int) {
        var written = prefixBytes
        var first = true
        while (written < expected.size) {
            val amount = if (first) maxOf(1, (expected.size - written) / 2) else expected.size - written
            val count = Os.write(fd, expected, written, amount)
            demand(count > 0, VaultFileFailure.Conflict)
            written += count
            if (first) VaultPreparationProbe.reached(VaultPreparationStep.AnchorFirstAppend)
            first = false
        }
    }

    /** Requires sole opening ownership and a complete source observation immediately before use. */
    fun moveChild(name: String, target: VaultReadDirectory, targetName: String) {
        val destination = target.childPath(targetName)
        val absent = try { Os.lstat(destination.path); false } catch (error: ErrnoException) {
            if (error.errno != OsConstants.ENOENT) throw error
            true
        }
        demand(absent, VaultFileFailure.Conflict)
        Os.rename(childPath(name).path, destination.path)
    }

    /** Complete an independently authorized prefix without truncation; opening admission is required. */
    fun appendControl(expected: ByteArray, observed: VaultControlFileObservation?): VaultControlFileObservation {
        demand(expected.size in 1..VaultControlFileObservation.MAX_BYTES, VaultFileFailure.InvalidInput)
        val path = childPath("record.bin")
        val create = if (observed == null) OsConstants.O_CREAT or OsConstants.O_EXCL else 0
        val fd = Os.open(path.path, WRITE_FLAGS or create, PRIVATE_FILE_MODE)
        try {
            val initial = Os.fstat(fd)
            regular(initial)
            demand(initial.st_size <= expected.size, VaultFileFailure.Conflict)
            val prefix = readControl(fd, initial.st_size.toInt())
            val observedMatches = if (observed == null) prefix.isEmpty() else
                VaultControlFileObservation(metadata(initial), prefix).digest == observed.digest
            demand(observedMatches && prefix.indices.all { prefix[it] == expected[it] }, VaultFileFailure.Conflict)
            demand(metadata(initial).contentEquals(metadata(Os.lstat(path.path))), VaultFileFailure.Conflict)
            if (observed == null) VaultPublicationProbe.reached(VaultPublicationStep.FileCreated)
            VaultPublicationProbe.reached(VaultPublicationStep.PrefixVerified)
            var written = prefix.size
            var first = true
            while (written < expected.size) {
                val limit = if (first) maxOf(1, (expected.size - written) / 2) else expected.size - written
                val count = Os.write(fd, expected, written, limit)
                demand(count > 0, VaultFileFailure.Conflict)
                written += count
                if (first) VaultPublicationProbe.reached(VaultPublicationStep.FirstAppendWritten)
                first = false
            }
            Os.lseek(fd, 0, OsConstants.SEEK_SET)
            demand(readControl(fd, expected.size).contentEquals(expected), VaultFileFailure.Conflict)
            VaultPublicationProbe.reached(VaultPublicationStep.RecordComplete)
            VaultPublicationProbe.reached(VaultPublicationStep.BeforeFileSync)
            Os.fsync(fd)
            VaultPublicationProbe.reached(VaultPublicationStep.FileSynced)
            val final = Os.fstat(fd)
            regular(final)
            demand(metadata(final).contentEquals(metadata(Os.lstat(path.path))), VaultFileFailure.Conflict)
            return VaultControlFileObservation(metadata(final), expected)
        } finally { Os.close(fd) }
    }

    /** Replace only an exactly observed regular control, or require an absent name. */
    fun publishControl(
        target: VaultReadDirectory, previous: VaultControlFileObservation?, coroutine: CoroutineContext,
        slot: VaultControlSlot = VaultControlSlot.Replacement,
    ) {
        demand(slot in setOf(VaultControlSlot.Selected, VaultControlSlot.Replacement, VaultControlSlot.Completed),
            VaultFileFailure.InvalidInput)
        if (previous == null) moveChild("record.bin", target, slot.fileName) else {
            val live = target.file(slot.fileName, VaultControlFileObservation.MAX_BYTES.toLong(),
                coroutine, capture = true)
            val liveBytes = checkNotNull(live.copyBytes()) { "Captured control file bytes missing" }
            demand(VaultControlFileObservation(live.metadata, liveBytes).digest == previous.digest,
                VaultFileFailure.Conflict)
            Os.rename(childPath("record.bin").path, target.childPath(slot.fileName).path)
        }
    }

    /** Exact authorized empty stage only. Files.delete refuses nonempty directories; never recursive. */
    fun removeEmptyControl(name: String, owned: VaultDirectoryIdentity, coroutine: CoroutineContext) {
        child(name).use { stage ->
            demand(stage.identity == owned && stage.entries(1, coroutine).isEmpty(), VaultFileFailure.Conflict)
            stage.revalidateIdentity()
            Files.delete(childPath(name).toPath())
        }
    }

    private fun readControl(fd: java.io.FileDescriptor, size: Int): ByteArray {
        val bytes = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val count = Os.read(fd, bytes, offset, size - offset)
            demand(count > 0, VaultFileFailure.Conflict)
            offset += count
        }
        demand(Os.read(fd, ByteArray(1), 0, 1) == 0, VaultFileFailure.Conflict)
        return bytes
    }

    fun file(name: String, limit: Long, coroutine: CoroutineContext, capture: Boolean = false): ObservedFile {
        coroutine.ensureActive()
        demand(!capture || limit in 0..MAX_CAPTURE_BYTES, VaultFileFailure.InvalidInput)
        val path = childPath(name)
        val before = Os.lstat(path.path)
        regular(before)
        demand(before.st_size <= limit, VaultFileFailure.BudgetExceeded)
        val fd = Os.open(path.path, READ_FLAGS, 0)
        // The stream closes its wrapper; finally closes our actual Os-owned descriptor, also on cancellation.
        return try { FileInputStream(fd).use { input ->
            val opened = Os.fstat(fd)
            regular(opened)
            val stamp = metadata(before)
            demand(stamp.contentEquals(metadata(opened)), VaultFileFailure.Conflict)
            val captured = if (capture) ByteArray(opened.st_size.toInt()) else null
            val first = hash(input, opened.st_size, coroutine, captured)
            Os.lseek(fd, 0, OsConstants.SEEK_SET)
            // Same-size writes can share a filesystem timestamp tick. Compare the bytes again.
            demand(first == hash(input, opened.st_size, coroutine), VaultFileFailure.Conflict)
            demand(stamp.contentEquals(metadata(Os.fstat(fd))), VaultFileFailure.Conflict)
            demand(stamp.contentEquals(metadata(Os.lstat(path.path))), VaultFileFailure.Conflict)
            ObservedFile(stamp, first, opened.st_size, captured)
        } } finally { Os.close(fd) }
    }

    private fun hash(
        input: FileInputStream, size: Long, coroutine: CoroutineContext, capture: ByteArray? = null,
    ): VaultControlDigest {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        var remaining = size
        while (remaining > 0) {
            coroutine.ensureActive()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            demand(count > 0, VaultFileFailure.Conflict)
            hash.update(buffer, 0, count)
            capture?.let { buffer.copyInto(it, (size - remaining).toInt(), 0, count) }
            remaining -= count
            VaultObservationProbe.reached(VaultObservationStep.FileChunk)
        }
        coroutine.ensureActive()
        demand(input.read() == -1, VaultFileFailure.Conflict)
        return VaultControlDigest(hash.digest())
    }

    private fun childPath(name: String): File {
        demand(validName(name), VaultFileFailure.InvalidInput)
        return File(anchored, name)
    }

    override fun close() { handle.close() }
    override fun toString(): String = "VaultReadDirectory"

    /** Internal framing input only; never contains source bytes or a caller-visible path. */
    class ObservedFile(
        val metadata: ByteArray, val digest: VaultControlDigest, val bytes: Long, private val captured: ByteArray?,
    ) {
        fun copyBytes(): ByteArray? = captured?.copyOf()
        override fun toString(): String = "VaultObservedFile"
    }

    companion object {
        private const val BUFFER_BYTES = 8192
        private const val PRIVATE_DIRECTORY_MODE = 448 // 0700
        private const val PRIVATE_FILE_MODE = 384 // 0600
        private const val SEALED_FILE_MODE = 256 // 0400
        private const val ANCHOR_BYTES = 21
        private const val MODE_OFFSET = 16
        private const val MODE_MASK = 511 // 0777
        private const val MAX_CAPTURE_BYTES = 512L
        private const val UNSAFE_MODE = 3647 // 07077: special, group and other bits.
        private val candidateFiles = setOf("journal.anchor", "journal.db", "journal.db-wal",
            "journal.db-shm", "journal.db-journal", "journal.db.lck")
        private val READ_FLAGS = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
            OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC
        private val WRITE_FLAGS = OsConstants.O_RDWR or OsConstants.O_APPEND or OsConstants.O_NOFOLLOW or
            OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC

        /** Arbitrary paths are always vault-owned and strict; there is no weaker retry. */
        fun open(path: File): VaultReadDirectory = acquire(path, VaultDirectoryRole.VaultOwned)

        /**
         * The only Android-managed acquisition: the exact Context.noBackupFilesDir, never a caller path.
         * Read-only; the platform-owned parent is never created, chmodded, reset or adopted here.
         */
        fun openAndroidBase(context: Context): VaultReadDirectory =
            acquire(context.noBackupFilesDir, VaultDirectoryRole.AndroidManagedBase)

        private fun acquire(path: File, role: VaultDirectoryRole): VaultReadDirectory {
            val before = Os.lstat(path.path)
            directory(before, role)
            val fd = Os.open(path.path, READ_FLAGS, 0)
            try {
                val opened = Os.fstat(fd)
                directory(opened, role)
                demand(metadata(before).contentEquals(metadata(opened)), VaultFileFailure.Conflict)
                val owned = ParcelFileDescriptor.dup(fd)
                var ready = false
                try {
                    Os.fcntlInt(owned.fileDescriptor, OsConstants.F_SETFD, OsConstants.FD_CLOEXEC)
                    val result = VaultReadDirectory(owned, path, opened, role)
                    ready = true
                    return result
                } finally { if (!ready) owned.close() }
            } finally { Os.close(fd) }
        }

        private fun directory(stat: StructStat, role: VaultDirectoryRole) {
            demand(VaultDirectoryPolicy.accepts(role, stat), VaultFileFailure.CorruptOrUnsafe)
        }

        private fun regular(stat: StructStat) {
            demand(OsConstants.S_ISREG(stat.st_mode) && stat.st_ino != 0L && stat.st_uid == Process.myUid() &&
                stat.st_nlink == 1L && stat.st_size >= 0 && stat.st_mode and UNSAFE_MODE == 0,
                VaultFileFailure.CorruptOrUnsafe)
        }

        private fun validName(name: String): Boolean = name.length in 1..VaultManifestEncoder.MAX_NAME &&
            name != "." && name != ".." && name.all { it in 'a'..'z' || it in '0'..'9' || it in ".-" }

        private fun metadata(stat: StructStat): ByteArray = ByteBuffer.allocate(VaultManifestEncoder.METADATA_BYTES)
            .putLong(stat.st_dev).putLong(stat.st_ino).putInt(stat.st_mode).putInt(stat.st_uid).putInt(stat.st_gid)
            .putLong(stat.st_nlink).putLong(stat.st_size).putLong(stat.st_mtim.tv_sec).putLong(stat.st_mtim.tv_nsec)
            .putLong(stat.st_ctim.tv_sec).putLong(stat.st_ctim.tv_nsec).array()
    }
}

/** Fixed private failure, mapped at the observation boundary without OS details. */
internal class VaultObservationFailure(val reason: VaultFileFailure) : RuntimeException()

internal fun demand(condition: Boolean, reason: VaultFileFailure) {
    if (!condition) throw VaultObservationFailure(reason)
}

internal enum class VaultObservationStep { DirectoryListed, FileChunk, SourceRead }
