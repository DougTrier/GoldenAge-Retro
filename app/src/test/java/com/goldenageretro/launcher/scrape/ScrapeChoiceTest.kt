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
import com.goldenageretro.launcher.storage.StorageCare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** INV-649 and INV-650 (baseline 1056): videos and manuals only when ticked, and each kind's typical size. */
class ScrapeChoiceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun theFirstChoiceLeavesVideosAndManualsUnticked() {
        assertFalse(MediaKind.VIDEO in ScrapeChoice.FIRST)
        assertFalse(MediaKind.MANUAL in ScrapeChoice.FIRST)
        assertTrue(MediaKind.BOX in ScrapeChoice.FIRST)
        assertTrue(MediaKind.SCREENSHOT in ScrapeChoice.FIRST)
    }

    /** A choice kept before the change held every kind; it never brings videos or manuals until one is ticked. */
    @Test fun aKeptChoiceBringsVideosAndManualsOnlyOnceTicked() {
        val kept = ScrapeChoice.Choice(MediaKind.entries.toSet(), true)
        val before = ScrapeChoice.effective(kept, extrasChosen = false)
        assertFalse(MediaKind.VIDEO in before.kinds)
        assertFalse(MediaKind.MANUAL in before.kinds)
        assertTrue(MediaKind.BOX in before.kinds)
        assertTrue(before.details)
        assertEquals(kept, ScrapeChoice.effective(kept, extrasChosen = true))
    }

    /** A restored choice is checked whole: a part that is not a kind or the details mark refuses it. */
    @Test fun aRestoredChoiceIsReadOnlyWhenEveryPartIsKnown() {
        assertEquals(ScrapeChoice.Choice(setOf(MediaKind.BOX, MediaKind.SCREENSHOT), true),
            ScrapeChoice.parse("BOX, SCREENSHOT,DETAILS"))
        assertEquals(ScrapeChoice.Choice(emptySet(), false), ScrapeChoice.parse(""))
        assertEquals(null, ScrapeChoice.parse("BOX,yes"))
        assertEquals(null, ScrapeChoice.parse("junk"))
    }

    @Test fun eachKindsTypicalSizeIsItsAverageWhereItWasDownloaded() {
        val root = temp.newFolder("scraped")
        fun game(id: String, vararg files: Pair<String, Int>) = File(root, id).apply {
            mkdirs(); files.forEach { (name, size) -> File(this, name).writeBytes(ByteArray(size)) }
        }
        game("a", "box" to 100, "video" to 9000)
        game("b", "box" to 300, "manual" to 5000, "details.json" to 7)
        game("c")
        val averages = StorageCare.kindAverages(root)
        assertEquals(mapOf(MediaKind.BOX to 200L, MediaKind.VIDEO to 9000L, MediaKind.MANUAL to 5000L), averages)
    }

    @Test fun nothingDownloadedHasNoFigures() {
        assertEquals(emptyMap<MediaKind, Long>(), StorageCare.kindAverages(File(temp.root, "missing")))
    }
}
