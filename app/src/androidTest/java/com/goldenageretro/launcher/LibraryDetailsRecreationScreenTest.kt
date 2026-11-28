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
import android.view.KeyEvent
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryShelf
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A game's Details view (the game view a card opens) across Android recreating the activity (IMP-07.03;
 * IMPLEMENTATION-BASELINE-511), over LibraryBulkScreenHarness's real scanned library. The fixture's games share their
 * titles across folders, so the game opened is given a scraped title of its own, as LibraryBrowserTest's scrape case
 * does: only that game's view can show it. Opening and restoring Details is never a launch: the app's own launch journal
 * is read before and after.
 */
@RunWith(AndroidJUnit4::class)
class LibraryDetailsRecreationScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val screen = LibraryBulkScreenHarness(ui)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before fun scanTheFixture() = screen.scanTheFixture()

    @After fun cleanUp() = screen.cleanUp()

    private val inView = hasAnyAncestor(isDialog())

    /** The game view is open in front and shows [title]: its own window holds the title and the view's key line. */
    private fun viewShows(title: String): Boolean =
        ui.onAllNodes(hasText(title) and inView).fetchSemanticsNodes().isNotEmpty() &&
            ui.onAllNodes(hasText(screen.text(R.string.view_keys)) and inView).fetchSemanticsNodes().isNotEmpty()

    private fun viewOpen(): Boolean =
        ui.onAllNodes(hasText(screen.text(R.string.view_keys))).fetchSemanticsNodes().isNotEmpty()

    /** The newest record of the app's own launch journal, whatever its state; null when there is none. */
    private fun latestLaunch(): LaunchRecord? = runBlocking { GameLaunches.open(context).latest() }

    private fun picture(): ByteArray = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).let { bitmap ->
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /**
     * INV-21, INV-12, INV-04, INV-18: a card opens its game's Details; Android recreating the activity brings the same
     * game's Details back (not another game's, not the list, not a launch), the page stays the app's own resumed page,
     * nothing is written to the launch journal, and Back still returns to the list.
     */
    @Test fun anOpenGameViewComesBackOnTheSameGameAfterRecreationAndSendsNothing() {
        val game = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }.first()
        val id = game.gameId.toString()
        val sentBefore = latestLaunch()
        try {
            ScrapedMedia(context).save(id, ScrapedGame(null, DETAILS_TITLE, null, null, null, emptyMap()),
                mapOf(MediaKind.BOX to picture()))
            instrumentation.runOnMainSync { GameArt.shared(context).changed(id) }
            // A card's Open is named with its view number and source label since baseline 282 (INV-374).
            val open = LibraryCardNames(context).naming(R.string.browser_open_game, game.title ?: "", DETAILS_TITLE)
            screen.waitFor("$DETAILS_TITLE's card") { ui.onAllNodes(open).fetchSemanticsNodes().isNotEmpty() }
            ui.onAllNodes(open).onFirst().performClick()
            screen.waitFor("$DETAILS_TITLE's game view") { viewShows(DETAILS_TITLE) }
            assertEquals("opening Details sends nothing", sentBefore, latestLaunch())

            val original = ui.activity
            ui.activityRule.scenario.recreate()
            screen.waitFor("the same game's view in the recreated activity", RECREATE_MILLIS) {
                ui.activity !== original && viewShows(DETAILS_TITLE)
            }
            assertEquals("still the app's own page", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
            assertEquals("restoring Details sends nothing", sentBefore, latestLaunch())

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            screen.waitFor("the list again after Back") { !viewOpen() && screen.pageInFront() }
            assertEquals("closing Details sends nothing", sentBefore, latestLaunch())
        } finally {
            if (viewOpen()) instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            File(context.filesDir, "scraped/$id").deleteRecursively()
            instrumentation.runOnMainSync { GameArt.shared(context).changed(id) }
        }
    }

    private companion object {
        const val DETAILS_TITLE = "Recreated Details 511"
        const val RECREATE_MILLIS = 30_000L
    }
}
