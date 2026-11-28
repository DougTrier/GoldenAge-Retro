/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.content.Context
import com.goldenageretro.launcher.backup.BackupFileWrites
import java.io.File
import java.io.IOException

/**
 * The person's limit on downloaded art (IMP-32.01, baseline 1055, INV-643; Doug, October 29: "so many titles that
 * scrapping everything would fill up the local storage"). No limit is the default, as before. Both art runs check it
 * before each game, beside the low-space check, and stop once the art has reached it; what was saved is kept.
 */
internal class ArtLimit(context: Context) {
    private val file = File(context.filesDir, "art-limit")

    /** The kept limit in bytes, or null for no limit (also when it cannot be read; the low-space stop still holds). */
    fun read(): Long? = try {
        file.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()?.takeIf { it in CHOICES }
    } catch (_: IOException) { null }

    /** Keeps [limit] (null: no limit); false when it could not be written, so the page can say so. */
    fun save(limit: Long?): Boolean = BackupFileWrites.changing {
        try {
            val next = File(file.parentFile, "${file.name}.next")
            next.writeText(limit?.takeIf { it in CHOICES }?.toString() ?: NONE)
            next.renameTo(file)
        } catch (_: IOException) { false }
    }

    companion object {
        private const val MB = 1000L * 1000
        private const val NONE = "none"

        /**
         * The limits offered, smallest first, in the decimal units Android's size labels use, so they read 250 MB, 500 MB,
         * 1 GB and so on (on the Odin, binary units read 262 MB, 524 MB and 1.1 GB; INV-645).
         */
        val CHOICES = listOf(250 * MB, 500 * MB, 1000 * MB, 2000 * MB, 5000 * MB, 10000 * MB)

        /** Whether another game may start with [used] bytes of art kept: no limit always may; at or past it never. */
        fun admits(used: Long, limit: Long?): Boolean = limit == null || used < limit
    }
}

/**
 * Downloaded art's size during one run (INV-643). The whole folder is measured once, when a limit first applies; after
 * that only the folders of the games admitted most recently are measured again, so a run over thousands of games never
 * walks them all again. Several games can be in flight at once (ScreenScraper runs more than one), so the last
 * [TRACKED] admitted folders are each settled at every admission. A run may end past the limit by the art of the games
 * already under way, never by more.
 */
internal class ArtSpend(private val root: File, private val limit: () -> Long?) {
    private var used: Long? = null
    private val tracked = LinkedHashMap<String, Long>()

    /** Whether the game whose folder is [folder] may start. */
    @Synchronized
    fun admits(folder: File): Boolean {
        val cap = limit()
        if (cap == null) { used = null; tracked.clear(); return true }
        var now = used ?: StorageCare.bytes(root).also { tracked.clear() }
        for ((path, before) in tracked.entries) {
            val after = StorageCare.bytes(File(path))
            now += after - before
            tracked[path] = after
        }
        used = now
        if (!ArtLimit.admits(now, cap)) return false
        tracked.remove(folder.path)
        tracked[folder.path] = StorageCare.bytes(folder)
        while (tracked.size > TRACKED) tracked.remove(tracked.keys.first())
        return true
    }

    private companion object { const val TRACKED = 16 }
}
