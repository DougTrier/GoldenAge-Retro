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
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileDescriptor
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/** A frozen private snapshot. A successful copy proves its exact length and SHA on the opened object. */
internal data class ImageSnapshot1006(val file: File, val bytes: Long, val sha256: String,
    val device: Long, val inode: Long)

internal class ImageBlob1006(val snapshot: ImageSnapshot1006, val name: String, val mime: String) {
    val file: File get() = snapshot.file
    val size: Long get() = snapshot.bytes
    val sha256: String get() = snapshot.sha256
    fun copyVerifiedTo(output: OutputStream) {
        val descriptor = open1006()
        try {
            checked1006(descriptor)
            if (stream1006(descriptor, output) != sha256) throw IOException("Image snapshot changed")
        } catch (error: ErrnoException) { throw IOException("Image snapshot unavailable", error) }
        finally { if (descriptor.valid()) Os.close(descriptor) }
    }

    private fun open1006(): FileDescriptor = try {
            Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
                OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC, 0)
        } catch (error: ErrnoException) { throw IOException("Image snapshot unavailable", error) }

    private fun checked1006(descriptor: FileDescriptor) {
        val stat = Os.fstat(descriptor)
        val owned = stat.st_uid == Process.myUid() && stat.st_dev == snapshot.device && stat.st_ino == snapshot.inode
        val regular = OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L
        val extent = stat.st_size == size && size in 1..IMAGE_BYTES1006.toLong()
        if (!owned || !regular || !extent) throw IOException("Image snapshot changed")
    }

    private fun stream1006(descriptor: FileDescriptor, output: OutputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        FileInputStream(descriptor).use { input ->
            val buffer = ByteArray(8_192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                count += read
                if (count > size) throw IOException("Image snapshot grew")
                digest.update(buffer, 0, read)
                output.write(buffer, 0, read)
            }
        }
        if (count != size) throw IOException("Image snapshot changed")
        return imageHex1006(digest.digest())
    }

}

internal fun imageHex1006(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
