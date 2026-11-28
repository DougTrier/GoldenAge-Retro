/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.goldenageretro.launcher.backup.BackupFileWrites
import com.goldenageretro.persistence.KeptAtomicFile
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ

internal data class ManualFollowStored(val saved: Boolean?, val draft: Boolean?, val unreadable: Boolean)
internal data class ManualFollowAttempt(val kept: Boolean, val retained: Boolean, val retired: Boolean)

/** One saved flag and one inspection-only unfinished value; no arbitrary keys or paths. */
internal class ManualFollowStorage(context: Context) {
    private val root = context.applicationContext.filesDir
    val key: String = root.absolutePath

    private val flags = ManualFollowFlags(root)

    fun snapshot(): ManualFollowStored = synchronized(lock) {
        val saved = flags.readFlag(SAVED, true)
        val draft = flags.readFlag(PENDING, null)
        ManualFollowStored(saved.value, draft.value, saved.bad || draft.bad)
    }

    /** The original saved flag remains the only durable effective setting. */
    fun save(on: Boolean): Boolean {
        val internal = writing.get()
        if (internal == null) invalidate()
        return synchronized(lock) {
            if (internal != null && !internal()) return@synchronized false
            val kept = flags.writeRaw(SAVED, if (on) "1" else "0")
            if (kept && internal == null) {
                flags.clearDraftLocked(explicit = false)
                cached = key to snapshot()
            }
            if (internal == null) ManualFollowSelection.changed(key, preserveLive = !kept)
            kept
        }
    }

    /** Serialize the pending record, real callback and retirement against restoration and other writes. */
    fun attempt(on: Boolean, current: () -> Boolean, save: (Boolean) -> Boolean): ManualFollowAttempt =
        synchronized(lock) {
            if (!current()) return@synchronized ManualFollowAttempt(false, false, false)
            val retained = flags.writeRaw(PENDING, if (on) "1" else "0")
            if (!current()) return@synchronized ManualFollowAttempt(false, retained, false)
            writing.set(current)
            val kept = try { save(on) }
            catch (_: IOException) { false }
            catch (_: SecurityException) { false }
            finally { writing.remove() }
            val retired = kept && current() && flags.clearDraftLocked(explicit = false)
            cached = key to snapshot()
            ManualFollowAttempt(kept, retained, retired)
        }

    fun useSaved(current: () -> Boolean): Pair<ManualFollowStored, Boolean>? = synchronized(lock) {
        if (!current()) return@synchronized null
        val before = snapshot()
        if (before.saved == null) return@synchronized before to false
        val cleared = flags.clearDraftLocked(explicit = true)
        snapshot() to cleared
    }

    fun backupValue(name: String): String? = synchronized(lock) {
        require(name == SAVED || name == PENDING)
        flags.rawFlag(name)
    }

    fun restoreValue(name: String, raw: String): Boolean = synchronized(lock) {
        require(name == SAVED || name == PENDING)
        try {
            if (raw.toByteArray(Charsets.UTF_8).size > ManualFollowFlags.MAX_BYTES) return@synchronized false
            flags.decode(raw)
            flags.writeRaw(name, raw)
        } catch (_: IOException) { false } catch (_: SecurityException) { false }
    }

    private fun invalidate() {
        epoch = Any()
        ManualFollowSelection.invalidated(key)
    }

    companion object {
        const val SAVED = "manual-follow"
        const val PENDING = "manual-follow.pending"
        private val lock = Any()
        private val writing = ThreadLocal<(() -> Boolean)?>()
        @Volatile private var cached: Pair<String, ManualFollowStored>? = null
        @Volatile private var epoch: Any = Any()

        fun stamp(): Any = epoch
        fun cached(key: String): ManualFollowStored? = cached?.takeIf { it.first == key }?.second

        /** Restore only serializes this field when its saved or pending filename is actually selected. */
        fun <T> restoring(context: Context, action: () -> T): T {
            val files = ManualFollowStorage(context)
            files.invalidate()
            try { return synchronized(lock) { action() } }
            finally { ManualFollowSelection.changed(files.key) }
        }
    }
}

/** Compatible legacy entry points; composition uses only the nonblocking cached effective value. */
internal class ManualFollow(context: Context) {
    private val storage = ManualFollowStorage(context)
    fun read(): Boolean = storage.snapshot().saved ?: true
    fun peek(): Boolean = ManualFollowSelection.peek(storage.key)
        ?: ManualFollowStorage.cached(storage.key)?.saved ?: false
    fun save(on: Boolean): Boolean = storage.save(on)
}

/** Fixed-name file operations; its owner supplies the field lock for every call. */
private class ManualFollowFlags(private val root: File) {
    data class Flag(val value: Boolean?, val bad: Boolean = false)
    private fun plain(file: File): Boolean =
        !Files.exists(file.toPath(), NOFOLLOW_LINKS) || Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)

    fun readFlag(name: String, missing: Boolean?): Flag = try {
        val raw = rawFlag(name)
        if (raw == null) Flag(missing) else Flag(decode(raw))
    } catch (_: IOException) { Flag(null, true) }
      catch (_: SecurityException) { Flag(null, true) }

    fun decode(raw: String): Boolean = when (raw.trim()) {
        "0" -> false
        "1" -> true
        else -> throw IOException("Unreadable Follow choice")
    }

    private fun recover(name: String) {
        val file = File(root, name)
        val backup = File(root, name + ".bak")
        if (Files.exists(backup.toPath(), NOFOLLOW_LINKS)) {
            val safe = listOf(file, backup, File(root, name + ".new")).all(::plain)
            if (!safe || backup.length() > MAX_BYTES) throw IOException("Unsafe Follow recovery")
            BackupFileWrites.changing { KeptAtomicFile(file).openRead().close() }
        }
        if (!plain(file)) throw IOException("Unsafe Follow choice")
    }

    /** Bounded no-follow bytes shared by the setting reader and its settings-backup boundary. */
    fun rawFlag(name: String): String? {
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) throw IOException("Unavailable Follow directory")
        recover(name)
        val path = File(root, name).toPath()
        if (!Files.exists(path, NOFOLLOW_LINKS)) return null
        val buffer = ByteBuffer.allocate(MAX_BYTES + 1)
        Files.newByteChannel(path, setOf(READ, NOFOLLOW_LINKS)).use { channel ->
            while (buffer.hasRemaining() && channel.read(buffer) > 0) { /* bounded read */ }
        }
        if (buffer.position() > MAX_BYTES) throw IOException("Oversize Follow choice")
        return String(buffer.array(), 0, buffer.position(), Charsets.UTF_8).also { decode(it) }
    }

    fun writeRaw(name: String, raw: String): Boolean = BackupFileWrites.changing {
        val file = File(root, name)
        val existing = readFlag(name, if (name == SAVED) true else null)
        if (existing.bad) return@changing false
        try { commitRaw(name, file, raw) }
        catch (_: IOException) { false }
        catch (_: SecurityException) { false }
        catch (_: android.system.ErrnoException) { false }
    }

    private fun commitRaw(name: String, file: File, raw: String): Boolean {
        if (Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && rawFlag(name) == raw) {
            syncExisting(file)
        } else {
            val safe = listOf(file, File(root, name + ".new"), File(root, name + ".bak")).all(::plain)
            if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS) || !safe) throw IOException("Unsafe Follow write")
            commitAtomic(file, raw)
        }
        return rawFlag(name) == raw
    }

    private fun commitAtomic(file: File, raw: String) {
        val atomic = KeptAtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(raw.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (error: IOException) {
            atomic.failWrite(stream)
            throw error
        }
        syncDirectory()
    }

    private fun syncDirectory() {
        val fd = Os.open(root.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try {
            if (!OsConstants.S_ISDIR(Os.fstat(fd).st_mode)) throw IOException("Unavailable Follow directory")
            Os.fsync(fd)
        } finally { Os.close(fd) }
    }

    private fun syncExisting(file: File) {
        val fd = Os.open(file.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
        syncDirectory()
    }

    fun clearDraftLocked(explicit: Boolean): Boolean = BackupFileWrites.changing {
        if (!explicit && readFlag(PENDING, null).bad) return@changing false
        val paths = listOf(PENDING, PENDING + ".new", PENDING + ".bak").map { File(root, it).toPath() }
        if (paths.any { Files.isDirectory(it, NOFOLLOW_LINKS) }) return@changing false
        try {
            for (path in paths) {
                Files.deleteIfExists(path)
            }
            syncDirectory()
            true
        } catch (_: IOException) { false }
          catch (_: SecurityException) { false }
          catch (_: android.system.ErrnoException) { false }
    }


    companion object {
        const val MAX_BYTES = 16
        private const val SAVED = ManualFollowStorage.SAVED
        private const val PENDING = ManualFollowStorage.PENDING
    }
}
