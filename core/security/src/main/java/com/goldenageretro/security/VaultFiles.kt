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
import android.os.Looper
import android.os.Process
import android.os.UserManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.DirectoryIteratorException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock

/**
 * Bounded immutable encrypted files under app-private noBackupFilesDir.
 * The journal owns admission, key/scope authentication, capacity and lifecycle decisions.
 * No plaintext, caller paths, overwrite, recursive scan or automatic orphan deletion.
 * One process lane refuses contention; admitted synchronous I/O belongs off the main thread.
 * Every Os.open descriptor is explicitly closed; Android stream wrappers do not adopt its ownership.
 */
internal class VaultFiles private constructor(
    private val roots: List<DirectoryIdentity>,
    private val records: File,
    private val users: UserManager?,
    private val selectedJournal: VaultDirectoryIdentity? = null,
) {
    /** Bootstrap identity and exact database path; never an export or caller-selected path. */
    class JournalLocation(val file: File, val vault: UUID, val fresh: Boolean) {
        override fun toString(): String = "VaultJournalLocation"
    }

    /** Refuses orphaned records/database or a lost anchored journal instead of reinitializing it. */
    fun prepareJournal(allowCreate: Boolean = true): VaultFileResult<JournalLocation> = guarded(true) {
        requireUnlocked()
        checkRoots()
        val vault = checkNotNull(records.parentFile) { "Vault records directory has no parent" }
        validateJournalNames(vault)
        val anchor = File(vault, "journal.anchor")
        val database = File(vault, "journal.db")
        val fresh = !exists(anchor)
        val id = if (fresh) {
            if (!allowCreate) throw FileProblem(VaultFileFailure.BudgetExceeded)
            if (databaseFiles(vault).any(::exists) || Files.newDirectoryStream(records.toPath()).use { it.iterator().hasNext() }) {
                throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            }
            val created = UUID.randomUUID()
            val bytes = ByteBuffer.allocate(21).putInt(0x47525649).put(1)
                .putLong(created.mostSignificantBits).putLong(created.leastSignificantBits).array()
            val fd = Os.open(anchor.path, WRITE_FLAGS, PRIVATE_WRITE)
            try { FileOutputStream(fd).use { it.write(bytes); Os.fchmod(fd, PRIVATE_READ); Os.fsync(fd) } } finally { Os.close(fd) }
            syncDirectory(vault)
            created
        } else readAnchor(anchor)
        if (!fresh && !exists(database)) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
        validateDatabaseFiles(vault)
        VaultFileResult.Success(JournalLocation(database, id, fresh))
    }

    /** Revalidates ownership/anchor before each journal operation; sync only on durable boundaries. */
    fun checkJournal(expectedVault: UUID, synchronize: Boolean = false): VaultFileResult<Unit> = guarded(synchronize) {
        requireUnlocked()
        checkRoots()
        val vault = checkNotNull(records.parentFile) { "Vault records directory has no parent" }
        validateJournalNames(vault)
        validateDatabaseFiles(vault)
        if (!exists(File(vault, "journal.db")) || readAnchor(File(vault, "journal.anchor")) != expectedVault) {
            throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
        }
        selectedJournal?.let { expected ->
            val actual = Os.lstat(File(vault, "journal.db").path)
            if (actual.st_dev != expected.device || actual.st_ino != expected.inode) {
                throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            }
        }
        if (synchronize) syncDirectory(vault)
        VaultFileResult.Success(Unit)
    }

    /** New admissions need headroom; this never deletes data to meet a size target. */
    fun hasJournalHeadroom(): VaultFileResult<Boolean> = guarded(false) {
        requireUnlocked()
        checkRoots()
        val vault = checkNotNull(records.parentFile) { "Vault records directory has no parent" }
        validateDatabaseFiles(vault)
        var bytes = 0L
        for (file in databaseFiles(vault)) {
            val size = statOrNull(file)?.st_size ?: 0L
            if (size > 32L * 1024 * 1024 - bytes) return@guarded VaultFileResult.Success(false)
            bytes += size
        }
        VaultFileResult.Success(android.os.StatFs(vault.path).availableBytes >= 64L * 1024 * 1024)
    }

    private fun readAnchor(file: File): UUID {
        val fd = Os.open(file.path, READ_FLAGS, 0)
        return try { FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            requireRegular(stat, allowWritable = false)
            if (stat.st_size != 21L) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            val bytes = ByteArray(21)
            var offset = 0
            while (offset < bytes.size) {
                val count = input.read(bytes, offset, bytes.size - offset)
                if (count <= 0) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
                offset += count
            }
            val buffer = ByteBuffer.wrap(bytes)
            if (buffer.int != 0x47525649 || buffer.get().toInt() != 1 || input.read() != -1) {
                throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            }
            UUID(buffer.long, buffer.long)
        } } finally { Os.close(fd) }
    }

    private fun databaseFiles(root: File): List<File> = listOf(
        "journal.db", "journal.db-wal", "journal.db-shm", "journal.db-journal", "journal.db.lck",
    )
        .map { File(root, it) }

    private fun validateDatabaseFiles(root: File) {
        databaseFiles(root).forEach { file ->
            val stat = statOrNull(file) ?: return@forEach
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_uid != Process.myUid() || stat.st_nlink != 1L ||
                stat.st_size < 0 || stat.st_mode and 63 != 0) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
        }
    }

    private fun validateJournalNames(root: File) {
        val allowed = setOf("records", "journal.anchor", "journal.db", "journal.db-wal", "journal.db-shm",
            "journal.db-journal", "journal.db.lck")
        Files.newDirectoryStream(root.toPath()).use { entries ->
            for (entry in entries) if (entry.fileName.toString() !in allowed) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
        }
    }

    /** Reads a structurally valid envelope, not authenticated plaintext or a usable credential. */
    fun read(id: UUID): VaultFileResult<ByteArray> = guarded(false) {
        requireUnlocked()
        checkRoots()
        val final = finalFile(id)
        if (!exists(final)) return@guarded failure(VaultFileFailure.Missing)
        VaultFileResult.Success(loadBundle(final, allowWritable = false, synchronize = false))
    }

    /** Journal-only recovery inspection: prefer final, otherwise return complete pending bytes. */
    fun readForReconciliation(id: UUID): VaultFileResult<ByteArray> = guarded(false) {
        requireUnlocked()
        checkRoots()
        val final = finalFile(id)
        val pending = pendingFile(id)
        when {
            exists(final) -> VaultFileResult.Success(loadBundle(final, allowWritable = false, synchronize = false))
            exists(pending) -> VaultFileResult.Success(loadBundle(pending, allowWritable = true, synchronize = false))
            else -> failure(VaultFileFailure.Missing)
        }
    }

    /**
     * Publishes only exact caller-owned ciphertext. Callers must not mutate it during the
     * call and must authenticate it before journal activation. Success includes file and
     * parent-directory sync; partial/conflicting material is preserved for journal recovery.
     */
    fun publish(id: UUID, envelope: ByteArray): VaultFileResult<Unit> {
        if (SecretEnvelope.decode(envelope) == null) return failure(VaultFileFailure.InvalidInput)
        return guarded(true) {
            requireUnlocked()
            checkRoots()
            val final = finalFile(id)
            val pending = pendingFile(id)
            if (exists(final)) {
                verify(final, envelope, allowWritable = false)
                if (exists(pending)) {
                    if (inspectBundle(pending, allowEmpty = true)) verify(pending, envelope, allowWritable = true)
                    removePending(pending)
                } else syncDirectory(records)
                return@guarded VaultFileResult.Success(Unit)
            }
            if (exists(pending)) verify(pending, envelope, allowWritable = true)
            else writePending(pending, envelope)
            checkRoots()
            // The single process writer owns this namespace. Never replace a known name;
            // a nonempty record also cannot be replaced by the kernel's directory rename.
            if (exists(final)) verify(final, envelope, allowWritable = false)
            else {
                try { Os.rename(pending.path, final.path) } catch (error: ErrnoException) {
                    if (error.errno != OsConstants.EEXIST && error.errno != OsConstants.ENOTEMPTY) throw error
                    verify(final, envelope, allowWritable = false)
                }
            }
            VaultFileProbe.reached(VaultFileStep.Renamed)
            checkRoots()
            verify(final, envelope, allowWritable = false)
            syncDirectory(records)
            VaultFileProbe.reached(VaultFileStep.PublicationSynced)
            if (exists(pending)) {
                verify(pending, envelope, allowWritable = false)
                removePending(pending)
            }
            VaultFileResult.Success(Unit)
        }
    }

    /** Reclamation must not infer completed deletion from a journal flag alone. */
    fun requireReservationAbsent(id: UUID): VaultFileResult<Unit> = guarded(false) {
        requireUnlocked()
        checkRoots()
        if (exists(finalFile(id)) || exists(pendingFile(id))) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
        VaultFileResult.Success(Unit)
    }

    private fun writePending(bundle: File, bytes: ByteArray) {
        Os.mkdir(bundle.path, PRIVATE_DIRECTORY)
        val fd = Os.open(File(bundle, PAYLOAD).path, WRITE_FLAGS, PRIVATE_WRITE)
        try { FileOutputStream(fd).use { output ->
            VaultFileProbe.reached(VaultFileStep.PendingCreated)
            val half = bytes.size / 2
            output.write(bytes, 0, half)
            VaultFileProbe.reached(VaultFileStep.PartialWritten)
            output.write(bytes, half, bytes.size - half)
            Os.fchmod(fd, PRIVATE_READ)
            Os.fsync(fd)
        } } finally { Os.close(fd) }
        syncDirectory(bundle)
        VaultFileProbe.reached(VaultFileStep.FileSynced)
    }

    /**
     * Only after durable inactive-generation abandonment fencing and verified key deletion. Validates
     * both exact bundles before deletion; incomplete payloads are expected after interruption.
     * No recursive traversal or journal authorization is inferred from a file name.
     */
    fun removeRevokedReservation(id: UUID): VaultFileResult<Unit> = guarded(true) {
        requireUnlocked()
        checkRoots()
        val bundles = listOf(finalFile(id), pendingFile(id))
        for (bundle in bundles) if (exists(bundle) && inspectBundle(bundle, allowEmpty = true)) {
            val fd = Os.open(File(bundle, PAYLOAD).path, READ_FLAGS, 0)
            try {
                val stat = Os.fstat(fd)
                requireRegular(stat, allowWritable = true)
                if (stat.st_size !in 0..SecretEnvelope.MAX_ENVELOPE.toLong()) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            } finally { Os.close(fd) }
        }
        for (bundle in bundles) if (exists(bundle)) {
            checkRoots()
            if (inspectBundle(bundle, allowEmpty = true)) {
                Os.remove(File(bundle, PAYLOAD).path)
                syncDirectory(bundle)
                VaultFileProbe.reached(VaultFileStep.RevokedPayloadRemoved)
            }
            Os.remove(bundle.path)
            syncDirectory(records)
            VaultFileProbe.reached(VaultFileStep.RevokedBundleRemoved)
        }
        checkRoots()
        syncDirectory(records)
        VaultFileProbe.reached(VaultFileStep.RevokedCleanupSynced)
        VaultFileResult.Success(Unit)
    }

    private fun removePending(bundle: File) {
        checkRoots()
        if (inspectBundle(bundle, allowEmpty = true)) {
            Os.remove(File(bundle, PAYLOAD).path)
            VaultFileProbe.reached(VaultFileStep.PendingFileRemoved)
        }
        checkRoots()
        Os.remove(bundle.path)
        VaultFileProbe.reached(VaultFileStep.PendingRemoved)
        checkRoots()
        syncDirectory(records)
        VaultFileProbe.reached(VaultFileStep.CleanupSynced)
    }

    private fun verify(bundle: File, expected: ByteArray, allowWritable: Boolean) {
        loadBundle(bundle, allowWritable, synchronize = true, expected = expected)
    }

    /** No recursive enumeration; stop at the first unexpected entry, before reading it. */
    private fun inspectBundle(bundle: File, allowEmpty: Boolean): Boolean {
        requireDirectory(bundle)
        var hasPayload = false
        Files.newDirectoryStream(bundle.toPath()).use { entries ->
            for (entry in entries) {
                if (hasPayload || entry.fileName.toString() != PAYLOAD) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
                hasPayload = true
            }
        }
        if (!hasPayload && !allowEmpty) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
        return hasPayload
    }

    private fun loadBundle(
        bundle: File, allowWritable: Boolean, synchronize: Boolean, expected: ByteArray? = null,
    ): ByteArray {
        inspectBundle(bundle, allowEmpty = false)
        val fd = Os.open(File(bundle, PAYLOAD).path, READ_FLAGS, 0)
        val bytes = try { FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            requireRegular(stat, allowWritable)
            if (stat.st_size !in MIN_ENVELOPE.toLong()..SecretEnvelope.MAX_ENVELOPE.toLong()) {
                throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            }
            val content = ByteArray(stat.st_size.toInt())
            var offset = 0
            while (offset < content.size) {
                val count = input.read(content, offset, content.size - offset)
                if (count <= 0) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
                offset += count
            }
            if (input.read() != -1 || SecretEnvelope.decode(content) == null) {
                throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            }
            // Compare before mutating even a pending file's permissions.
            if (expected != null && !MessageDigest.isEqual(content, expected)) throw FileProblem(VaultFileFailure.Conflict)
            if (synchronize) {
                if (allowWritable) Os.fchmod(fd, PRIVATE_READ)
                Os.fsync(fd)
            }
            content
        } } finally { Os.close(fd) }
        if (synchronize) syncDirectory(bundle)
        return bytes
    }

    private fun requireRegular(stat: StructStat, allowWritable: Boolean) {
        val mode = stat.st_mode and PERMISSIONS
        val validMode = mode == PRIVATE_READ || (allowWritable && mode == PRIVATE_WRITE)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_uid != Process.myUid() || !validMode || stat.st_nlink != 1L) {
            throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
        }
    }

    private fun requireUnlocked() {
        if (users?.isUserUnlocked != true) throw FileProblem(VaultFileFailure.TemporarilyUnavailable)
    }

    /** Each root keeps its exact acquisition role; only the Android-managed base uses the wider policy. */
    private fun checkRoots() {
        roots.forEach { identity ->
            if (!identity.matches(requireDirectory(identity.file, identity.role))) {
                throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            }
        }
    }

    private fun finalFile(id: UUID) = File(records, "$id.record")
    private fun pendingFile(id: UUID) = File(records, "$id.pending")
    override fun toString(): String = "VaultFiles"

    /**
     * Vault-owned roots pin device/inode and keep the existing strict policy, including read-only 0500.
     * The wider Android-managed base additionally pins its exact original mode, owner and group.
     */
    private class DirectoryIdentity(val file: File, val role: VaultDirectoryRole, private val stat: StructStat) {
        fun matches(current: StructStat): Boolean = current.st_dev == stat.st_dev && current.st_ino == stat.st_ino &&
            (role != VaultDirectoryRole.AndroidManagedBase || current.st_mode == stat.st_mode &&
                current.st_uid == stat.st_uid && current.st_gid == stat.st_gid)
    }

    private class FileProblem(val reason: VaultFileFailure) : RuntimeException()

    companion object {
        private const val PAYLOAD = "envelope.bin"
        private const val PRIVATE_WRITE = 384 // 0600
        private const val PRIVATE_READ = 256 // 0400
        private const val PRIVATE_DIRECTORY = 448 // 0700
        private const val PERMISSIONS = 511 // 0777
        private const val MIN_ENVELOPE = 38
        private val READ_FLAGS = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
            OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC
        private val WRITE_FLAGS = OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or
            OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC
        private val lane = ReentrantLock()

        /**
         * Requires credential-encrypted context and fixed private directories.
         * Existing-only recovery must not create missing components or synchronize directories (INV-113).
         * This option controls namespace acquisition, not later operations on the returned owner.
         */
        fun open(context: Context, allowCreate: Boolean = true): VaultFileResult<VaultFiles> = guarded(allowCreate) {
            if (context.isDeviceProtectedStorage) return@guarded failure(VaultFileFailure.InvalidInput)
            val users = context.getSystemService(UserManager::class.java)
            if (users?.isUserUnlocked != true) return@guarded failure(VaultFileFailure.TemporarilyUnavailable)
            val base = androidBase(context)
            val parent = openDirectory(base.file, "credential-vault", allowCreate)
            val vault = openDirectory(parent, "v1", allowCreate)
            val records = openDirectory(vault, "records", allowCreate)
            if (!base.matches(requireDirectory(base.file, base.role))) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            val identities = listOf(base) + listOf(parent, vault, records).map {
                DirectoryIdentity(it, VaultDirectoryRole.VaultOwned, requireDirectory(it))
            }
            VaultFileResult.Success(VaultFiles(identities, records, users))
        }

        /** Presence fences legacy owners even when the generation layout is incomplete or unsafe. */
        fun hasGenerationLayout(context: Context): VaultFileResult<Boolean> = guarded(false) {
            val parent = File(androidBase(context).file, "credential-vault")
            if (statOrNull(parent) == null) return@guarded VaultFileResult.Success(false)
            requireDirectory(parent)
            VaultFileResult.Success(statOrNull(File(parent, "v2")) != null)
        }

        /**
         * Creates only the v2 container, and only from Fresh. Idempotent, so an interrupted
         * genesis retries; never creates a root, anchor, journal or v1. Retained v1 material
         * refuses with Conflict rather than being adopted: losing v2 is indistinguishable from
         * a pre-v2 installation, so a new-layout start may never open v1 implicitly.
         */
        fun createGenesisContainer(context: Context): VaultFileResult<Unit> = guarded(true) {
            if (context.isDeviceProtectedStorage) return@guarded failure(VaultFileFailure.InvalidInput)
            val users = context.getSystemService(UserManager::class.java)
            if (users?.isUserUnlocked != true) return@guarded failure(VaultFileFailure.TemporarilyUnavailable)
            val parent = openDirectory(androidBase(context).file, "credential-vault", allowCreate = true)
            if (exists(File(parent, "v1"))) return@guarded failure(VaultFileFailure.Conflict)
            openDirectory(parent, "v2", allowCreate = true)
            VaultFileResult.Success(Unit)
        }

        /**
         * Explicit legacy recovery only: creates the v2 container beside a retained v1 root, which
         * stays exactly where it is as a preserved source of the intent that follows. Never creates
         * the parent or v1, never runs from startup, and an empty container beside v1 is not a
         * selection, so an interrupted recovery still opens as RecoveryRequired.
         */
        fun createRecoveryContainer(context: Context): VaultFileResult<Unit> = guarded(true) {
            if (context.isDeviceProtectedStorage) return@guarded failure(VaultFileFailure.InvalidInput)
            val users = context.getSystemService(UserManager::class.java)
            if (users?.isUserUnlocked != true) return@guarded failure(VaultFileFailure.TemporarilyUnavailable)
            val parent = openDirectory(androidBase(context).file, "credential-vault", allowCreate = false)
            if (!exists(File(parent, "v1"))) return@guarded failure(VaultFileFailure.Conflict)
            openDirectory(parent, "v2", allowCreate = true)
            VaultFileResult.Success(Unit)
        }

        /** Existing selected root only: no mkdir, anchor creation, database creation or legacy fallback. */
        fun openSelected(context: Context, snapshot: VaultStartupSnapshot): VaultFileResult<VaultFiles> = guarded(false) {
            if (context.isDeviceProtectedStorage) return@guarded failure(VaultFileFailure.InvalidInput)
            val users = context.getSystemService(UserManager::class.java)
            if (users?.isUserUnlocked != true) return@guarded failure(VaultFileFailure.TemporarilyUnavailable)
            val selected = VaultStartupSelection.inspect(snapshot)
            if (selected?.kind != VaultStartupSelection.Kind.Selected) return@guarded failure(VaultFileFailure.CorruptOrUnsafe)
            val root = checkNotNull(selected.root)
            val observed = snapshot.roots.single { it.identity == root }
            val base = context.noBackupFilesDir
            val parent = File(base, "credential-vault")
            val container = File(parent, "v2")
            val vault = File(container, checkNotNull(root.root).toString())
            val records = File(vault, "records")
            val expected = listOf(snapshot.base, snapshot.parent, snapshot.container, observed.directory)
            val identities = listOf(base, parent, container, vault, records).mapIndexed { index, path ->
                // Only the exact Context.noBackupFilesDir at index zero is Android-managed.
                val role = if (index == 0) VaultDirectoryRole.AndroidManagedBase else VaultDirectoryRole.VaultOwned
                val stat = requireDirectory(path, role)
                if (index < expected.size && expected[index] != VaultDirectoryIdentity(stat.st_dev, stat.st_ino)) {
                    throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
                }
                DirectoryIdentity(path, role, stat)
            }
            val db = Os.lstat(File(vault, "journal.db").path)
            val files = VaultFiles(identities, records, users, VaultDirectoryIdentity(db.st_dev, db.st_ino))
            files.validateDatabaseFiles(vault)
            if (files.readAnchor(File(vault, "journal.anchor")) != root.vault) {
                throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            }
            VaultFileResult.Success(files)
        }

        private fun openDirectory(parent: File, name: String, allowCreate: Boolean): File {
            val child = File(parent, name)
            if (allowCreate) {
                try { Os.mkdir(child.path, PRIVATE_DIRECTORY) } catch (error: ErrnoException) {
                    if (error.errno != OsConstants.EEXIST) throw error
                }
            }
            requireDirectory(child)
            if (allowCreate) syncDirectory(parent)
            return child
        }

        /** The exact Context.noBackupFilesDir, read-only: never created, chmodded, reset or adopted here. */
        private fun androidBase(context: Context): DirectoryIdentity {
            val base = context.noBackupFilesDir
            return DirectoryIdentity(base, VaultDirectoryRole.AndroidManagedBase,
                requireDirectory(base, VaultDirectoryRole.AndroidManagedBase))
        }

        /** Vault-owned children keep the unchanged strict rule; no caller path can select the base role. */
        private fun requireDirectory(file: File, role: VaultDirectoryRole = VaultDirectoryRole.VaultOwned): StructStat {
            val stat = Os.lstat(file.path)
            val valid = if (role == VaultDirectoryRole.AndroidManagedBase) VaultDirectoryPolicy.accepts(role, stat)
                else OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_mode and 63 == 0
            if (!valid) throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
            return stat
        }

        private fun syncDirectory(file: File) {
            val fd = Os.open(file.path, READ_FLAGS, 0)
            try {
                if (!OsConstants.S_ISDIR(Os.fstat(fd).st_mode)) {
                    throw FileProblem(VaultFileFailure.CorruptOrUnsafe)
                }
                Os.fsync(fd)
            } finally { Os.close(fd) }
        }

        private fun exists(file: File): Boolean = statOrNull(file) != null

        private fun statOrNull(file: File): StructStat? = try { Os.lstat(file.path) } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) null else throw error
        }

        private fun failure(reason: VaultFileFailure) = VaultFileResult.Failure(reason)

        private fun <T> guarded(writing: Boolean, action: () -> VaultFileResult<T>): VaultFileResult<T> {
            if (Looper.myLooper() == Looper.getMainLooper()) return failure(VaultFileFailure.InvalidInput)
            if (!lane.tryLock()) return failure(VaultFileFailure.Busy)
            return try {
                action()
            } catch (error: FileProblem) {
                VaultFileProbe.failed(error)
                failure(error.reason)
            } catch (error: ErrnoException) {
                VaultFileProbe.failed(error)
                val reason = when (error.errno) {
                    OsConstants.ENOENT -> if (writing) VaultFileFailure.OutcomeUnknown else VaultFileFailure.Missing
                    OsConstants.ELOOP, OsConstants.ENOTDIR -> VaultFileFailure.CorruptOrUnsafe
                    OsConstants.EEXIST -> VaultFileFailure.Conflict
                    else -> if (writing) VaultFileFailure.OutcomeUnknown else VaultFileFailure.TemporarilyUnavailable
                }
                failure(reason)
            } catch (error: DirectoryIteratorException) {
                // DirectoryStream wraps traversal I/O errors in this unchecked exception.
                VaultFileProbe.failed(error)
                failure(if (writing) VaultFileFailure.OutcomeUnknown else VaultFileFailure.TemporarilyUnavailable)
            } catch (error: IOException) {
                VaultFileProbe.failed(error)
                failure(if (writing) VaultFileFailure.OutcomeUnknown else VaultFileFailure.TemporarilyUnavailable)
            } catch (_: SecurityException) {
                failure(if (writing) VaultFileFailure.OutcomeUnknown else VaultFileFailure.TemporarilyUnavailable)
            } finally {
                lane.unlock()
            }
        }
    }
}
