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
import android.graphics.BitmapFactory
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameMedia
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.launcher.scrape.ScreenScraperSystems
import java.net.URL
import kotlinx.coroutines.launch
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.scrape.ScreenScraperClient
import com.goldenageretro.launcher.scrape.ScreenScraperCredentials
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T26 (INV-26).
/**
 * IMP-09.06, INV-199: ScreenScraper against the real service (no recorded answers). Needs a build made with the developer
 * credentials in local.properties and a device with a network.
 */
@RunWith(AndroidJUnit4::class)
class ScreenScraperTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** As the app does when it starts: the client sends nothing until it can keep a host's pause (baseline 519). */
    @Before fun configure() = ScreenScraperClient.configure(context)

    /** ScreenScraper accepts the build's developer credentials: one real request. */
    @Test fun theBuiltInDeveloperCredentialsAreAccepted() {
        assumeTrue("this build has no ScreenScraper credentials", ScreenScraperCredentials.available)
        val answer = ScreenScraperClient.infrastructure()
        assertTrue("ScreenScraper refused or could not be reached: $answer", answer is ScraperResult.Ok)
    }

    /** A user name ScreenScraper does not know is a refused login, never an account. */
    @Test fun anUnknownLoginIsRefused() {
        assumeTrue("this build has no ScreenScraper credentials", ScreenScraperCredentials.available)
        val answer = ScreenScraperClient.account("goldenage-no-such-user-0928", "not-a-password")
        assertEquals(ScraperResult.WrongLogin, answer)
    }

    /** One game by its file name: ScreenScraper's answer carries its box art, which downloads as a picture (IMP-09.06). */
    @Test fun oneGameIsFoundAndItsBoxDownloads() {
        assumeTrue("this build has no ScreenScraper credentials", ScreenScraperCredentials.available)
        val answer = ScreenScraperClient.game(null, ScreenScraperSystems.of("psp")!!, "Tekken 6 (USA).cso", null)
        assertTrue("not found: $answer", answer is ScraperResult.Ok)
        val game = (answer as ScraperResult.Ok).value
        assertEquals("Tekken 6", game.title)
        val box = game.media[MediaKind.BOX]?.url
        assertTrue("no box art", box != null && ScreenScraperClient.mediaHost(URL(box)))
        val bytes = ScreenScraperClient.download(box!!)
        assertTrue("the box art is not a picture", bytes != null && BitmapFactory.decodeByteArray(bytes, 0, bytes.size) != null)
    }

    /**
     * Doug 2026-09-28, after Mario Golf: "what about videos and manuals?". ScreenScraper's video and manual are offered with
     * their sizes, and the manual downloads as a PDF the manual reader can open.
     */
    @Test fun videoAndManualAreOfferedWithTheirSizes() {
        assumeTrue("this build has no ScreenScraper credentials", ScreenScraperCredentials.available)
        val answer = ScreenScraperClient.game(null, ScreenScraperSystems.of("nintendo-64")!!, "Mario Golf (USA).z64", null)
        assertTrue("not found: $answer", answer is ScraperResult.Ok)
        val media = (answer as ScraperResult.Ok).value.media
        val video = media[MediaKind.VIDEO]
        val manual = media[MediaKind.MANUAL]
        assertTrue("no video with a size: $video", video != null && (video.size ?: 0) > 0)
        assertTrue("no manual with a size: $manual", manual != null && (manual.size ?: 0) > 0)
        val pdf = ScreenScraperClient.download(manual!!.url)
        assertTrue("the manual is not a PDF", pdf != null && String(pdf, 0, 4, Charsets.ISO_8859_1) == "%PDF")
    }

    /**
     * INV-203 (found on the Odin 2026-09-28): a card load that was cancelled because the card changed is passed on as a
     * cancellation, never turned into an empty card that could overwrite the newer load's picture.
     */
    @Test fun aCancelledCardLoadIsNeverAnEmptyCard() {
        // What the load hands back to the card's producer: nothing at all when it was cancelled. A load can finish on
        // its I/O thread before cancel() runs, and a finished load rightly hands its card (October 15, 2026: that race
        // failed this case twice), so each attempt counts only when the load really ended cancelled; fresh ids keep
        // the art cache out of it.
        var cancelled = 0
        repeat(ATTEMPTS) { attempt ->
            var handed: com.goldenageretro.launcher.art.GameCardArt? = null
            val load = kotlinx.coroutines.runBlocking {
                val load = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    handed = GameArt.shared(context).cardOrEmpty("cancelled-load-0928-$attempt", 100)
                }
                load.cancel()
                load.join()
                load
            }
            if (load.isCancelled && handed == null) cancelled++
            else if (load.isCancelled) fail("a cancelled load handed the card $handed")
        }
        assertTrue("prerequisite: a load was still running when it was cancelled ($cancelled of $ATTEMPTS)", cancelled > 0)
    }

    /** The chooser starts from what the user last chose, kept on the device; the first time everything is chosen. */
    /**
     * The choice is remembered as made; videos and manuals count only while their switch is on (IMP-26.02, off by
     * default), so both states are checked and the person's own setting is put back (baseline 1100).
     */
    @Test fun theScrapeChoiceIsRemembered() {
        val file = File(context.filesDir, "scrape-choice")
        val extras = setOf(MediaKind.VIDEO, MediaKind.MANUAL)
        val before = com.goldenageretro.launcher.scrape.MediaExtras.on(context)
        file.delete()
        try {
            assertTrue(com.goldenageretro.launcher.scrape.MediaExtras.set(context, false))
            val choice = com.goldenageretro.launcher.scrape.ScrapeChoice(context)
            assertEquals("everything but the extras while they are off", MediaKind.entries.toSet() - extras, choice.read().kinds)
            assertTrue(choice.read().details)
            assertTrue(choice.save(com.goldenageretro.launcher.scrape.ScrapeChoice.Choice(setOf(MediaKind.BOX, MediaKind.MANUAL), false)))
            val off = com.goldenageretro.launcher.scrape.ScrapeChoice(context).read()
            assertEquals("a manual is never asked for while extras are off", setOf(MediaKind.BOX), off.kinds)
            assertFalse(off.details)
            assertTrue(com.goldenageretro.launcher.scrape.MediaExtras.set(context, true))
            assertEquals("the remembered choice, manual included, once they are on", setOf(MediaKind.BOX, MediaKind.MANUAL),
                com.goldenageretro.launcher.scrape.ScrapeChoice(context).read().kinds)
        } finally {
            com.goldenageretro.launcher.scrape.MediaExtras.set(context, before)
            file.delete()
        }
    }

    /** A game ScreenScraper does not know is NotFound, never another game's art. */
    /** IMP-09.11 against the real service: a game's checksums find it under a file name ScreenScraper has never seen. */
    @Test fun aGameIsFoundByItsChecksumsUnderAnyName() {
        assumeTrue("this build has no ScreenScraper credentials", ScreenScraperCredentials.available)
        val adventureIsland = com.goldenageretro.launcher.scrape.Fingerprint(131_072, "64F4FA44", "d67e58bf5f39d5fb073fed85c3d9bede",
            "4a61945c1e3a37301748314777835c0e122a67e6")
        val answer = ScreenScraperClient.game(null, ScreenScraperSystems.of("gameboy")!!, "goldenage renamed 0929.gb", null, adventureIsland)
        assertTrue("$answer", answer is ScraperResult.Ok)
        assertTrue((answer as ScraperResult.Ok).value.title.orEmpty(), answer.value.title.orEmpty().contains("Adventure Island"))
    }

    /**
     * Checksums the database does not have (an edited or unusual dump) still find the game by its name in one request:
     * ScreenScraper falls back to the name itself (found 2026-09-29: a second request by name was never needed).
     */
    @Test fun checksumsTheDatabaseLacksFallBackToTheName() {
        assumeTrue("this build has no ScreenScraper credentials", ScreenScraperCredentials.available)
        val unknown = com.goldenageretro.launcher.scrape.Fingerprint(131_072, "00000000", "0".repeat(32), "0".repeat(40))
        val answer = com.goldenageretro.launcher.scrape.OneGameScrape.find(null, ScreenScraperSystems.of("gameboy")!!,
            "Adventure Island (USA, Europe).gb", 131_072, unknown)
        assertTrue("$answer", answer is ScraperResult.Ok)
        assertTrue((answer as ScraperResult.Ok).value.title.orEmpty().contains("Adventure Island"))
    }

    @Test fun anUnknownGameIsNotFound() {
        assumeTrue("this build has no ScreenScraper credentials", ScreenScraperCredentials.available)
        assertEquals(ScraperResult.NotFound,
            ScreenScraperClient.game(null, ScreenScraperSystems.of("psp")!!, "goldenage no such game 0928.cso", 1234L))
    }

    /** INV-49, INV-199: media URLs carry the credentials, so only HTTPS on ScreenScraper's own hosts is ever fetched. */
    @Test fun mediaIsFetchedOnlyFromScreenScraper() {
        assertTrue(ScreenScraperClient.mediaHost(URL("https://neoclone.screenscraper.fr/api2/mediaJeu.php")))
        assertFalse(ScreenScraperClient.mediaHost(URL("http://neoclone.screenscraper.fr/api2/mediaJeu.php")))
        assertFalse(ScreenScraperClient.mediaHost(URL("https://screenscraper.fr.example.com/x.png")))
        assertFalse(ScreenScraperClient.mediaHost(URL("https://evilscreenscraper.fr/x.png")))
        assertNull(ScreenScraperClient.download("https://example.com/x.png"))
    }

    /** INV-200: scraped media is kept in Goldenage's own storage, and the user's own media always comes first. */
    @Test fun scrapedMediaOnlyFillsWhatTheUsersLacks() {
        val store = ScrapedMedia(context)
        val game = ScrapedGame("1", "Scraped title", "Scraped text", "2006", "Scraped publisher", emptyMap())
        val png = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).let { bitmap ->
            java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        assertEquals(2, store.save("test-scrape-0928", game, mapOf(MediaKind.BOX to png, MediaKind.SCREENSHOT to png)))
        val scraped = store.read("test-scrape-0928")!!
        assertTrue("scraped media left Goldenage's storage",
            scraped.kinds.values.all { it.path!!.startsWith(context.filesDir.absolutePath) })
        val users = GameMedia("User title", null, null, null, image = android.net.Uri.parse("content://user/box.png"),
            kinds = mapOf(MediaKind.BOX to android.net.Uri.parse("content://user/box.png")))
        val shown = GameArt.merged(users, scraped)!!
        assertEquals("User title", shown.title)
        assertEquals("Scraped text", shown.description)
        assertEquals("content://user/box.png", shown.kinds[MediaKind.BOX].toString())
        assertEquals("content://user/box.png", shown.image.toString())
        assertEquals(scraped.kinds[MediaKind.SCREENSHOT], shown.kinds[MediaKind.SCREENSHOT])
        File(context.filesDir, "scraped/test-scrape-0928").deleteRecursively()
    }

    /** The login is kept only encrypted: the file never holds the password, and Sign out removes it. */
    @Test fun theLoginIsKeptEncryptedAndForgotten() = kotlinx.coroutines.runBlocking {
        val f = ScraperLoginFixture()
        try {
        val password = "test-only-canary-5d1f"
        ScraperLoginFixture.ok(f.login.save(f.observe(), "tester", password))
        val kept = f.observe()
        assertEquals("tester", kept.user)
        assertEquals(password, ScraperLoginFixture.ok(f.login.use(kept) { it.password }))
        assertFalse("the saved login must not name its values", kept.toString().contains(password))
        // Inspect only this exact synthetic namespace, including the ordinary DB and ciphertext.
        f.root.walkTopDown().filter { it.isFile }.forEach { file ->
            val bytes = file.readBytes()
            assertFalse("password readable in synthetic storage", String(bytes, Charsets.ISO_8859_1).contains(password))
            assertFalse("user readable in ordinary storage", String(bytes, Charsets.ISO_8859_1).contains("tester"))
        }
        ScraperLoginFixture.ok(f.login.forget(kept))
        assertFalse(f.file.exists())
        assertFalse(f.observe().signedIn)
        } finally { f.finish() }
    }

    private companion object {
        /** Tries at catching a card load still running when it is cancelled. */
        const val ATTEMPTS = 20
    }
}
