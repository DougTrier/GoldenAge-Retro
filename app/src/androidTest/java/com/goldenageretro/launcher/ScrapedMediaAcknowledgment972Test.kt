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
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeOutcome
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.backup.BackupFileWrites
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Actual owned-filesystem acknowledgment controls; no lookup, download, credentials or personal game files. */
@RunWith(AndroidJUnit4::class)
class ScrapedMediaAcknowledgment972Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val gameId = UUID.randomUUID().toString()
    private val folder = File(context.filesDir, "scraped/$gameId")
    private val game = ScrapedGame(null, "Synthetic publication972", "Owned details", "2000", null, emptyMap())

    @After fun cleanup() {
        assertEquals(gameId, folder.name)
        assertEquals(File(context.filesDir, "scraped").canonicalFile, checkNotNull(folder.parentFile).canonicalFile)
        if (folder.exists()) assertTrue(folder.deleteRecursively())
    }

    @Test fun refusedDetailsAreNeverAcknowledged972() {
        val refused = File(folder, "details.json")
        assertTrue(refused.mkdirs())
        val marker = File(refused, "preserved").apply { writeText("keep") }
        val outcome = OneGameScrape(context).fetch(gameId, game, emptySet(), true)
        assertTrue(outcome is ScrapeOutcome.Saved)
        assertFalse("refused details publication must never be acknowledged", (outcome as ScrapeOutcome.Saved).details)
        assertEquals(0, outcome.files)
        assertEquals(1, outcome.failures)
        assertFalse(outcome.successful)
        assertTrue(refused.isDirectory)
        assertEquals("keep", marker.readText())
    }

    @Test fun successfulDetailsAreAcknowledgedAndReadable972() {
        val outcome = OneGameScrape(context).fetch(gameId, game, emptySet(), true)
        assertTrue(outcome is ScrapeOutcome.Saved)
        assertTrue((outcome as ScrapeOutcome.Saved).details)
        assertEquals(0, outcome.files)
        assertEquals(game.title, ScrapedMedia(context).read(gameId)?.title)
    }

    @Test fun partialPublicationKeepsOtherOutputsAndReportsRefusal972() {
        val refused = File(folder, "box").apply { assertTrue(mkdirs()) }
        val marker = File(refused, "preserved").apply { writeText("keep") }
        val bytes = byteArrayOf(1, 2, 3)
        val result = ScrapedMedia(context).saveAcknowledged(gameId, game,
            mapOf(MediaKind.BOX to bytes, MediaKind.SCREENSHOT to bytes), true)
        assertEquals(1, result.files)
        assertTrue(result.details)
        assertEquals(1, result.failures)
        assertArrayEquals(bytes, File(folder, "screenshot").readBytes())
        assertEquals(game.title, ScrapedMedia(context).read(gameId)?.title)
        assertEquals("keep", marker.readText())
    }

    @Test fun failedWriteInvalidatesCaptureAndRemovesOnlyOwnedTemporary972() {
        assertTrue(File(folder, "box").mkdirs())
        val other = File(folder, "other.next").apply { writeText("preserve unrelated sibling") }
        val stamp = BackupFileWrites.stamp()
        val result = ScrapedMedia(context).saveAcknowledged(gameId, game,
            mapOf(MediaKind.BOX to byteArrayOf(1)), false)
        assertEquals(ScrapedMedia.Publication(0, false, 1), result)
        assertThrows(IOException::class.java) { BackupFileWrites.verify(stamp) }
        assertEquals("preserve unrelated sibling", other.readText())
        val temporaryNames = folder.listFiles().orEmpty().filter { it.name.endsWith(".next") }.map { it.name }
        assertEquals(listOf("other.next"), temporaryNames)
    }

    @Test fun batchSuccessRequiresOutputAndNoRefusedPublication972() {
        assertFalse(ScrapeOutcome.Saved(0, false).savedSuccessfully)
        assertFalse(ScrapeOutcome.Saved(1, true, failures = 1).savedSuccessfully)
        assertFalse(ScrapeOutcome.Saved(0, false, failures = 1).savedSuccessfully)
        assertTrue(ScrapeOutcome.Saved(0, true).savedSuccessfully)
        assertTrue(ScrapeOutcome.Saved(1, false).savedSuccessfully)
        assertFalse(ScrapeOutcome.NoFile.savedSuccessfully)
    }
}
