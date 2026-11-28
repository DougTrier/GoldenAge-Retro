/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.os.Process
import android.os.StatFs
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

internal data class ContentIdentity(val sha256: String, val bytes: Long) {
    init { require(sha256.matches(Regex("[0-9a-f]{64}")) && bytes in 0..MAX_BLOB_BYTES) }
}
internal data class StagedBlob(val namespace: String, val operationId: UUID, val content: ContentIdentity)
internal data class PublishedBlob(val content: ContentIdentity)
internal class FileWorkBusy : IOException("Managed file work is at capacity")
internal class FileLimitExceeded : IOException("Managed file byte limit exceeded")
internal class FileIdentityMismatch : IOException("Managed file identity mismatch")
internal class FileHeadroomUnavailable : IOException("Insufficient space for safe publication")

private const val MAX_BLOB_BYTES = 128L * 1024 * 1024
private const val MAX_JOURNAL_BYTES = 16 * 1024

/** Opaque byte preservation only; publication does not imply media validation or theme selection. */
internal class DurableFiles private constructor(private val root: File) {
    private val staging = File(root, "staging")
    private val objects = File(root, "objects")
    private val journals = File(root, "journals")

    companion object {
        private val streams = Semaphore(2)
        private val activeStages = mutableSetOf<String>()
        private val reservations = mutableMapOf<String, Long>()
        suspend fun open(context: Context, namespace: String): DurableFiles = withContext(Dispatchers.IO) {
            require(namespace.matches(Regex("[a-zA-Z0-9_-]{1,64}")))
            val parent = context.applicationContext.noBackupFilesDir
            requireDirectory(parent)
            val root = File(parent, namespace)
            directory(root, parent)
            DurableFiles(root).also {
                directory(it.staging, root)
                directory(it.objects, root)
                directory(it.journals, root)
            }
        }

        private fun directory(file: File, parent: File) {
            try { Os.mkdir(file.path, 448) } catch (error: ErrnoException) {
                if (error.errno != OsConstants.EEXIST) throw error
            }
            requireDirectory(file)
            syncDirectory(parent)
        }

        private fun requireDirectory(file: File) {
            val stat = Os.lstat(file.path)
            check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid())
        }

        private fun syncDirectory(file: File) {
            val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
            try {
                check(OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
                Os.fsync(fd)
            } finally { Os.close(fd) }
        }
    }

    suspend fun stage(operationId: UUID, source: InputStream, maxBytes: Long): StagedBlob {
        require(maxBytes in 1..MAX_BLOB_BYTES)
        coroutineContext.ensureActive()
        if (!streams.tryAcquire()) throw FileWorkBusy()
        val operationKey = "${root.path}/$operationId"
        var admitted = false
        try {
            synchronized(Companion) {
                if (!activeStages.add(operationKey)) throw FileWorkBusy()
                admitted = true
            }
            return withContext(Dispatchers.IO) {
                checkRoots()
                reserve(operationKey, maxBytes)
                val file = File(staging, "$operationId.part")
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                // Across instances, at most four128MiB staging files; abandoned parts consume slots.
                val fd = synchronized(Companion) {
                    Files.newDirectoryStream(staging.toPath()).use { entries ->
                        var count = 0
                        for (ignored in entries) if (++count >= 4) throw FileWorkBusy()
                    }
                    Os.open(file.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or
                        OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 384)
                }
                // The stream borrows this Os-owned descriptor; every exit closes it explicitly.
                try {
                    FileOutputStream(fd).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var nextSpaceCheck = 16L * 1024 * 1024
                        while (true) {
                            coroutineContext.ensureActive()
                            var count = source.read(buffer)
                            if (count < 0) break
                            if (count == 0) {
                                val one = source.read()
                                if (one < 0) break
                                buffer[0] = one.toByte(); count = 1
                            }
                            if (count > maxBytes - total) throw FileLimitExceeded()
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            total += count
                            synchronized(Companion) { reservations[operationKey] = maxBytes - total }
                            if (total >= nextSpaceCheck) {
                                reserve(operationKey, maxBytes - total)
                                nextSpaceCheck += 16L * 1024 * 1024
                            }
                        }
                        Os.fchmod(fd, 256) // Read-only after sealing; publication never rewrites these bytes.
                        Os.fsync(fd)
                    }
                } finally {
                    Os.close(fd)
                }
                syncDirectory(staging)
                StagedBlob(root.path, operationId, ContentIdentity(hex(digest.digest()), total))
            }
        } finally {
            if (admitted) synchronized(Companion) {
                activeStages.remove(operationKey)
                reservations.remove(operationKey)
            }
            streams.release()
        }
    }

    suspend fun resumeStage(operationId: UUID, expected: ContentIdentity): StagedBlob = withContext(Dispatchers.IO) {
        checkRoots()
        val bundle = File(staging, "$operationId.bundle")
        val part = File(staging, "$operationId.part")
        val source = if (exists(bundle)) {
            requireDirectory(bundle)
            // A protected publication can leave a writable partial duplicate. Its sealed
            // original is the recovery authority; publish still validates the duplicate
            // before rebuilding it and refuses sealed mismatches or unsafe entries.
            if (exists(part)) {
                val stat = Os.lstat(part.path)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_mode and 511 == 256)
                part
            } else File(bundle, "original.blob")
        } else part
        verify(source, expected, synchronize = true)
        if (exists(bundle)) syncDirectory(bundle)
        syncDirectory(staging)
        StagedBlob(root.path, operationId, expected)
    }

    suspend fun publish(staged: StagedBlob, retainStage: Boolean = false): PublishedBlob = withContext(NonCancellable + Dispatchers.IO) {
        require(staged.namespace == root.path)
        checkRoots()
        synchronized(Companion) {
            if ("${root.path}/${staged.operationId}" in activeStages) throw FileWorkBusy()
            val part = File(staging, "${staged.operationId}.part")
            val bundle = File(staging, "${staged.operationId}.bundle")
            val source = File(bundle, "original.blob")
            val destination = File(objects, staged.content.sha256)
            // Retirement can remove the last recovery pin between attempts. An existing
            // duplicate still needs the same verified rebuild path; terminal cleanup
            // releases the part only after registration commits and no owner needs it.
            val resumeDuplicate = exists(part) && exists(bundle) && exists(source)
            if (retainStage || resumeDuplicate) {
                Files.newDirectoryStream(staging.toPath()).use { entries ->
                    var count = 0
                    for (entry in entries) {
                        if (++count > 5) throw FileWorkBusy()
                        val name = entry.fileName.toString()
                        if (name.endsWith(".bundle") && name != bundle.name) throw FileWorkBusy()
                    }
                    if (!exists(bundle) && count >= 5) throw FileWorkBusy()
                }
                if (exists(bundle)) requireDirectory(bundle)
                // A prior unprotected attempt may have moved the part into its bundle.
                if (!exists(part)) {
                    verify(source, staged.content, synchronize = true)
                    Os.rename(source.path, part.path)
                    syncDirectory(bundle); syncDirectory(staging)
                }
                verify(part, staged.content, synchronize = true)
                if (!exists(bundle)) Os.mkdir(bundle.path, 448)
                copyProtectedStage(part, source, staged)
            } else if (!exists(bundle)) {
                verify(part, staged.content, synchronize = true)
                Os.mkdir(bundle.path, 448)
                Os.rename(part.path, source.path)
            } else {
                requireDirectory(bundle)
                // Recovery after mkdir but before moving the sealed part.
                if (!exists(source)) {
                    verify(part, staged.content, synchronize = true)
                    Os.rename(part.path, source.path)
                }
            }
            UpgradeProbe.reached(UpgradeStep.AssetAfterBundleMove)
            verify(source, staged.content, synchronize = true)
            syncDirectory(bundle)
            syncDirectory(staging)
            // A nonempty destination directory cannot be replaced by rename. No hard links required.
            try { Os.rename(bundle.path, destination.path) } catch (error: ErrnoException) {
                if (error.errno != OsConstants.EEXIST && error.errno != OsConstants.ENOTEMPTY) throw error
                requireDirectory(destination)
                verify(File(destination, "original.blob"), staged.content, synchronize = true)
                syncDirectory(destination)
                syncDirectory(objects)
                Os.remove(source.path)
                Os.remove(bundle.path)
            }
            UpgradeProbe.reached(UpgradeStep.AssetAfterPublicationRename)
            syncDirectory(objects)
            syncDirectory(staging)
        }
        PublishedBlob(staged.content)
    }

    // One transient publication copy, not another admitted import. The sealed recovery part
    // survives every boundary; only its redundant writable duplicate may be rebuilt on retry.
    private fun copyProtectedStage(part: File, destination: File, staged: StagedBlob) {
        if (exists(destination)) {
            val stat = Os.lstat(destination.path)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid())
            if (stat.st_mode and 511 == 256) {
                verify(destination, staged.content, synchronize = true)
                return
            }
            check(stat.st_mode and 511 == 384)
            Os.remove(destination.path)
            syncDirectory(requireNotNull(destination.parentFile))
        }
        if (!streams.tryAcquire()) throw FileWorkBusy()
        val key = "${root.path}/${staged.operationId}/publication"
        try {
            checkPublicationBudget(staged.content.bytes)
            reserve(key, staged.content.bytes)
            val inputFd = Os.open(part.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
            try {
                FileInputStream(inputFd).use { input ->
                    val stat = Os.fstat(inputFd)
                    check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_mode and 511 == 256)
                    check(stat.st_size == staged.content.bytes)
                    val outputFd = Os.open(destination.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or
                        OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 384)
                    try {
                        FileOutputStream(outputFd).use { output ->
                            val hash = MessageDigest.getInstance("SHA-256")
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (count > staged.content.bytes - total) throw FileIdentityMismatch()
                                output.write(buffer, 0, count); hash.update(buffer, 0, count); total += count
                                reservations[key] = staged.content.bytes - total
                                UpgradeProbe.reached(UpgradeStep.AssetDuringProtectedPublicationCopy)
                            }
                            if (total != staged.content.bytes || hex(hash.digest()) != staged.content.sha256) throw FileIdentityMismatch()
                            UpgradeProbe.reached(UpgradeStep.AssetBeforeProtectedPublicationSeal)
                            Os.fchmod(outputFd, 256); Os.fsync(outputFd)
                        }
                    } finally {
                        Os.close(outputFd)
                    }
                }
            } finally {
                Os.close(inputFd)
            }
        } finally {
            reservations.remove(key)
            streams.release()
        }
    }

    internal fun checkPublicationBudget(additionalBytes: Long) = synchronized(Companion) {
        require(additionalBytes in 0..MAX_BLOB_BYTES)
        var bytes = additionalBytes
        Files.newDirectoryStream(staging.toPath()).use { entries ->
            var count = 0
            for (entry in entries) {
                if (++count > 5) throw FileLimitExceeded()
                val file = entry.toFile()
                val payload = if (file.name.endsWith(".bundle")) {
                    requireDirectory(file)
                    File(file, "original.blob").takeIf(::exists) ?: continue
                } else file
                val stat = Os.lstat(payload.path)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_size in 0..MAX_BLOB_BYTES)
                bytes = Math.addExact(bytes, stat.st_size)
            }
        }
        for ((key, remaining) in reservations) if (key.startsWith("${root.path}/")) bytes = Math.addExact(bytes, remaining)
        if (bytes > 4 * MAX_BLOB_BYTES) throw FileLimitExceeded()
    }

    suspend fun inspectSealedStage(operationId: UUID): StagedBlob? = withContext(Dispatchers.IO) {
        checkRoots()
        val part = File(staging, "$operationId.part")
        if (!exists(part)) return@withContext null
        val fd = Os.open(part.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
        val identity = try {
            FileInputStream(fd).use { input ->
                val stat = Os.fstat(fd)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid())
                check(stat.st_mode and 511 == 256) { "Incomplete writable stage must not be adopted" }
                check(stat.st_size in 0..MAX_BLOB_BYTES)
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    check(total <= stat.st_size)
                    digest.update(buffer, 0, count)
                }
                check(total == stat.st_size)
                Os.fsync(fd)
                ContentIdentity(hex(digest.digest()), total)
            }
        } finally {
            Os.close(fd)
        }
        syncDirectory(staging)
        StagedBlob(root.path, operationId, identity)
    }

    suspend fun findPublished(expected: ContentIdentity): PublishedBlob? = withContext(Dispatchers.IO) {
        checkRoots()
        if (!exists(File(objects, expected.sha256))) null else verifyPublished(expected)
    }

    suspend fun verifyPublished(expected: ContentIdentity): PublishedBlob = withContext(Dispatchers.IO) {
        checkRoots()
        val directory = File(objects, expected.sha256)
        requireDirectory(directory)
        verify(File(directory, "original.blob"), expected, synchronize = true)
        syncDirectory(directory)
        syncDirectory(objects)
        PublishedBlob(expected)
    }

    suspend fun discardRedundantPublication(operationId: UUID, expected: ContentIdentity?) = withContext(NonCancellable + Dispatchers.IO) {
        checkRoots()
        val bundle = File(staging, "$operationId.bundle")
        if (!exists(bundle)) return@withContext
        // A bundle without a complete independent part may be the only recovery source.
        val protected = inspectSealedStage(operationId) ?: return@withContext
        if (expected != null && protected.content != expected) throw FileIdentityMismatch()
        synchronized(Companion) {
            if ("${root.path}/$operationId" in activeStages) throw FileWorkBusy()
            requireDirectory(bundle)
            verify(File(staging, "$operationId.part"), protected.content, synchronize = true)
            val duplicate = File(bundle, "original.blob")
            if (exists(duplicate)) {
                val stat = Os.lstat(duplicate.path)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid())
                check(stat.st_mode and 511 in setOf(256, 384))
                if (stat.st_mode and 511 == 256) verify(duplicate, protected.content, synchronize = true)
                Os.remove(duplicate.path)
            }
            Os.remove(bundle.path)
            syncDirectory(staging)
        }
    }

    suspend fun discardStage(operationId: UUID) = withContext(NonCancellable + Dispatchers.IO) {
        checkRoots()
        // Only an explicit operation's private temporary entry; there is no published-original delete API.
        synchronized(Companion) {
            if ("${root.path}/$operationId" in activeStages) throw FileWorkBusy()
            val bundle = File(staging, "$operationId.bundle")
            if (exists(bundle)) {
                requireDirectory(bundle)
                removeIfPresent(File(bundle, "original.blob"))
                Os.remove(bundle.path)
            }
            removeIfPresent(File(staging, "$operationId.part"))
        }
        syncDirectory(staging)
    }

    suspend fun writeJournal(operationId: UUID, payload: ByteArray) = withContext(NonCancellable + Dispatchers.IO) {
        require(payload.size <= MAX_JOURNAL_BYTES)
        val frozen = payload.copyOf()
        checkRoots()
        synchronized(Companion) {
            val destination = File(journals, "$operationId.record")
            val replacing = exists(destination)
            // Includes abandoned replacement temporaries. Recovery must inspect them, not evict originals.
            Files.newDirectoryStream(journals.toPath()).use { entries ->
                var count = 0
                for (ignored in entries) if (++count >= if (replacing) 65 else 64) throw FileWorkBusy()
            }
            try { check(OsConstants.S_ISREG(Os.lstat(destination.path).st_mode)) } catch (error: ErrnoException) {
                if (error.errno != OsConstants.ENOENT) throw error
            }
            val temporary = File(journals, "${UUID.randomUUID()}.tmp")
            val fd = Os.open(temporary.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or
                OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 384)
            try {
                FileOutputStream(fd).use { output -> output.write(frozen); Os.fsync(fd) }
            } finally {
                Os.close(fd)
            }
            Os.rename(temporary.path, destination.path)
            syncDirectory(journals)
        }
    }

    suspend fun readJournal(operationId: UUID): ByteArray? = withContext(Dispatchers.IO) {
        checkRoots()
        val fd = try {
            Os.open(File(journals, "$operationId.record").path,
                OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return@withContext null else throw error
        }
        try {
            FileInputStream(fd).use { input ->
                val stat = Os.fstat(fd)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_size in 0..MAX_JOURNAL_BYTES)
                val bytes = ByteArray(MAX_JOURNAL_BYTES + 1)
                var total = 0
                while (total < bytes.size) {
                    val count = input.read(bytes, total, bytes.size - total)
                    if (count < 0) break
                    total += count
                }
                if (total > MAX_JOURNAL_BYTES) throw FileLimitExceeded()
                bytes.copyOf(total)
            }
        } finally {
            Os.close(fd)
        }
    }

    private fun checkRoots() {
        requireDirectory(root); requireDirectory(staging); requireDirectory(objects); requireDirectory(journals)
    }

    private fun exists(file: File): Boolean = try { Os.lstat(file.path); true } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) false else throw error
    }

    private fun removeIfPresent(file: File) {
        try { Os.remove(file.path) } catch (error: ErrnoException) {
            if (error.errno != OsConstants.ENOENT) throw error
        }
    }

    private fun headroom(remainingBytes: Long) {
        val space = StatFs(root.path)
        val reserve = maxOf(128L * 1024 * 1024, space.totalBytes / 50)
        if (space.availableBytes < reserve + remainingBytes) throw FileHeadroomUnavailable()
    }

    private fun reserve(operationKey: String, remainingBytes: Long) = synchronized(Companion) {
        val otherReservations = reservations.filterKeys { it != operationKey }.values.sum()
        headroom(remainingBytes + otherReservations)
        reservations[operationKey] = remainingBytes
    }

    private fun verify(file: File, expected: ContentIdentity, synchronize: Boolean) {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
        try {
            FileInputStream(fd).use { input ->
                val stat = Os.fstat(fd)
                if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != expected.bytes) throw FileIdentityMismatch()
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > expected.bytes) throw FileIdentityMismatch()
                    digest.update(buffer, 0, count)
                }
                if (total != expected.bytes || hex(digest.digest()) != expected.sha256) throw FileIdentityMismatch()
                if (synchronize) Os.fsync(fd)
            }
        } finally {
            Os.close(fd)
        }
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
}
