/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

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

/** Only the PanelChoice owner calls this helper, holding its field lock (reviewed798 file pattern). */
internal class PanelChoiceFiles(private val root: File) {
    fun saved(): String? = read(PanelChoice.SAVED) { PanelChoiceCodec.decode(it) }
    fun pending(): PendingPanels? = read(PanelChoice.PENDING) { PanelChoiceCodec.decodePending(it) }
        ?.let(PanelChoiceCodec::decodePending)

    fun snapshot(epoch: Any): StoredPanels {
        var unreadable = false
        val saved = try { saved()?.let(PanelChoiceCodec::decode) ?: emptySet() }
            catch (_: IOException) { unreadable = true; null }
            catch (_: SecurityException) { unreadable = true; null }
        val draft = try { pending() }
            catch (_: IOException) { unreadable = true; null }
            catch (_: SecurityException) { unreadable = true; null }
        return StoredPanels(saved, draft, unreadable, epoch)
    }

    private fun plain(file: File): Boolean = try {
        !Files.exists(file.toPath(), NOFOLLOW_LINKS) ||
            (Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && Os.lstat(file.absolutePath).st_nlink == 1L)
    } catch (error: android.system.ErrnoException) { throw IOException("Unavailable panel path", error) }

    private fun checked(name: String, writing: Boolean = false): File {
        require(name == PanelChoice.SAVED || name == PanelChoice.PENDING)
        if (PanelChoiceRecovery.incomplete(root)) throw IOException("Panel recovery is unfinished")
        val file = File(root, name)
        val recovering = Files.exists(File(root, "$name.bak").toPath(), NOFOLLOW_LINKS)
        val paths = if (writing || recovering) {
            listOf(file, File(root, "$name.new"), File(root, "$name.bak"), File(root, "$name.next"))
        } else listOf(file)
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS) || paths.any { !plain(it) }) {
            throw IOException("Unavailable panel storage")
        }
        return file
    }

    fun read(name: String, validate: (String) -> Unit = {}): String? {
        val file = checked(name)
        val backup = File(root, "$name.bak")
        if (backup.exists()) BackupFileWrites.changing {
            validate(bounded(backup))
            KeptAtomicFile(file).openRead().close()
            try { syncDirectory() }
            catch (error: android.system.ErrnoException) { throw IOException("Panel recovery unavailable", error) }
        }
        if (!Files.exists(file.toPath(), NOFOLLOW_LINKS)) return null
        return bounded(file).also(validate)
    }

    private fun bounded(file: File): String {
        val buffer = ByteBuffer.allocate(MAX_BYTES + 1)
        Files.newByteChannel(file.toPath(), setOf(READ, NOFOLLOW_LINKS)).use { channel ->
            while (buffer.hasRemaining() && channel.read(buffer) > 0) { /* bounded read */ }
        }
        if (buffer.position() > MAX_BYTES) throw IOException("Oversize panel choices")
        val bytes = buffer.array().copyOf(buffer.position())
        val text = String(bytes, Charsets.UTF_8)
        if (!bytes.contentEquals(text.toByteArray(Charsets.UTF_8))) throw IOException("Invalid panel encoding")
        return text
    }

    fun write(name: String, raw: String): Boolean = BackupFileWrites.changing {
        try {
            val bytes = raw.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_BYTES) return@changing false
            if (read(name) == raw) {
                syncExisting(File(root, name))
                return@changing read(name) == raw
            }
            val file = checked(name, writing = true)
            val atomic = KeptAtomicFile(file)
            val stream = atomic.startWrite()
            try {
                stream.write(bytes)
                stream.fd.sync()
                atomic.finishWrite(stream)
            } catch (error: IOException) { atomic.failWrite(stream); throw error }
            syncDirectory()
            read(name) == raw
        } catch (_: IOException) { false }
          catch (_: SecurityException) { false }
          catch (_: android.system.ErrnoException) { false }
    }

    fun clearPending(): Boolean = BackupFileWrites.changing {
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) return@changing false
        val paths = listOf("", ".new", ".bak", ".next").map { File(root, PanelChoice.PENDING + it).toPath() }
        if (paths.any { Files.isDirectory(it, NOFOLLOW_LINKS) }) return@changing false
        try {
            for (path in paths) Files.deleteIfExists(path)
            syncDirectory()
            true
        } catch (_: IOException) { false }
          catch (_: SecurityException) { false }
          catch (_: android.system.ErrnoException) { false }
    }

    private fun syncDirectory() {
        val fd = Os.open(root.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try {
            if (!OsConstants.S_ISDIR(Os.fstat(fd).st_mode)) throw IOException("Unavailable panel directory")
            Os.fsync(fd)
        } finally { Os.close(fd) }
    }

    private fun syncExisting(file: File) {
        val fd = Os.open(file.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try {
            val stat = Os.fstat(fd)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1L) {
                throw IOException("Unavailable panel file")
            }
            Os.fsync(fd)
        } finally { Os.close(fd) }
        syncDirectory()
    }

    companion object { private const val MAX_BYTES = 4096 }
}
