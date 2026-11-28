/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import com.goldenageretro.persistence.KeptAtomicFile

/** Fixed private slots only. Unknown/partial entries are preserved for explicit recovery. */
internal class ImageJournalFiles1007(private val parent: File, private val beforeFinish1007: () -> Unit = {}) {
    private val directory = File(parent, "image-exports")
    private val base get() = File(directory, "active.json")
    private fun absent(file: File) = Files.notExists(file.toPath(), NOFOLLOW_LINKS)

    fun missingDirectory(): Boolean {
        directory1007(parent)
        if (absent(directory)) return true
        directory1007(directory)
        return false
    }

    fun createDirectory() {
        if (!missingDirectory()) return
        if (!directory.mkdir()) throw IOException("Image journal directory unavailable")
        directory1007(directory)
        sync1001(parent)
    }

    fun interrupted(): Boolean {
        directory1007(directory)
        return listOf(".new", ".bak", ".recovery", ".discard").any { !absent(File(base.path + it)) }
    }

    fun read(): ByteArray? {
        directory1007(directory)
        return if (absent(base)) null else readFile1007(base)
    }

    fun write(bytes: ByteArray): Boolean {
        require(bytes.size in 1..IMAGE_JOURNAL_BYTES1007)
        directory1007(directory)
        if (interrupted()) return false
        if (!absent(base)) readFile1007(base)
        val atomic = KeptAtomicFile(base)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            beforeFinish1007()
        } catch (error: IOException) { atomic.failWrite(stream); throw error }
        // A rename that cannot happen is a write never acknowledged, as before KeptAtomicFile said so: false, not an
        // error (Codex release re-audit 14).
        try { atomic.finishWrite(stream) } catch (_: IOException) { atomic.failWrite(stream); return false }
        sync1001(directory)
        return !interrupted() && read()?.contentEquals(bytes) == true
    }

    private fun directory1007(file: File) {
        if (!Files.isDirectory(file.toPath(), NOFOLLOW_LINKS) || Os.lstat(file.path).st_uid != Process.myUid())
            throw IOException("Unsafe image journal directory")
    }

    /** Recovery callers admit their fixed private parent before this bounded no-follow descriptor read. */
    internal fun readFile1007(file: File): ByteArray {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
            OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC, 0)
        try {
            val stat = Os.fstat(fd)
            if (!imageJournalFileSafe1025(stat))
                throw IOException("Unsafe image journal entry")
            return FileInputStream(fd).use { input ->
                val bytes = ByteArray(IMAGE_JOURNAL_BYTES1007 + 1)
                var used = 0
                while (used < bytes.size) {
                    val count = input.read(bytes, used, bytes.size - used)
                    if (count < 0) break
                    used += count
                }
                if (used.toLong() != stat.st_size) throw IOException("Image journal changed")
                bytes.copyOf(used)
            }
        } finally { if (fd.valid()) Os.close(fd) }
    }
}

/** The descriptor's original ownership/type/link/size decision, shared with direct negative-stat evidence. */
internal fun imageJournalFileSafe1025(stat: StructStat): Boolean =
    stat.st_uid == Process.myUid() && stat.st_nlink == 1L && OsConstants.S_ISREG(stat.st_mode) &&
        stat.st_size in 1..IMAGE_JOURNAL_BYTES1007.toLong()
