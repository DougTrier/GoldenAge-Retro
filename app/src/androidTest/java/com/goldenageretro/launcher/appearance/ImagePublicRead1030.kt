/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/** Independent read under the proof UID; final symlinks, replacements and overlong reads refuse. */
internal fun imagePublicBytes1030(file: File, artifact: ImageJournalArtifact1007): ByteArray {
    require(artifact.bytes in 1..IMAGE_PUBLIC_BOUND1030)
    val before = Os.lstat(file.path)
    require(OsConstants.S_ISREG(before.st_mode) && before.st_size == artifact.bytes)
    val descriptor = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
    try {
        require(samePublicFile1030(before, Os.fstat(descriptor)))
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4_096)
        while (true) {
            val count = Os.read(descriptor, buffer, 0, buffer.size)
            if (count == 0) break
            require(output.size().toLong() + count <= artifact.bytes)
            output.write(buffer, 0, count)
        }
        require(samePublicFile1030(before, Os.fstat(descriptor)))
        require(samePublicFile1030(before, Os.lstat(file.path)))
        val bytes = output.toByteArray()
        require(bytes.size.toLong() == artifact.bytes)
        require(publicHash1030(bytes) == artifact.sha256)
        return bytes
    } finally { Os.close(descriptor) }
}

private fun samePublicFile1030(a: StructStat, b: StructStat): Boolean =
    a.st_dev == b.st_dev && a.st_ino == b.st_ino && a.st_mode == b.st_mode &&
        a.st_size == b.st_size && a.st_mtim == b.st_mtim && a.st_ctim == b.st_ctim

internal fun publicHash1030(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
