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
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Level 3 of the start-up ladder (RECOVERY-PATTERNS §3, "last known good"; IMPLEMENTATION-BASELINE-56). After each verified
 * start the database generation in use is recorded as known good. After four consecutive failed starts, when a newer
 * generation has replaced that one since, the known-good generation is restored through the store's own explicit recovery,
 * which copies it into a new generation and keeps the newer one: nothing is deleted.
 *
 * Run before any store is opened in the process: [rollBack] is called from the first activity of a failed-start run.
 */
object KnownGoodGeneration {
    /** Current Room schema generation version for recovery verification across modules. */
    const val CURRENT_SCHEMA_VERSION: Int = DatabaseGenerations.VERSION

    /** What a rollback did. */
    sealed interface RollBack {
        /** The known-good generation [from] is now live again, as the new generation [to]; [replaced] is kept. */
        data class Restored(val from: UUID, val replaced: UUID?, val to: UUID) : RollBack
        /** The independent daily file copy is live as [to]; its damaged predecessor [replaced] and backup are kept. */
        data class CopyRestored(val replaced: UUID?, val to: UUID) : RollBack
        /** Nothing to roll back to: no known-good generation recorded, or it is still the one in use. */
        data object NothingOlder : RollBack
        /** The recorded generation is gone or cannot be read, so nothing was changed. */
        data object NotReadable : RollBack
        /** The rollback stopped part way; the store's own recovery keeps what it had, and nothing was deleted. */
        data class Failed(val reason: String) : RollBack
    }

    /** What releasing the rollback copy did (IMPLEMENTATION-BASELINE-85). */
    sealed interface Release {
        /** The previous generation [generation] is gone; the one in use is untouched. */
        data class Released(val generation: UUID) : Release
        /** Unlisted as previous, its retirement not finished yet; the next retirement finishes it. */
        data class Pending(val generation: UUID) : Release
        /** There is no previous generation. */
        data object NothingToRelease : Release
        /** The generation in use is not the one recorded as known good: nothing was changed. */
        data object NotKnownGood : Release
        /** Something was unsure or failed; the protocol keeps what it had. */
        data class Failed(val reason: String) : Release
    }

    private const val STORE_NAME = "goldenage-retro.db"
    private const val MARKER = "known-good-generation"
    private val copyLock = Mutex()

    /** The generation the store has in use, or null when an ordinary read fails. */
    fun active(context: Context, name: String = STORE_NAME): UUID? = try {
        DatabaseGenerations.readManifest(File(DatabaseGenerations.directory(context, name), "active.record")).active
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /**
     * After a verified start, refresh the independent daily database copy (750), then publish the active identity
     * through the store's existing synced-rename protocol (263). Only the copy taken from the live database, and the
     * marker, run under store admission; checking a closed copy does not hold the store (INV-910). The marker is
     * written only for the generation the copy was taken from, still in use.
     * The old marker remains authoritative until rename succeeds; no delete-before-replace fallback is permitted.
     * A failed acknowledgment returns false even if publication may have happened. It never claims a rollback.
     */
    suspend fun record(context: Context, markerDirectory: File, name: String = STORE_NAME): Boolean =
        copyLock.withLock {
            try {
                val store = DurableStore.open(context, name)
                val good = active(context, name) ?: return@withLock false
                if (!KnownGoodCopy.current(context, name, markerDirectory)) {
                    val staged = store.knownGoodCapture {
                        if (active(context, name) != good) null else KnownGoodCopy.stage(context, name, markerDirectory)
                    } ?: return@withLock false
                    if (!KnownGoodCopy.publish(context, name, markerDirectory, staged)) return@withLock false
                }
                store.knownGoodCapture {
                    active(context, name) == good && recordMarker(context, markerDirectory, name)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    private fun recordMarker(context: Context, markerDirectory: File, name: String): Boolean = try {
        val good = active(context, name)
        if (good == null) false else {
            DatabaseGenerations.makeDirectory(markerDirectory)
            val marker = File(markerDirectory, MARKER)
            if (DatabaseGenerations.exists(marker)) DatabaseGenerations.regular(marker)
            val temporary = File(markerDirectory, "$MARKER.tmp")
            // One owned staging slot is reused after interruption. Inspect before truncating: never follow a link,
            // touch another linked copy, block on a special file, or overwrite the authoritative marker in place.
            val fd = Os.open(temporary.path, OsConstants.O_CREAT or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW or
                OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC, 384)
            try {
                val stat = Os.fstat(fd)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L)
                Os.ftruncate(fd, 0)
                FileOutputStream(fd).use { output ->
                    output.write(good.toString().toByteArray(Charsets.US_ASCII))
                    Os.fsync(fd)
                }
            } finally {
                Os.close(fd)
            }
            check(readMarker(temporary) == good)
            Os.rename(temporary.path, marker.path)
            DatabaseGenerations.syncDirectory(markerDirectory)
            readMarker(marker) == good
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    /** The generation last recorded as known good; missing, malformed or unreadable markers return null. */
    @Synchronized
    fun recorded(markerDirectory: File): UUID? = try {
        readMarker(File(markerDirectory, MARKER))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /** Read only the bounded, canonical identity, never a pending write or a linked/special file. */
    private fun readMarker(marker: File): UUID {
        DatabaseGenerations.regular(marker)
        val fd = Os.open(marker.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        try {
            check(OsConstants.S_ISREG(Os.fstat(fd).st_mode))
            return FileInputStream(fd).use { input ->
                val bytes = ByteArray(65)
                var size = 0
                while (size < bytes.size) {
                    val count = input.read(bytes, size, bytes.size - size)
                    if (count < 0) break
                    size += count
                }
                check(size < bytes.size)
                val value = String(bytes, 0, size, Charsets.US_ASCII).trim()
                UUID.fromString(value).also { check(it.toString() == value) }
            }
        } finally {
            Os.close(fd)
        }
    }

    /**
     * Releases the rollback copy once the generation in use is the recorded known-good one (Doug approved it for the Odin,
     * 2026-09-29). Run with the store closed. Never touches the generation in use.
     */
    fun releasePrevious(context: Context, markerDirectory: File, name: String = STORE_NAME): Release = try {
        DatabaseGenerations.releasePrevious(context, name, recorded(markerDirectory))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Release.Failed(error.javaClass.simpleName)
    }

    /**
     * Counts one more verified start of the generation recorded as known good, after [record] succeeded (INV-612). A
     * different generation starts again at one. A lost count only delays the release; it never fails a start.
     */
    fun countGoodStart(markerDirectory: File) {
        try {
            val good = recorded(markerDirectory) ?: return
            GoodStarts.write(markerDirectory, GoodStarts.next(GoodStarts.read(markerDirectory), good))
        } catch (_: Exception) {
        }
    }

    /**
     * At start-up, before the store is opened (Doug, 2026-10-25: "After 3 good starts"; INV-612): releases the rollback
     * copy an update kept once the generation in use is the recorded known-good one, has had [GoodStarts.DUE] verified
     * starts, and needs no upgrade, so no concurrent opening rewrites the manifest. Null when not due; otherwise what
     * [releasePrevious] did. Never throws.
     */
    fun releaseWhenDue(context: Context, markerDirectory: File, name: String = STORE_NAME): Release? = try {
        val good = recorded(markerDirectory)
        when {
            good == null || !GoodStarts.due(GoodStarts.read(markerDirectory), good) -> null
            active(context, name) != good -> null
            DatabaseGenerations.version(DatabaseGenerations.activeFile(context, name)) != DatabaseGenerations.VERSION -> null
            else -> releasePrevious(context, markerDirectory, name)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Release.Failed(error.javaClass.simpleName)
    }

    /** Restore a retained generation first, or the independent copy if the active file is unreadable. Never deletes. */
    suspend fun rollBack(context: Context, markerDirectory: File, name: String = STORE_NAME): RollBack = copyLock.withLock { try {
        currentCoroutineContext().ensureActive()
        val good = recorded(markerDirectory)
        val active = active(context, name)
        when {
            good == null -> RollBack.NothingOlder
            else -> {
                currentCoroutineContext().ensureActive()
                val candidate = if (good == active) null else DatabaseRecovery.inspect(context, name).candidates
                    .firstOrNull { it.physicalGeneration == good && it.readability == RecoveryReadability.Readable }
                if (candidate != null) {
                    val to = UUID.randomUUID()
                    currentCoroutineContext().ensureActive()
                    DatabaseRecovery.apply(context, name, candidate, to)
                    RollBack.Restored(good, active, to)
                } else if (activeUnreadable(context, name)) {
                    val to = UUID.randomUUID()
                    DatabaseRecovery.applyKnownGood(context, name, markerDirectory, to)
                    RollBack.CopyRestored(active, to)
                } else if (good == active) RollBack.NothingOlder
                else RollBack.NotReadable
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        RollBack.Failed(error.javaClass.simpleName)
    } }

    /** Called only with all stores closed, just like generation rollback; never overwrites a healthy/newer-schema file. */
    private fun activeUnreadable(context: Context, name: String): Boolean = try {
        DatabaseGenerations.validateSqlite(DatabaseGenerations.activeFile(context, name))
        false
    } catch (_: Exception) {
        true
    }
}

/**
 * The verified starts of the known-good generation, kept beside its marker as "<generation> <count>" (INV-612). A
 * missing or malformed record reads as none, so a damaged count only delays a release, never causes one.
 */
internal object GoodStarts {
    /** Verified starts of the generation in use before the rollback copy an update kept is released. */
    const val DUE = 3
    private const val FILE = "known-good-starts"

    data class Count(val generation: UUID, val starts: Int)

    fun next(previous: Count?, good: UUID): Count =
        if (previous?.generation == good) Count(good, minOf(previous.starts + 1, DUE)) else Count(good, 1)

    fun due(count: Count?, good: UUID): Boolean = count != null && count.generation == good && count.starts >= DUE

    fun read(directory: File): Count? = try {
        val parts = File(directory, FILE).readText(Charsets.US_ASCII).trim().split(' ')
        val generation = UUID.fromString(parts[0]).also { check(it.toString() == parts[0]) }
        Count(generation, parts[1].toInt().also { check(parts.size == 2 && it in 1..DUE) })
    } catch (_: Exception) {
        null
    }

    /** Written beside and renamed over the record, synced first, so a reader sees the old count or the new one. */
    fun write(directory: File, count: Count) {
        val temporary = File(directory, "$FILE.tmp")
        FileOutputStream(temporary).use { output ->
            output.write("${count.generation} ${count.starts}".toByteArray(Charsets.US_ASCII))
            output.fd.sync()
        }
        check(temporary.renameTo(File(directory, FILE))) { "Good-start count not published" }
        try {
            java.nio.channels.FileChannel.open(directory.toPath(), java.nio.file.StandardOpenOption.READ).use {
                it.force(true)
            }
        } catch (_: java.io.IOException) {
            // Best-effort directory sync on filesystems/hosts that disallow directory channels.
        } catch (_: UnsupportedOperationException) {
            // Best-effort directory sync on virtual filesystems.
        }
    }
}
