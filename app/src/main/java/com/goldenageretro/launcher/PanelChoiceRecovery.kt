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
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID

/** Explicit recovery only, under the panel owner lock. Entries are moved, never followed or recursively deleted. */
internal class PanelChoiceRecovery(private val root: File) {
    fun reset(): Boolean = BackupFileWrites.changing {
        try {
            val marker = prepare() ?: return@changing false
            for (name in NAMES) preserve(marker, name)
            sync(marker)
            sync(root)
            val archive = File(root, "panels-preserved-" + UUID.randomUUID())
            Files.move(marker.toPath(), archive.toPath()) // No REPLACE_EXISTING, including links/directories.
            sync(root)
            true
        } catch (_: IOException) { false }
          catch (_: SecurityException) { false }
          catch (_: android.system.ErrnoException) { false }
    }

    private fun prepare(): File? {
        val marker = File(root, MARKER)
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) return null
        if (!incomplete(root)) Files.createDirectory(marker.toPath())
        val members = if (Files.isDirectory(marker.toPath(), NOFOLLOW_LINKS)) marker.list()?.toSet() else null
        return if (members != null && NAMES.containsAll(members)) {
            sync(marker)
            sync(root) // The incomplete marker must survive before the first original entry moves.
            marker
        } else null
    }

    private fun preserve(marker: File, name: String) {
        val source = File(root, name).toPath()
        val destination = File(marker, name).toPath()
        if (!Files.exists(source, NOFOLLOW_LINKS)) return
        if (Files.exists(destination, NOFOLLOW_LINKS)) throw IOException("Conflicting panel recovery entries")
        Files.move(source, destination)
        sync(marker)
        sync(root)
    }

    private fun sync(directory: File) {
        val fd = Os.open(directory.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try {
            if (!OsConstants.S_ISDIR(Os.fstat(fd).st_mode)) throw IOException("Unavailable recovery directory")
            Os.fsync(fd)
        } finally { Os.close(fd) }
    }

    companion object {
        const val MARKER = "panels-choice.recovery"
        private val NAMES = listOf(PanelChoice.SAVED, PanelChoice.PENDING).flatMap { name ->
            listOf("", ".new", ".bak", ".next").map { name + it }
        }
        fun incomplete(root: File): Boolean = Files.exists(File(root, MARKER).toPath(), NOFOLLOW_LINKS)
    }
}
