/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import com.goldenageretro.launcher.scrape.ScrapedMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** INV-643 and INV-644 (baseline 1055): the art limit, and Remove downloaded art for one platform. */
class ArtLimitTest {
    @get:Rule val temp = TemporaryFolder()

    private fun game(root: File, id: String, vararg files: Pair<String, Int>): File =
        File(root, ScrapedMedia.folderName(id)).apply {
            mkdirs()
            files.forEach { (name, size) -> File(this, name).writeBytes(ByteArray(size)) }
        }

    @Test fun noLimitAlwaysAdmitsAndALimitStopsOnceReached() {
        assertTrue(ArtLimit.admits(Long.MAX_VALUE, null))
        assertTrue(ArtLimit.admits(999, 1000))
        assertFalse(ArtLimit.admits(1000, 1000))
        assertFalse(ArtLimit.admits(5000, 1000))
    }

    @Test fun theOfferedLimitsAreAscendingAndPositive() {
        assertEquals(ArtLimit.CHOICES.sorted(), ArtLimit.CHOICES)
        assertTrue(ArtLimit.CHOICES.all { it > 0 })
    }

    /** INV-645: Android labels sizes in decimal units, so each limit is a round decimal size and reads as one. */
    @Test fun theOfferedLimitsAreRoundDecimalSizes() {
        assertEquals(listOf(250L, 500L, 1000L, 2000L, 5000L, 10000L).map { it * 1000 * 1000 }, ArtLimit.CHOICES)
    }

    /** INV-643: a run measures once, then follows each game it admitted, so growth during the run counts. */
    @Test fun aRunStopsWhenTheArtItDownloadsReachesTheLimit() {
        val root = temp.newFolder("scraped")
        game(root, "old", "box" to 400)
        val spend = ArtSpend(root) { 1000L }
        val first = File(root, "a")
        assertTrue(spend.admits(first))
        game(root, "a", "box" to 300, "screenshot" to 200) // the run saved 500 bytes for game a: 900 in all
        val second = File(root, "b")
        assertTrue(spend.admits(second))
        game(root, "b", "box" to 150) // 1050: past the limit by the art of the game already under way
        assertFalse(spend.admits(File(root, "c")))
    }

    /** INV-643: two games in flight at once (ScreenScraper runs several) are both counted. */
    @Test fun gamesInFlightTogetherAreBothCounted() {
        val root = temp.newFolder("scraped")
        val spend = ArtSpend(root) { 1000L }
        assertTrue(spend.admits(File(root, "a")))
        assertTrue(spend.admits(File(root, "b")))
        game(root, "a", "box" to 600)
        game(root, "b", "box" to 500)
        assertFalse(spend.admits(File(root, "c")))
    }

    @Test fun choosingNoLimitMidRunLetsItCarryOnAndALaterLimitMeasuresAgain() {
        val root = temp.newFolder("scraped")
        game(root, "old", "box" to 2000)
        var cap: Long? = 1000L
        val spend = ArtSpend(root) { cap }
        assertFalse(spend.admits(File(root, "a")))
        cap = null
        assertTrue(spend.admits(File(root, "a")))
        cap = 5000L
        assertTrue(spend.admits(File(root, "b")))
    }

    /** INV-644: exactly the named games' downloaded media go; details, other games and unknown files stay. */
    @Test fun removingAPlatformsArtTakesOnlyItsGamesDownloadedMedia() {
        val root = temp.newFolder("scraped")
        val mine = game(root, "11", "box" to 10, "screenshot" to 20, "video" to 30, "details.json" to 5, "notes.txt" to 7)
        val other = game(root, "22", "box" to 40, "details.json" to 5)
        val removed = StorageCare.removeDownloadedArt(root, listOf("11"))
        assertEquals(ArtRemoved(3, 60, true), removed)
        assertEquals(setOf("details.json", "notes.txt"), mine.list()!!.toSet())
        assertEquals(setOf("box", "details.json"), other.list()!!.toSet())
    }

    /** INV-644: an empty or path-like name would mean the whole folder or somewhere else; it is refused. */
    @Test fun anEmptyOrPathLikeNameIsRefusedNotWidened() {
        val base = temp.newFolder("files")
        val root = File(base, "scraped").apply { mkdirs() }
        File(root, "box").writeBytes(ByteArray(9)) // a stray file at the top must survive an empty name
        val outside = File(base, "box").apply { writeBytes(ByteArray(9)) }
        val kept = game(root, "33", "box" to 10)
        for (name in listOf("", "..", "../", "33/../..", "/")) {
            val removed = StorageCare.removeDownloadedArt(root, listOf(name))
            assertEquals(name, ArtRemoved(0, 0, false), removed)
        }
        assertTrue(File(root, "box").isFile)
        assertTrue(outside.isFile)
        assertTrue(File(kept, "box").isFile)
    }

    /** INV-644: a linked game folder or media file is never followed; its target stays. */
    @Test fun linksAreNeverFollowed() {
        val root = temp.newFolder("scraped")
        val target = temp.newFolder("elsewhere").apply { File(this, "box").writeBytes(ByteArray(10)) }
        val linked = try {
            Files.createSymbolicLink(File(root, "44").toPath(), target.toPath()); true
        } catch (_: Exception) { false }
        assumeTrue("symbolic links unavailable here", linked)
        val folder = game(root, "55")
        Files.createSymbolicLink(File(folder, "box").toPath(), File(target, "box").toPath())
        val removed = StorageCare.removeDownloadedArt(root, listOf("44", "55"))
        assertFalse(removed.complete)
        assertEquals(0, removed.files)
        assertTrue(File(target, "box").isFile)
    }

    /** INV-647: a folder emptied by removal goes; one with details stays; the estimate counts only folders with art. */
    @Test fun emptiedFoldersGoAndTheEstimateCountsOnlyGamesWithArt() {
        val root = temp.newFolder("scraped")
        val emptied = game(root, "61", "box" to 100, "screenshot" to 100)
        val kept = game(root, "62", "box" to 100, "details.json" to 10)
        StorageCare.removeDownloadedArt(root, listOf("61", "62"))
        assertFalse(emptied.exists())
        assertEquals(setOf("details.json"), kept.list()!!.toSet())
        game(root, "66", "identified.txt" to 19)
        assertNull(StorageCare.scrapedAverage(root))
        game(root, "63", "box" to 1000)
        game(root, "64", "box" to 2990)
        File(root, "65").mkdirs() // an empty folder left by an older build is not a game
        assertEquals((1000L + 2990) / 2, StorageCare.scrapedAverage(root))
    }

    /** INV-648: nothing to remove is said as such, never "Removed 0 B"; a partial removal is said first. */
    @Test fun theMenuSaysNothingToRemoveRatherThanZeroBytes() {
        assertEquals(ArtRemoved.Said.NOTHING, ArtRemoved(0, 0, true).said)
        assertEquals(ArtRemoved.Said.REMOVED, ArtRemoved(2, 300, true).said)
        assertEquals(ArtRemoved.Said.PARTLY, ArtRemoved(0, 0, false).said)
        assertEquals(ArtRemoved.Said.PARTLY, ArtRemoved(2, 300, false).said)
    }

    @Test fun nothingDownloadedYetIsAlreadyRemoved() {
        assertEquals(ArtRemoved(0, 0, true), StorageCare.removeDownloadedArt(File(temp.root, "missing"), listOf("1")))
    }
}
