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
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import com.goldenageretro.persistence.KeptAtomicFile

/** Only the component owner calls these fixed-name operations while holding the icon-choice lock. */
internal class IconIntentFiles1001(private val root: File, private val component: String) {
    val name: String = IconIntentCodec1001.name(component)

    fun read(): IconIntent1001? {
        checked1001()
        val source = listOf(".bak", "", ".new").map { File(root, name + it) }
            .firstOrNull { !Files.notExists(it.toPath(), NOFOLLOW_LINKS) } ?: return null
        return IconIntentCodec1001.decode(component, LegacyIconSource997.readPlain1001(source))
    }

    fun write(intent: IconIntent1001?): Boolean = try {
        read() // An unreadable original is preserved until explicit recovery.
        val bytes = IconIntentCodec1001.encode(component, intent)
        checked1001()
        val atomic = KeptAtomicFile(File(root, name))
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (error: IOException) { atomic.failWrite(stream); throw error }
        sync1001(root)
        published1001(bytes)
    } catch (_: IOException) { false }
      catch (_: SecurityException) { false }
      catch (_: ErrnoException) { false }

    /** Explicitly preserve unreadable entries; never touches the effective icon exception file. */
    fun preserve(): Boolean = IconIntentRecovery1001(root, name).preserve()

    private fun published1001(bytes: ByteArray): Boolean {
        checked1001()
        val base = File(root, name)
        val sidecarsRetired = listOf(".new", ".bak").all {
            Files.notExists(File(root, name + it).toPath(), NOFOLLOW_LINKS)
        }
        return sidecarsRetired && Files.isRegularFile(base.toPath(), NOFOLLOW_LINKS) &&
            LegacyIconSource997.readPlain1001(base).contentEquals(bytes)
    }

    private fun checked1001() {
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS) ||
            IconIntentRecovery1001.incomplete(root, name)) throw IOException("Icon intent storage unavailable")
        for (suffix in listOf("", ".new", ".bak")) {
            val file = File(root, name + suffix)
            if (!plain1001(file)) throw IOException("Unsafe icon intent entry")
        }
    }

    private fun plain1001(file: File): Boolean = try {
        Files.notExists(file.toPath(), NOFOLLOW_LINKS) ||
            (Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && Os.lstat(file.path).st_nlink == 1L)
    } catch (error: ErrnoException) { throw IOException("Icon intent entry unavailable", error) }
}

/** Namespace callers admit their directory before using this descriptor-bound directory sync. */
internal fun sync1001(directory: File) {
    val descriptor = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
    try {
        if (!OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)) throw IOException("Icon intent directory unavailable")
        Os.fsync(descriptor)
    } finally { Os.close(descriptor) }
}
