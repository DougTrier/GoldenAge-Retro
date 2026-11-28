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
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.BatchState
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.storage.StorageCare
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-529 (baseline 611): a scrape of many games checks the room before each game and, on a device without it, stops with
 * the device-full state before anything is fetched. A full device is stood in by the run's room check; nothing on the
 * device is filled. The game is one of [ScraperGenreImportFixture]'s published games in its own store (baseline 1094: a
 * game the library does not hold ends the run as INPUT_UNAVAILABLE before the room is ever asked), so nothing of the
 * player's is read or written.
 */
@RunWith(AndroidJUnit4::class)
class BatchScrapeLowSpaceTest {
    private val fixture = ScraperGenreImportFixture(gameCount = 1)
    private val oldAccount = BatchScrape.accountRead

    @After fun putBack() = runBlocking {
        BatchScrape.roomFor = StorageCare::roomFor
        BatchScrape.accountRead = oldAccount
        BatchScrape.stop()
        withTimeout(30_000) { BatchScrape.awaitStopped() }
        BatchScrape.dismiss()
        fixture.close()
    }

    private fun runOne(): com.goldenageretro.launcher.scrape.BatchProgress {
        assertTrue("prerequisite: no other run", !BatchScrape.running)
        assertTrue(BatchScrape.start(fixture.context, "room check", fixture.games,
            ScrapeChoice.Choice(setOf(MediaKind.BOX), details = false)))
        val deadline = System.currentTimeMillis() + 30_000
        while (BatchScrape.running) {
            check(System.currentTimeMillis() < deadline) { "the run never ended" }
            Thread.sleep(100)
        }
        return checkNotNull(BatchScrape.progress.value)
    }

    @Test fun aRunWithoutRoomStopsBeforeFetchingAnything() {
        BatchScrape.accountRead = { _, _ -> com.goldenageretro.launcher.scrape.ScraperResult.Ok(null) }
        var asked = 0
        BatchScrape.roomFor = { _, _ -> asked++; false }
        val ended = runOne()
        // An account the run could not use ends it earlier, for its own reason; that is not this case.
        if (ended.state in setOf(BatchState.LOGIN_REFUSED, BatchState.CREDENTIALS_UNAVAILABLE, BatchState.WAITING)) {
            org.junit.Assume.assumeTrue("prerequisite: a usable or absent ScreenScraper account (" + ended.state + ")", false)
        }
        assertEquals(BatchState.LOW_SPACE, ended.state)
        assertEquals("the room was asked before the game", 1, asked)
        assertEquals("nothing saved", 0, ended.saved)
        assertEquals("nothing requested for the game", 0, ended.requests)
    }
}
