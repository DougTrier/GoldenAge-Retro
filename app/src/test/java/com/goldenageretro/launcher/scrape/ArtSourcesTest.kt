/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.storage.ArtRemoved
import com.goldenageretro.launcher.storage.StorageCare
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** INV-654 and INV-655 (baseline 1058): pictures from two sources are kept side by side, and the person's choice holds. */
class ArtSourcesTest {
    @get:Rule val temp = TemporaryFolder()

    private val folder by lazy { temp.newFolder("scraped", "game-1") }
    private val box = byteArrayOf(1)
    private val other = byteArrayOf(2)
    private val third = byteArrayOf(3)

    /** One picture saved the way ScrapedMedia.saveAcknowledged saves it. */
    private fun save(kind: MediaKind, bytes: ByteArray, source: ArtSource) {
        val sources = ArtSources.read(folder)
        assertTrue(ArtSources.place(folder, sources, kind, source) { it.writeBytes(bytes); true })
        assertTrue(ArtSources.write(folder, sources))
    }

    private fun shown(kind: MediaKind = MediaKind.BOX) = File(folder, kind.name.lowercase()).readBytes()

    @Test fun aSecondSourceIsShownAndTheFirstIsKeptBesideIt() {
        save(MediaKind.BOX, box, ArtSource.LIBRETRO)
        save(MediaKind.BOX, other, ArtSource.SCREENSCRAPER)
        assertArrayEquals(other, shown())
        assertArrayEquals(box, ArtSources.copy(folder, MediaKind.BOX, ArtSource.LIBRETRO).readBytes())
        assertEquals(ArtSources.Entry(ArtSource.SCREENSCRAPER, false), ArtSources.read(folder)[MediaKind.BOX])
    }

    /** A picture saved before sources were recorded is kept as "the earlier download", never deleted. */
    @Test fun anUnrecordedPictureIsKeptAsTheEarlierOne() {
        File(folder, "box").writeBytes(box)
        save(MediaKind.BOX, other, ArtSource.LIBRETRO)
        assertArrayEquals(box, ArtSources.copy(folder, MediaKind.BOX, ArtSource.EARLIER).readBytes())
    }

    /** INV-655: the person's choice is never replaced; a later fetch waits beside it. (LaunchBox forum, 2022.) */
    @Test fun aChosenPictureIsNeverReplaced() {
        save(MediaKind.BOX, box, ArtSource.LIBRETRO)
        save(MediaKind.BOX, other, ArtSource.SCREENSCRAPER)
        assertTrue(ArtSources.choose(folder, MediaKind.BOX, ArtSource.LIBRETRO))
        assertArrayEquals(box, shown())
        assertArrayEquals(other, ArtSources.copy(folder, MediaKind.BOX, ArtSource.SCREENSCRAPER).readBytes())
        save(MediaKind.BOX, third, ArtSource.SCREENSCRAPER)
        assertArrayEquals(box, shown())
        assertArrayEquals(third, ArtSources.copy(folder, MediaKind.BOX, ArtSource.SCREENSCRAPER).readBytes())
        assertEquals(ArtSources.Entry(ArtSource.LIBRETRO, true), ArtSources.read(folder)[MediaKind.BOX])
    }

    @Test fun choosingACopyThatIsNotThereChangesNothing() {
        save(MediaKind.BOX, box, ArtSource.LIBRETRO)
        assertFalse(ArtSources.choose(folder, MediaKind.BOX, ArtSource.SCREENSCRAPER))
        assertArrayEquals(box, shown())
    }

    @Test fun videosAndManualsAreReplacedAsBefore() {
        save(MediaKind.VIDEO, box, ArtSource.SCREENSCRAPER)
        save(MediaKind.VIDEO, other, ArtSource.LIBRETRO)
        assertArrayEquals(other, shown(MediaKind.VIDEO))
        assertFalse(ArtSources.copy(folder, MediaKind.VIDEO, ArtSource.SCREENSCRAPER).exists())
    }

    @Test fun theRecordReadsBackAndIgnoresWhatItDoesNotKnow() {
        File(folder, ArtSources.FILE).writeText("BOX=libretro,chosen\nLOGO=nowhere\nNOT_A_KIND=libretro\nSCREENSHOT=screenscraper\n")
        assertEquals(mapOf(MediaKind.BOX to ArtSources.Entry(ArtSource.LIBRETRO, true),
            MediaKind.SCREENSHOT to ArtSources.Entry(ArtSource.SCREENSCRAPER, false)), ArtSources.read(folder).toMap())
    }

    private fun leftovers() =
        folder.list()!!.filter { it.endsWith(".swap") || it.endsWith(".swapping") || it.endsWith(".next") }

    /** A real failure: a folder with something in it where a rename or write must go. */
    private fun block(name: String) = File(folder, name).apply { mkdirs(); File(this, "x").writeText("x") }

    /** INV-859: a download that fails to write never takes the shown picture away, and the record stays true. */
    @Test fun aFailedDownloadNeverTakesTheShownPictureAway() {
        save(MediaKind.BOX, box, ArtSource.LIBRETRO)
        val sources = ArtSources.read(folder)
        assertFalse(ArtSources.place(folder, sources, MediaKind.BOX, ArtSource.SCREENSCRAPER) { false })
        assertArrayEquals(box, shown())
        assertEquals(ArtSources.Entry(ArtSource.LIBRETRO, false), ArtSources.read(folder)[MediaKind.BOX])
        assertTrue(leftovers().isEmpty())
    }

    /**
     * INV-859: when the last rename of a choice fails, the shown picture, the copy beside it and the record are
     * as before.
     */
    @Test fun aChoiceWhoseLastRenameFailsLeavesEverythingAsItWas() {
        save(MediaKind.BOX, box, ArtSource.LIBRETRO)
        save(MediaKind.BOX, other, ArtSource.SCREENSCRAPER)
        ArtSources.copy(folder, MediaKind.BOX, ArtSource.SCREENSCRAPER).delete()
        block("box.screenscraper")
        assertFalse(ArtSources.choose(folder, MediaKind.BOX, ArtSource.LIBRETRO))
        assertArrayEquals(other, shown())
        assertArrayEquals(box, ArtSources.copy(folder, MediaKind.BOX, ArtSource.LIBRETRO).readBytes())
        assertEquals(ArtSources.Entry(ArtSource.SCREENSCRAPER, false), ArtSources.read(folder)[MediaKind.BOX])
        assertTrue(leftovers().isEmpty())
    }

    /** INV-859: a choice whose record cannot be written is undone, so picture and record never disagree. */
    @Test fun aChoiceWhoseRecordCannotBeWrittenIsUndone() {
        save(MediaKind.BOX, box, ArtSource.LIBRETRO)
        save(MediaKind.BOX, other, ArtSource.SCREENSCRAPER)
        block("${ArtSources.FILE}.next")
        assertFalse(ArtSources.choose(folder, MediaKind.BOX, ArtSource.LIBRETRO))
        assertArrayEquals(other, shown())
        assertArrayEquals(box, ArtSources.copy(folder, MediaKind.BOX, ArtSource.LIBRETRO).readBytes())
        assertEquals(ArtSources.Entry(ArtSource.SCREENSCRAPER, false), ArtSources.read(folder)[MediaKind.BOX])
    }

    /** INV-859: a swap a stopped process left half done is put back before the next change to that game. */
    @Test fun aSwapLeftHalfDoneIsPutBack() {
        save(MediaKind.BOX, box, ArtSource.LIBRETRO)
        save(MediaKind.BOX, other, ArtSource.SCREENSCRAPER)
        // Stopped after the second rename of choosing LIBRETRO: the journal is there, the earlier picture is aside.
        File(folder, "box.swapping").writeText("screenscraper,libretro,screenscraper,false")
        assertTrue(ArtSources.move(File(folder, "box"), File(folder, "box.swap")))
        assertTrue(ArtSources.move(ArtSources.copy(folder, MediaKind.BOX, ArtSource.LIBRETRO), File(folder, "box")))
        ArtSources.locked(folder) { }
        assertArrayEquals(other, shown())
        assertArrayEquals(box, ArtSources.copy(folder, MediaKind.BOX, ArtSource.LIBRETRO).readBytes())
        assertEquals(ArtSources.Entry(ArtSource.SCREENSCRAPER, false), ArtSources.read(folder)[MediaKind.BOX])
        assertTrue(leftovers().isEmpty())
    }

    /** INV-859: choices from two threads run one at a time; every one succeeds and the record matches what is shown. */
    @Test fun concurrentChoicesForOneGameNeverInterleave() {
        save(MediaKind.BOX, box, ArtSource.LIBRETRO)
        save(MediaKind.BOX, other, ArtSource.SCREENSCRAPER)
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val start = java.util.concurrent.CountDownLatch(1)
        val threads = listOf(ArtSource.LIBRETRO, ArtSource.SCREENSCRAPER).map { wanted ->
            kotlin.concurrent.thread {
                start.await()
                repeat(200) {
                    ArtSources.locked(folder) {
                        val current = ArtSources.read(folder)[MediaKind.BOX]?.source
                        if (current != wanted && !ArtSources.choose(folder, MediaKind.BOX,
                            wanted)) failures.incrementAndGet()
                    }
                }
            }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(0, failures.get())
        val shownSource = ArtSources.read(folder)[MediaKind.BOX]!!.source
        val expected = if (shownSource == ArtSource.LIBRETRO) box else other
        assertArrayEquals(expected, shown())
        assertTrue(leftovers().isEmpty())
    }

    /** INV-644 still holds: removing a platform's art takes the copies kept beside too, and their record. */
    @Test fun removalTakesTheCopiesBesideAndTheRecord() {
        save(MediaKind.BOX, box, ArtSource.LIBRETRO)
        save(MediaKind.BOX, other, ArtSource.SCREENSCRAPER)
        File(folder, "details.json").writeText("{}")
        val removed = StorageCare.removeDownloadedArt(checkNotNull(folder.parentFile), listOf("game-1"))
        assertEquals(2, removed.files)
        assertTrue(removed.complete)
        assertEquals(setOf("details.json"), folder.list()!!.toSet())
        assertEquals(ArtRemoved::class, removed::class)
    }
}
