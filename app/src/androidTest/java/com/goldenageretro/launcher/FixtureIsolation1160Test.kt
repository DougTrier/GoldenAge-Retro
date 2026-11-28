/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-849: what a device test writes to the app's own stores it isolates, so one case cannot change the next. A
 * GenreEditorFixture wrote scraped media under the app's own filesDir, where nothing removed it, and the game view under
 * test read art through the process-wide GameArt, bound to whichever fixture first asked for it (baseline 1160).
 */
@RunWith(AndroidJUnit4::class)
class FixtureIsolation1160Test {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    private fun scraped(fixture: GenreEditorFixture, title: String) {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().also {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        bitmap.recycle()
        ScrapedMedia(fixture.context).save(fixture.games[0].gameId.toString(),
            ScrapedGame(null, title, null, null, null, emptyMap()), mapOf(MediaKind.BOX to bytes))
    }

    @Test fun aFixturesFilesStayInItsOwnRoot() {
        val first = GenreEditorFixture()
        val second = GenreEditorFixture()
        try {
            val own = first.context.filesDir.canonicalPath
            assertNotEquals("a fixture's files are not the app's own", app.filesDir.canonicalPath, own)
            assertNotEquals("each fixture has its own files", second.context.filesDir.canonicalPath, own)
            assertTrue("a fixture's files are under the cache root it erases",
                own.startsWith(app.cacheDir.canonicalPath + File.separator))
        } finally {
            second.close()
            first.close()
        }
    }

    @Test fun oneFixturesScrapedMediaNeverReachesTheNextOrTheApp() {
        val first = GenreEditorFixture()
        val id = first.games[0].gameId.toString()
        val appFolder = File(File(app.filesDir, "scraped"), id)
        val appHadIt = appFolder.exists()
        try {
            scraped(first, "First fixture's title")
            assertEquals("First fixture's title", ScrapedMedia(first.context).read(id)?.title)
            assertEquals("the app's own scraped folder is untouched", appHadIt, appFolder.exists())
        } finally {
            first.close()
        }
        val second = GenreEditorFixture()
        try {
            assertNull("the next fixture cannot read the last one's scraped media", ScrapedMedia(second.context).read(id))
            assertNull("the next fixture starts with no scraped media",
                ScrapedMedia(second.context).read(second.games[0].gameId.toString()))
        } finally {
            second.close()
        }
    }

    @Test fun eachFixturesArtReadsItsOwnScrapedTitle() {
        for (title in listOf("First art title", "Second art title")) {
            val fixture = GenreEditorFixture()
            try {
                scraped(fixture, title)
                val read = runBlocking { GameArt(fixture.context).cardOrEmpty(fixture.games[0].gameId.toString(), 64) }
                assertEquals(title, read.media?.title)
            } finally {
                fixture.close()
            }
        }
    }
}
