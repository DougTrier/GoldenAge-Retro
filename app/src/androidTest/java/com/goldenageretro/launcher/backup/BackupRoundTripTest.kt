/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryShelf
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T38 and CU-05/CU-06 mechanics (INV-38, baseline 650): a Favorite written to a backup, taken away and restored comes
 * back to the same game, linked by its platform, title and file, never by this device's identifiers. A restore writes
 * into the app's own stores, so this runs only on a disposable emulator; on any real device it is skipped, never run.
 * The game is put back as it was afterwards.
 */
@RunWith(AndroidJUnit4::class)
class BackupRoundTripTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun aFavoriteComesBackThroughABackup() = runBlocking {
        assumeTrue("a restore writes the app's own stores: a disposable emulator only",
            Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val shelf = LibraryShelf.open(context)
        val all = LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null)
        val game = all.firstOrNull { it.platformId != null && it.title != null && it.favorite != true &&
            all.count { other -> other.platformId == it.platformId && other.title == it.title } == 1 }
        assumeTrue("needs a library with a uniquely named game", game != null)
        fun current() = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }
            .first { it.gameId == game!!.gameId }
        try {
            shelf.favorite(game!!, true)
            val bytes = ByteArrayOutputStream().also { Backups.write(context, it) }.toByteArray()
            shelf.favorite(current(), false)
            assertEquals(false, current().favorite == true)
            val (staged, refusal) = Backups.stage(ByteArrayInputStream(bytes))
            assertNull(refusal)
            val results = Backups.restore(context, staged!!, setOf(BackupSection.FAVORITES))
            assertNotNull("the recovery backup was written first", results)
            val favorites = results!!.single { it.section == BackupSection.FAVORITES }
            assertEquals("nothing failed", 0, favorites.failed)
            assertEquals("the same game is a Favorite again", true, current().favorite)
        } finally {
            if (current().favorite == true) shelf.favorite(current(), false)
        }
    }
}
