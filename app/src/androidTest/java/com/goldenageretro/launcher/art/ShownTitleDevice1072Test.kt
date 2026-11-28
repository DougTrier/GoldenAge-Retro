/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.GameTitles
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * INV-683 (baseline 1072), on real files in the app's own storage: the identified name is the shown title where nothing
 * else named the game; ScreenScraper's title comes before it and the person's own before both; the card keeps the
 * file's own region and language brackets; a title with a line break is refused.
 */
@RunWith(AndroidJUnit4::class)
class ShownTitleDevice1072Test {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val gameId = "shown1072-" + UUID.randomUUID()

    @After fun clean() { ScrapedMedia.folder(app, gameId).deleteRecursively() }

    @Test fun theIdentifiedNameComesAfterTheScrapeAndThePersonsOwn() {
        val media = ScrapedMedia(app)
        assertEquals(true, media.saveIdentified(gameId, "Animal Crossing - New Leaf"))
        assertEquals("Animal Crossing - New Leaf", media.read(gameId)?.title)
        val card = GameTitles.release("Animal Crossing - New Leaf (Europe).3ds", media.read(gameId)?.title)
        assertEquals("Animal Crossing - New Leaf", card.title)
        assertEquals("Europe", card.qualifiers)

        val user = GameMedia("My own name", null, null, null, null)
        assertEquals("My own name", GameArt.merged(user, media.read(gameId))?.title)

        media.saveAcknowledged(gameId, ScrapedGame(null, "Tobidase Doubutsu no Mori plus", null, null, null, emptyMap()),
            emptyMap(), details = true)
        assertEquals("ScreenScraper's title comes first", "Tobidase Doubutsu no Mori plus", media.read(gameId)?.title)
        assertEquals("My own name", GameArt.merged(user, media.read(gameId))?.title)
    }

    @Test fun aTitleWithALineBreakOrNothingInItIsRefused() {
        val media = ScrapedMedia(app)
        assertFalse(media.saveIdentified(gameId, "Two\nlines"))
        assertFalse(media.saveIdentified(gameId, "   "))
        assertFalse(media.saveIdentified(gameId, null))
        assertEquals(null, media.read(gameId)?.title)
    }
}
