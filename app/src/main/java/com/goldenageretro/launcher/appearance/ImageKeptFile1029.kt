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
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

internal data class ImageKeptFile1029(val name: String, val role: String, val device: Long, val inode: Long,
    val bytes: Long, val modified: Long, val hash: String)
internal data class ImageKeptChoice1029(val location: ImageKeptLocation1029, val authority: ImageKeptAuthority1029,
    val file: ImageKeptFile1029)

internal fun imageKeptFile1029(directory: File, name: String, authority: ImageKeptAuthority1029,
    owner: String, checkpoint: () -> Unit = {}): ImageKeptFile1029 {
    val role = requireNotNull(imageKeptRole1029(name))
    require(role in authority.namespaceIntent.keys)
    val artifact = imageNamespaceArtifacts1026(authority.namespaceIntent.derived.plan, owner).getValue(role)
    val fd = Os.open(File(directory, name).path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
        OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC, 0)
    try {
        val before = Os.fstat(fd)
        require(before.st_uid == Process.myUid() && before.st_nlink == 1L && OsConstants.S_ISREG(before.st_mode))
        require(before.st_size in 0..artifact.bytes)
        val hash = MessageDigest.getInstance("SHA-256")
        FileInputStream(fd).use { input ->
            val buffer = ByteArray(BUFFER1029)
            var count = 0L
            while (true) {
                checkpoint()
                val read = input.read(buffer)
                if (read == -1) break
                count += read
                require(count <= before.st_size)
                hash.update(buffer, 0, read)
            }
            val after = Os.fstat(fd)
            require(count == before.st_size && before.st_dev == after.st_dev && before.st_ino == after.st_ino &&
                before.st_size == after.st_size && before.st_mtime == after.st_mtime && after.st_nlink == 1L)
        }
        return ImageKeptFile1029(name, role, before.st_dev, before.st_ino, before.st_size, before.st_mtime,
            hash.digest().joinToString("") { "%02x".format(it) })
    } finally { if (fd.valid()) Os.close(fd) }
}

private const val BUFFER1029 = 32 * 1024
