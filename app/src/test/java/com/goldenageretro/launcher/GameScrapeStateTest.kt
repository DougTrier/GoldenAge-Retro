/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapeOutcome
import com.goldenageretro.launcher.scrape.ScrapedGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, baseline 260 C3: one game's scrape on its view. */
class GameScrapeStateTest {
    private val scrape = GameScrapeState()

    private fun found(title: String = "Star Racer") =
        ScrapeLookup.Found(ScrapedGame("1", title, null, null, null, emptyMap()))

    @Test
    fun aLookupSaysItIsAskingAndHowFarABigFileIsRead() {
        scrape.stopped(ScrapeOutcome.NoFile)
        scrape.lookupStarted()
        assertNull("an older outcome is forgotten", scrape.outcome)
        assertEquals(ScrapeLine.Working(R.string.scrape_asking), scrape.line())
        scrape.reading(40)
        assertEquals(ScrapeLine.Reading(40), scrape.line())
        scrape.reading(100)
        assertEquals("a whole read says asking again", ScrapeLine.Working(R.string.scrape_asking), scrape.line())
    }

    @Test
    fun aFindOpensTheChooserOnlyWhileTheViewOwnsInput() {
        scrape.lookupStarted()
        val first = found()
        assertTrue(scrape.found(first, ownsInput = true))
        assertSame(first, scrape.offer)
        scrape.cancel(first)
        scrape.lookupStarted()
        assertFalse(scrape.found(found(), ownsInput = false))
        assertNull("nothing is put over another window", scrape.offer)
        scrape.idle()
        assertTrue(scrape.setAside)
        assertEquals(ScrapeLine.SetAside, scrape.line())
    }

    @Test
    fun aStoppedLookupShowsItsOutcomeOnceIdle() {
        scrape.lookupStarted()
        scrape.stopped(ScrapeOutcome.NoSystem)
        assertEquals("the step shows while it runs", ScrapeLine.Working(R.string.scrape_asking), scrape.line())
        scrape.idle()
        assertEquals(ScrapeLine.Result(ScrapeOutcome.NoSystem), scrape.line())
        assertNull(scrape.readPercent)
    }

    @Test
    fun aFetchClosesTheChooserAndClearsTheSetAsideNote() {
        scrape.lookupStarted()
        scrape.found(found(), ownsInput = false)
        scrape.idle()
        val offered = found("Kirby")
        scrape.restore(offered)
        scrape.fetchStarted()
        assertNull(scrape.offer)
        assertFalse(scrape.setAside)
        assertEquals(ScrapeLine.Working(R.string.scrape_working), scrape.line())
        val saved = ScrapeOutcome.Saved(files = 2, details = true)
        scrape.fetchDone(saved)
        assertEquals(ScrapeLine.Result(saved), scrape.line())
    }

    @Test
    fun aRunningFetchSeenAgainNeverHidesAnotherStep() {
        scrape.fetchRunning()
        assertEquals(ScrapeLine.Working(R.string.scrape_working), scrape.line())
        scrape.idle()
        scrape.lookupStarted()
        scrape.fetchRunning()
        assertEquals("a lookup under way keeps its own line", ScrapeLine.Working(R.string.scrape_asking), scrape.line())
    }

    @Test
    fun aFetchWithNoResultKeepsTheLastOutcome() {
        scrape.stopped(ScrapeOutcome.NoFile)
        scrape.fetchRunning()
        scrape.fetchDone(null)
        assertNull(scrape.working)
        assertEquals(ScrapeLine.Result(ScrapeOutcome.NoFile), scrape.line())
    }

    @Test
    fun onlyTheChooserStillOfferedCloses() {
        val older = found("Older")
        val newer = found("Newer")
        scrape.restore(newer)
        scrape.cancel(older)
        assertSame("an older chooser's cancel changes nothing", newer, scrape.offer)
        scrape.restore(older)
        assertSame("a rebuild never replaces an open chooser", newer, scrape.offer)
        scrape.cancel(newer)
        assertNull(scrape.offer)
    }
}
