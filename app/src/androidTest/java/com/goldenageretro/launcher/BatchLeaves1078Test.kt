/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.catalog.CatalogRelease
import com.goldenageretro.launcher.catalog.LibraryMatcher
import com.goldenageretro.launcher.catalog.MatchState
import com.goldenageretro.launcher.controls.ControlsGuidance
import com.goldenageretro.launcher.controls.GuideVersion
import com.goldenageretro.launcher.scrape.ArtSource
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * Batch 2 (docs/evidence/BATCH-CLOSE-2026-11-01.md), each leaf's own behaviour on the device with its real code:
 * Discover's match states (IMP-18.02), Controls for this game's guidance (IMP-26.08) and free art kept and used on the
 * device (IMP-32.02). Fixture previews are this test's own; nothing is mocked.
 */
@RunWith(AndroidJUnit4::class)
class BatchLeaves1078Test {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val ids = mutableListOf<String>()

    @After fun clean() { ids.forEach { ScrapedMedia.folder(app, it).deleteRecursively() } }

    private fun game(platform: String?, title: String, unavailable: Boolean = false) = LibraryGamePreview(UUID.randomUUID(),
        platform, title, LibraryTitleSource.SOURCE_LABEL, unavailable, false, false, 0, 0, 0, true)

    /** IMP-18.02: In Library, Storage offline, Uncertain and Not in Library, never a guess across platforms. */
    @Test fun discoverMatchStatesAreHonestAndNeverCrossPlatforms() {
        val matcher = LibraryMatcher(listOf(game("snes", "Super Mario World (USA)"), game("snes", "Chrono Trigger", unavailable = true),
            game("snes", "Final Fantasy III"), game("mega-drive", "Sonic the Hedgehog"), game(null, "No System Yet")))
        fun state(title: String) = matcher.match("snes", CatalogRelease("Q1", title, 1991, emptyList())).first
        assertEquals(MatchState.InLibrary, state("Super Mario World"))
        assertEquals(MatchState.StorageOffline, state("Chrono Trigger"))
        assertEquals("a near title is uncertain, never absent", MatchState.Uncertain, state("Final Fantasy III Special Edition"))
        assertEquals("another platform's game never counts", MatchState.NotInLibrary, state("Sonic the Hedgehog"))
        assertEquals(MatchState.NotInLibrary, state("No System Yet"))
        assertEquals("a short title never claims a near match", MatchState.NotInLibrary, state("Fin"))
        assertEquals("brackets and punctuation never decide", MatchState.InLibrary, state("SUPER MARIO WORLD!!"))
    }

    /** IMP-26.08: the bundled guidance is read on the device; a guide is "checked" only for the very version checked. */
    @Test fun controlsGuidanceSaysCheckedOnlyForTheVersionChecked() {
        val guide = ControlsGuidance.guide(app, "org.ppsspp.ppsspp")
        assertNotNull("PPSSPP's guidance ships", guide)
        assertEquals(guide, ControlsGuidance.guide(app, "org.ppsspp.ppssppgold"))
        assertNull("an unknown package has no guidance", ControlsGuidance.guide(app, "com.example.not.an.emulator"))
        assertNull("not installed here", ControlsGuidance.installedVersion(app, "org.ppsspp.ppsspp"))
        assertTrue("never checked when the emulator is absent",
            ControlsGuidance.version(guide!!, null) is GuideVersion.NotChecked)
        val checked = guide.copy(checkedVersion = "1.17.1")
        assertEquals(GuideVersion.Checked("1.17.1"), ControlsGuidance.version(checked, "1.17.1"))
        assertTrue("another version is not checked", ControlsGuidance.version(checked, "1.18") is GuideVersion.NotChecked)
        assertTrue("no kit is offered for a model nobody tested", ControlsGuidance.kits(app, "org.ppsspp.ppsspp").isEmpty())
    }

    /** IMP-32.02: free art is kept on the device and read with no network; it never replaces the picture chosen. */
    @Test fun freeArtIsKeptLocallyAndNeverReplacesTheChosenPicture() {
        val id = UUID.randomUUID().toString().also { ids += it }
        val media = ScrapedMedia(app)
        val none = ScrapedGame(null, null, null, null, null, emptyMap())
        val folder = ScrapedMedia.folder(app, id)
        val scraped = png(Color.RED)
        val free = png(Color.GREEN)
        val later = png(Color.BLUE)
        media.saveAcknowledged(id, none, mapOf(MediaKind.BOX to scraped), details = false, source = ArtSource.SCREENSCRAPER)
        media.saveAcknowledged(id, none, mapOf(MediaKind.BOX to free), details = false, source = ArtSource.LIBRETRO)
        assertEquals("free art shows, read from the device's own storage", ArtSource.LIBRETRO, media.sources(id, MediaKind.BOX).first)
        assertEquals("file", media.read(id)?.kinds?.get(MediaKind.BOX)?.scheme)
        assertArrayEquals(free, File(folder, "box").readBytes())
        assertArrayEquals("the scraped picture is kept beside it", scraped, File(folder, "box.screenscraper").readBytes())
        assertTrue("the person chooses the scraped one", media.choose(id, MediaKind.BOX, ArtSource.SCREENSCRAPER))
        media.saveAcknowledged(id, none, mapOf(MediaKind.BOX to later), details = false, source = ArtSource.LIBRETRO)
        assertArrayEquals("the chosen picture stays shown", scraped, File(folder, "box").readBytes())
        assertArrayEquals("new free art waits beside it", later, File(folder, "box.libretro").readBytes())
        assertEquals(ArtSource.SCREENSCRAPER, media.sources(id, MediaKind.BOX).first)
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(40, 56, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); bitmap.recycle() }.toByteArray()
    }
}
