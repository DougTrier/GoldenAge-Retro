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
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.BatchState
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.security.CredentialResult
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-777: with Genres from ScreenScraper on, a bulk run fetches only the genre for a game that already has art but no
 * genre, leaving its art as it is; with it off, or once the game has a genre, the game is skipped as before. Found on the
 * Thor, 2026-11-03 (Doug: "why are we stil seeing Unknown Genre"): 27,343 scraped games had art and no genres, and a run
 * skipped every one. Real app workers, admitted SQL and media files; only the service answer is synthetic.
 */
@RunWith(AndroidJUnit4::class)
class GenreFill1112Test {
    private val fixture = ScraperGenreImportFixture()
    private val oldFactory = BatchScrape.scraperFactory
    private val oldAccount = BatchScrape.accountRead
    private val oldArt = BatchScrape.artFactory
    private val lookups = AtomicInteger()

    /** The genres ScreenScraper's synthetic answer carries; null is an answer with no genres at all. */
    private var answerGenres: List<Int>? = listOf(2884)
    /** When true, the lookup stops as it does for a game with no system ScreenScraper knows. */
    private var noSystem = false

    @Before fun bind() {
        BatchScrape.artFactory = { GameArt(it) }
        BatchScrape.accountRead = { _, _ -> com.goldenageretro.launcher.scrape.ScraperResult.Ok(null) }
        BatchScrape.scraperFactory = { context, login, observed, requested ->
            OneGameScrape(context, login, fixture.importer(), lookupStage = { _, _ ->
                if (noSystem) ScrapeLookup.Stopped(com.goldenageretro.launcher.scrape.ScrapeOutcome.NoSystem)
                else { lookups.incrementAndGet(); ScrapeLookup.Found(fixture.answer(answerGenres)) }
            }, expected = observed, requestStarted = requested)
        }
    }

    @After fun cleanup() = runBlocking {
        BatchScrape.stop(); withTimeout(30_000) { BatchScrape.awaitStopped() }
        BatchScrape.accountRead = oldAccount
        BatchScrape.scraperFactory = oldFactory; BatchScrape.artFactory = oldArt; BatchScrape.dismiss()
        fixture.close()
    }

    private val art = byteArrayOf(7, 7, 7)

    /** Every fixture game already has its own box picture, as a scraped library does. */
    private fun everyGameHasArt(): List<File> = fixture.games.map { game ->
        File(File(File(fixture.context.filesDir, "scraped"), game.gameId.toString()), "box").also {
            assertTrue(it.parentFile!!.isDirectory || it.parentFile!!.mkdirs()); it.writeBytes(art)
        }
    }

    private suspend fun usableLogin(): ScraperLogin {
        val login = ScraperLogin(fixture.context)
        val read = login.observe()
        val problem = (read as? CredentialResult.Failure)?.reason ?: (read as? CredentialResult.Success)?.value?.problem
        assertTrue("Owned vault precondition failed: $problem", read is CredentialResult.Success && problem == null)
        return login
    }

    private suspend fun run(name: String, details: Boolean = true) {
        assertTrue(BatchScrape.start(fixture.context, name, fixture.games, ScrapeChoice.Choice(setOf(MediaKind.BOX), details),
            usableLogin()))
        withTimeout(30_000) { BatchScrape.awaitStopped() }
    }

    @Test fun aGameWithArtButNoGenreGetsOnlyItsGenre1112() = runBlocking {
        fixture.enable()
        val boxes = everyGameHasArt()
        run("Genre fill1112")
        val done = checkNotNull(BatchScrape.progress.value)
        assertEquals(BatchState.FINISHED, done.state)
        assertEquals(fixture.games.size, done.saved)
        assertEquals(fixture.games.size, lookups.get())
        fixture.games.indices.forEach { assertEquals(setOf("racing"), fixture.observed(it)?.genreIds?.toSet()) }
        boxes.forEach { assertArrayEquals("its own art is left as it was", art, it.readBytes()) }
        fixture.games.indices.forEach { assertTrue("no details written", !fixture.details(it).exists()) }
        // Once they have a genre, the next run skips them and asks nothing.
        BatchScrape.dismiss()
        run("Genre fill again1112")
        val again = checkNotNull(BatchScrape.progress.value)
        assertEquals(fixture.games.size, again.skipped)
        assertEquals(fixture.games.size, lookups.get())
    }

    /** A bulk run keeps the last single-game choice and has no chooser; with Details off it still fills genres. */
    @Test fun theFillDoesNotWaitOnDetails1114() = runBlocking {
        fixture.enable()
        val boxes = everyGameHasArt()
        run("Genre fill without details1114", details = false)
        val done = checkNotNull(BatchScrape.progress.value)
        assertEquals(fixture.games.size, done.saved)
        fixture.games.indices.forEach { assertEquals(setOf("racing"), fixture.observed(it)?.genreIds?.toSet()) }
        boxes.forEach { assertArrayEquals(art, it.readBytes()) }
        fixture.games.indices.forEach { assertTrue("no details written", !fixture.details(it).exists()) }
    }

    /**
     * INV-781: ScreenScraper has no genre for these games (none at all, then only a genre the table leaves unmapped).
     * That is an answer, not a failure: each counts as skipped, the tally says so, and the next run does not ask again.
     * Found on the Thor, 2026-11-04: 542 of 614 games read "Could not be read".
     */
    @Test fun noUsableGenreIsAnAnswerAndIsNotAskedAgain1115() = runBlocking {
        fixture.enable()
        everyGameHasArt()
        answerGenres = null
        run("No genre1115")
        val done = checkNotNull(BatchScrape.progress.value)
        assertEquals(0, done.failed)
        assertEquals(fixture.games.size, done.skipped)
        assertEquals(fixture.games.size, done.genresNone)
        assertEquals(fixture.games.size, lookups.get())
        fixture.games.indices.forEach { assertNull("nothing stored as a genre", fixture.observed(it)) }
        BatchScrape.dismiss()
        answerGenres = listOf(39) // "Various": reviewed and deliberately unmapped.
        run("No genre again1115")
        val again = checkNotNull(BatchScrape.progress.value)
        assertEquals(fixture.games.size, again.skipped)
        assertEquals("not asked again", fixture.games.size, lookups.get())
    }

    /**
     * INV-783: a game with no system ScreenScraper knows is skipped and counted, never a "Could not be read" failure.
     * Found on the Thor, 2026-11-04: 680 games with no system assigned read "Could not be read" on every run.
     */
    @Test fun aGameWithNoSystemIsSkippedAndCounted1116() = runBlocking {
        noSystem = true
        run("No system1116")
        val done = checkNotNull(BatchScrape.progress.value)
        assertEquals(0, done.failed)
        assertEquals(fixture.games.size, done.skipped)
        assertEquals(fixture.games.size, done.needsSystem)
        assertEquals("nothing asked", 0, lookups.get())
    }

    @Test fun withGenresOffAGameWithArtIsSkippedAsBefore1112() = runBlocking {
        everyGameHasArt()
        run("Genres off1112")
        val done = checkNotNull(BatchScrape.progress.value)
        assertEquals(fixture.games.size, done.skipped)
        assertEquals(0, lookups.get())
        fixture.games.indices.forEach { assertNull(fixture.observed(it)) }
    }
}
