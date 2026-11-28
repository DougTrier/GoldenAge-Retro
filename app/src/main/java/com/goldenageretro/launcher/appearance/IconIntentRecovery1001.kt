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
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID

/** Explicit, resumable preservation of this component's three draft entries, using the819 marker pattern. */
internal class IconIntentRecovery1001(private val root: File, private val name: String) {
    private val names = listOf(name, "$name.new", "$name.bak")

    init { require(Regex("icon-choice-[0-9a-f]{64}\\.pending").matches(name)) }

    fun preserve(): Boolean = try {
        val marker = prepare1001()
        for (entry in names) move1001(marker, entry)
        sync1001(marker)
        sync1001(root)
        Files.move(marker.toPath(), File(root, name + ".preserved-" + UUID.randomUUID()).toPath())
        sync1001(root)
        true
    } catch (_: IOException) { false }
      catch (_: SecurityException) { false }
      catch (_: ErrnoException) { false }

    private fun prepare1001(): File {
        val marker = marker1001()
        val members = marker.list()?.toSet() ?: throw IOException("Unreadable icon intent recovery")
        if (!names.containsAll(members)) throw IOException("Unknown icon intent recovery entry")
        sync1001(marker)
        sync1001(root) // Durable incomplete marker precedes the first original move.
        return marker
    }

    private fun marker1001(): File {
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) throw IOException("Icon intent folder unavailable")
        val marker = File(root, name + ".recovery")
        if (Files.notExists(marker.toPath(), NOFOLLOW_LINKS)) Files.createDirectory(marker.toPath())
        if (!Files.isDirectory(marker.toPath(), NOFOLLOW_LINKS)) throw IOException("Unsafe icon intent recovery")
        return marker
    }

    private fun move1001(marker: File, entry: String) {
        val source = File(root, entry).toPath()
        val destination = File(marker, entry).toPath()
        if (Files.notExists(source, NOFOLLOW_LINKS)) return
        if (!Files.notExists(destination, NOFOLLOW_LINKS)) throw IOException("Conflicting icon intent recovery")
        Files.move(source, destination) // No replacement; links are entries, never followed.
        sync1001(marker)
        sync1001(root)
    }

    companion object {
        fun incomplete(root: File, name: String): Boolean =
            !Files.notExists(File(root, name + ".recovery").toPath(), NOFOLLOW_LINKS)
    }
}
