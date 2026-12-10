/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.system.ErrnoException
import android.system.Os
import android.util.AtomicFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Android's AtomicFile with two of its silent failures made visible (Codex release re-audit 14, findings 14-01 and
 * 14-02). Every small file the app keeps whole is written through this, never through AtomicFile itself.
 *
 * - Android's openRead, and readFully through it, deletes the ".new" file a write in progress is filling whenever the
 *   file itself exists. A read beside a write, from any thread or any instance on the same path, quietly lost that
 *   write, and finishWrite then renamed nothing while its caller said "saved". Here a read never deletes ".new": a
 *   stale one is harmless, since the next startWrite truncates it and only finishWrite publishes it.
 * - Android's finishWrite only logs a sync or a rename that failed (a folder at the file's name, a refused rename).
 *   Here finishWrite syncs, closes and renames itself and throws [IOException] for any of them that fails, from that
 *   call's own rename, never inferred from which files are there after, which every caller already treats as a write
 *   that failed, and its failWrite then removes ".new".
 *
 * Everything else is Android's own. API 30 and later (the app's minimum) write through ".new"; an older AtomicFile's
 * ".bak" is still taken as the file, as Android takes it.
 */
class KeptAtomicFile(base: File) : AtomicFile(base) {
    private val pending = File(base.path + ".new")
    private val legacy = File(base.path + ".bak")

    override fun openRead(): FileInputStream {
        // A backup left by an older AtomicFile is the file itself; one that cannot be put back is never read past.
        if (legacy.exists() && !legacy.renameTo(baseFile)) {
            throw IOException("${baseFile.name}: its backup could not be restored")
        }
        return FileInputStream(baseFile)
    }

    override fun finishWrite(str: FileOutputStream?) {
        if (str == null) return
        str.fd.sync()
        str.close()
        // As Android does, an empty folder left at the file's name is cleared first; a folder holding anything is not.
        if (baseFile.isDirectory) baseFile.delete()
        try {
            Os.rename(pending.path, baseFile.path)
        } catch (failure: ErrnoException) {
            throw IOException("${baseFile.name} was not replaced", failure)
        }
        baseFile.parentFile?.let { parent ->
            try {
                FileChannel.open(parent.toPath(), StandardOpenOption.READ).use { it.force(true) }
            } catch (_: IOException) {
                // Best-effort directory metadata sync; rename already succeeded.
            } catch (_: UnsupportedOperationException) {
                // Filesystem does not support directory channel sync.
            }
        }
    }
}
