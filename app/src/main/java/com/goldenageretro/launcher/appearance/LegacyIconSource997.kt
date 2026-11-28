/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Logical legacy recovery only: never rename the backup or remove a pending write (baseline997). */
internal object LegacyIconSource997 {
    private const val MAX_BYTES = 1024

    /** Shared bounded descriptor read; the caller admits its fixed namespace and all sidecars first. */
    internal fun readPlain1001(source: File): ByteArray = opened997(source)

    /** Caller holds the icon-choice lock and admits all three paths before this descriptor-bound read. */
    fun read(base: File): ByteArray {
        val backup = File(base.path + ".bak")
        val backupAbsent = Files.notExists(backup.toPath(), NOFOLLOW_LINKS)
        if (backupAbsent && Files.notExists(base.toPath(), NOFOLLOW_LINKS)) return ByteArray(0)
        return opened997(if (backupAbsent) base else backup)
    }

    private fun opened997(source: File): ByteArray = try {
        val descriptor = Os.open(source.path,
            OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC, 0)
        try {
            val stat = Os.fstat(descriptor)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1L || stat.st_size > MAX_BYTES) {
                throw IOException("Unavailable legacy icon source")
            }
            FileInputStream(descriptor).use { bounded997(it) }
        } finally {
            if (descriptor.valid()) Os.close(descriptor)
        }
    } catch (error: ErrnoException) { throw IOException("Unavailable legacy icon source", error) }

    private fun bounded997(input: InputStream): ByteArray {
        val bytes = ByteArray(MAX_BYTES + 1)
        var used = 0
        while (used < bytes.size) {
            val count = input.read(bytes, used, bytes.size - used)
            if (count < 0) return bytes.copyOf(used)
            used += count
        }
        throw IOException("Icon choice too large")
    }
}
