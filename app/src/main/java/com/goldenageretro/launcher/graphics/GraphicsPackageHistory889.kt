/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import android.content.Context
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import com.goldenageretro.persistence.KeptAtomicFile

/** Historical identity only: never a package capability, retained metadata or proof of compatibility. */
internal sealed interface GraphicsHistoryRead889 {
    data object Absent : GraphicsHistoryRead889
    data class Stored(val sha256: String) : GraphicsHistoryRead889
    data object Unavailable : GraphicsHistoryRead889
}

internal enum class GraphicsHistoryWrite889 { Saved, NotSaved, Superseded }

/** Off-main, bounded publication of the last successful explicit inspection's full fingerprint. */
internal class GraphicsPackageHistory889(private val directory: File) {
    private val file = File(directory, FILE)

    /** All instances in this application process share the one latest explicit inspection admission. */
    fun begin(): Long = generation.incrementAndGet()

    fun read(): GraphicsHistoryRead889 = synchronized(lock) {
        storageOr<GraphicsHistoryRead889>(GraphicsHistoryRead889.Unavailable) { readStored() }
    }

    private fun readStored(): GraphicsHistoryRead889 {
        val present = try { regularDirectory(directory); true } catch (error: ErrnoException) {
            if (error.errno != OsConstants.ENOENT) throw error
            false
        }
        if (!present) return GraphicsHistoryRead889.Absent
        entriesSafe()
        val atomic = KeptAtomicFile(file)
        return if (!file.exists() && !File(file.path + ".bak").exists()) GraphicsHistoryRead889.Absent
        else {
            val text = atomic.openRead().use { readRecord(it) }
            val hash = text.removePrefix(HEADER).removeSuffix("\n")
            if (!hash.matches(HASH) || text != HEADER + hash + "\n") throw IOException("Invalid history format")
            GraphicsHistoryRead889.Stored(hash)
        }
    }

    private fun readRecord(stream: FileInputStream): String {
        val stat = Os.fstat(stream.fd)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != RECORD_BYTES.toLong()) {
            throw IOException("Invalid history record")
        }
        val bytes = ByteArray(RECORD_BYTES + 1)
        var count = 0
        while (count < bytes.size) {
            val n = stream.read(bytes, count, bytes.size - count)
            if (n <= 0) break
            count += n
        }
        if (count != RECORD_BYTES) throw IOException("Invalid history length")
        return String(bytes, 0, count, Charsets.US_ASCII)
    }

    /** Sync and exact readback precede Saved; an unconfirmed write never claims rollback or durability. */
    fun record(ticket: Long, sha256: String): GraphicsHistoryWrite889 = synchronized(lock) {
        storageOr(GraphicsHistoryWrite889.NotSaved) {
            val refused = refusal(ticket, sha256)
            if (refused != null) return@storageOr refused
            publish(sha256)
            if (read() == GraphicsHistoryRead889.Stored(sha256)) GraphicsHistoryWrite889.Saved
            else GraphicsHistoryWrite889.NotSaved
        }
    }

    private fun refusal(ticket: Long, sha256: String): GraphicsHistoryWrite889? = when {
        ticket != generation.get() -> GraphicsHistoryWrite889.Superseded
        !sha256.matches(HASH) -> GraphicsHistoryWrite889.NotSaved
        read() == GraphicsHistoryRead889.Unavailable -> GraphicsHistoryWrite889.NotSaved
        else -> null
    }

    private fun publish(sha256: String) {
        if (!directory.exists()) {
            if (!directory.mkdir()) throw IOException("History folder unavailable")
            syncDirectory(checkNotNull(directory.parentFile))
        }
        regularDirectory(directory)
        entriesSafe()
        val atomic = KeptAtomicFile(file)
        val stream = atomic.startWrite()
        var finished = false
        try {
            if (!OsConstants.S_ISREG(Os.fstat(stream.fd).st_mode)) throw IOException("Invalid history target")
            stream.write((HEADER + sha256 + "\n").toByteArray(Charsets.US_ASCII))
            stream.fd.sync()
            atomic.finishWrite(stream)
            finished = true
        } finally {
            if (!finished) atomic.failWrite(stream)
        }
        syncDirectory(directory)
    }

    private inline fun <T> storageOr(failure: T, action: () -> T): T = try {
        action()
    } catch (_: IOException) {
        failure
    } catch (_: ErrnoException) {
        failure
    } catch (_: SecurityException) {
        failure
    }

    private fun entriesSafe() {
        for (candidate in listOf(file, File(file.path + ".bak"), File(file.path + ".new"))) {
            val stat = try { Os.lstat(candidate.path) } catch (error: ErrnoException) {
                if (error.errno == OsConstants.ENOENT) continue
                throw error
            }
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_uid != Process.myUid()) {
                throw IOException("Invalid history entry")
            }
        }
    }

    private fun regularDirectory(folder: File) {
        val stat = Os.lstat(folder.path)
        if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_uid != Process.myUid()) {
            throw IOException("Invalid history directory")
        }
    }

    private fun syncDirectory(folder: File) {
        val fd = Os.open(folder.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
        try {
            if (!OsConstants.S_ISDIR(Os.fstat(fd).st_mode)) throw IOException("Invalid history directory descriptor")
            Os.fsync(fd)
        } finally { Os.close(fd) }
    }

    companion object {
        const val FILE = "package-sha256-v1"
        private const val HEADER = "graphics-package-sha256-v1\n"
        private const val RECORD_BYTES = HEADER.length + 64 + 1
        private val HASH = Regex("[0-9a-f]{64}")
        private val lock = Any()
        private val generation = AtomicLong()
        fun open(context: Context) = GraphicsPackageHistory889(File(context.filesDir, "graphics"))
    }
}
