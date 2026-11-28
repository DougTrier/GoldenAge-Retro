/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import com.goldenageretro.persistence.ScreenScraperGenreMap
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * The games ScreenScraper was asked for genres and had none Goldenage can keep (none at all, or only genres the reviewed
 * table leaves unmapped), at that game's identity link and the table's version (INV-781). A bulk run does not ask for
 * them again; a new table version or a relinked game is asked again. Nothing here is a genre: an empty set is never
 * stored for them (INV-777 keeps unknown apart from none). Kept on this device only, one line per game, appended; a
 * damaged line is ignored, so the worst a loss costs is asking again.
 */
internal class GenreAsked(context: Context) {
    private val file = File(context.filesDir, "genre-asked")
    private val known: MutableSet<String> by lazy {
        val read = HashSet<String>()
        try {
            if (file.isFile) file.forEachLine { line -> if (line.matches(LINE)) read += line }
        } catch (_: IOException) { }
        read
    }

    private fun key(gameId: UUID, link: Long) = "$gameId:$link:${ScreenScraperGenreMap.VERSION}"

    @Synchronized fun asked(gameId: UUID, link: Long): Boolean = key(gameId, link) in known

    /** Remembers [gameId] at [link]; false when it could not be written (it is then asked again next time). */
    @Synchronized fun remember(gameId: UUID, link: Long): Boolean {
        val key = key(gameId, link)
        if (!known.add(key)) return true
        return try {
            com.goldenageretro.launcher.backup.BackupFileWrites.changing { file.appendText(key + "\n"); true }
        } catch (_: IOException) { false }
    }

    private companion object {
        val LINE = Regex("[0-9a-f-]{36}:[0-9]{1,19}:[0-9]{1,9}")
    }
}
