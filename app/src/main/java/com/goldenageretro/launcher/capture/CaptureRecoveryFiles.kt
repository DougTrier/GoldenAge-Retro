/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.system.ErrnoException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.UUID
import java.util.zip.CRC32
import com.goldenageretro.persistence.KeptAtomicFile

/** Private recording transaction files are durable media, never disposable cache or general filesystem paths. */
internal object CaptureRecoveryFiles {
    private const val ROOT = "capture-recovery"
    private const val MAX_RECEIPT = 16 * 1024
    private const val MAX_SESSIONS = 16
    private val sessionName = Regex("session-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    fun root(context: Context): File = File(context.noBackupFilesDir, ROOT)

    fun syncDirectory(directory: File) {
        val fd = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try {
            check(OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
            Os.fsync(fd)
        } finally { Os.close(fd) }
    }

    private fun directory(file: File) {
        check(OsConstants.S_ISDIR(Os.lstat(file.path).st_mode))
    }

    /** Bounded inspection only: no previously interrupted session is reclaimed to make room for a new one. */
    fun sessions(context: Context): List<File> {
        val root = root(context)
        if (!root.exists()) return emptyList()
        directory(root)
        return Files.newDirectoryStream(root.toPath()).use { entries ->
            val result = mutableListOf<File>()
            for (entry in entries) {
                if (!sessionName.matches(entry.fileName.toString())) continue
                val file = entry.toFile()
                directory(file)
                result.add(file)
                check(result.size <= MAX_SESSIONS) { "too many interrupted recordings" }
            }
            result.sortedBy { it.name }
        }
    }

    fun createSession(context: Context): File {
        val root = root(context)
        if (!root.exists()) {
            check(root.mkdir())
            syncDirectory(context.noBackupFilesDir)
        }
        check(sessions(context).size < MAX_SESSIONS) { "interrupted recording storage needs attention" }
        return File(root, "session-" + UUID.randomUUID().toString()).also {
            check(it.mkdir())
            syncDirectory(root)
        }
    }

    private fun raw(file: File): ByteArray {
        val collected = ByteArrayOutputStream()
        KeptAtomicFile(file).openRead().use { input ->
            val buffer = ByteArray(1024)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                require(collected.size() + size <= MAX_RECEIPT)
                collected.write(buffer, 0, size)
            }
        }
        return collected.toByteArray()
    }

    fun <T> read(file: File, decode: (DataInputStream) -> T): T {
        val bytes = raw(file)
        require(bytes.size >= Int.SIZE_BYTES)
        val size = bytes.size - Int.SIZE_BYTES
        require(CRC32().apply { update(bytes, 0, size) }.value.toInt() ==
            ByteBuffer.wrap(bytes, size, Int.SIZE_BYTES).int)
        return DataInputStream(ByteArrayInputStream(bytes, 0, size)).use {
            val result = decode(it)
            require(it.read() == -1)
            result
        }
    }

    fun write(file: File, encode: (DataOutputStream) -> Unit) {
        val payload = ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use(encode) }.toByteArray()
        require(payload.size <= MAX_RECEIPT - Int.SIZE_BYTES)
        val bytes = ByteArrayOutputStream().also {
            it.write(payload)
            DataOutputStream(it).writeInt(CRC32().apply { update(payload) }.value.toInt())
        }.toByteArray()
        val atomic = KeptAtomicFile(file)
        val stream = atomic.startWrite()
        var committed = false
        try {
            stream.write(bytes)
            stream.fd.sync()
            atomic.finishWrite(stream)
            syncDirectory(checkNotNull(file.parentFile))
            check(raw(file).contentEquals(bytes)) { "recording receipt acknowledgment" }
            committed = true
        } finally {
            if (!committed) atomic.failWrite(stream)
        }
    }

    fun verifySession(context: Context, session: File, allowMissing: Boolean = false) {
        directory(root(context))
        check(sessionName.matches(session.name))
        check(session.canonicalFile.parentFile == root(context).canonicalFile)
        try { directory(session) } catch (error: ErrnoException) {
            if (!allowMissing || error.errno != OsConstants.ENOENT) throw error
        }
    }

    /** Only fixed transaction names are removed after verified publication or verified empty rollback. */
    fun retire(context: Context, session: File) {
        verifySession(context, session)
        val journal = File(session, "journal")
        if (journal.exists()) {
            directory(journal)
            val names = setOf("samples", "committed", "committed.new", "committed.bak")
            check(checkNotNull(journal.list()).all { it in names })
            names.forEach { erase(File(journal, it)) }
            check(journal.delete())
        }
        val names = setOf("owner", "owner.new", "owner.bak", "ready", "ready.new", "ready.bak",
            "empty", "empty.new", "empty.bak")
        check(checkNotNull(session.list()).all { it in names })
        names.filterNot { it == "owner" }.forEach { erase(File(session, it)) }
        erase(File(session, "owner"))
        check(session.delete())
        syncDirectory(checkNotNull(session.parentFile))
    }

    private fun erase(file: File) {
        if (!file.exists()) return
        check(OsConstants.S_ISREG(Os.lstat(file.path).st_mode))
        check(file.delete())
    }
}
