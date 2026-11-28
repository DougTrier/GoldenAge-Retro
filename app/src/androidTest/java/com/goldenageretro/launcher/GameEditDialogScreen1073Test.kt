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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * IMP-32.04 (baseline 1073) through the editor itself, with real files in the app's own storage: opening and closing it
 * writes nothing; a typed title is kept with no Save, the line saying so (INV-687); closing keeps a change still
 * waiting; "Use the found title" brings the found one back, so the game has no own title (INV-684).
 */
@RunWith(AndroidJUnit4::class)
class GameEditDialogScreen1073Test {
    @get:Rule val ui = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val uuid = UUID.randomUUID()
    private val gameId = uuid.toString()
    private val game = LibraryGamePreview(uuid, "gc", "Edit check (USA).iso", LibraryTitleSource.UNKNOWN,
        unavailable = false, favorite = null, hidden = null, favoriteRevision = 0, hiddenRevision = 0,
        identityLinkRevision = 0, editable = false)

    @After fun clean() {
        GameEdits.folder(app, gameId).deleteRecursively()
        ScrapedMedia.folder(app, gameId).deleteRecursively()
    }

    private fun text(id: Int) = app.getString(id)

    @Test fun aTypedTitleIsKeptWithNoSaveAndTheFoundOneComesBack() {
        ScrapedMedia(app).saveAcknowledged(gameId, ScrapedGame(null, "Scraped name", "Found words.", null, null, emptyMap()),
            emptyMap(), details = true)
        val open = mutableStateOf(true)
        val drafts = GameEditDrafts()
        ui.setContent { if (open.value) GameEditDialog(theme, game, GameArt.shared(app), drafts, open) {} }
        val title = hasContentDescription(text(R.string.edit1073_title))
        ui.waitUntil(10_000) { ui.onAllNodes(hasText("Scraped name")).fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(1_200)
        ui.waitForIdle()
        assertNull("opening writes nothing", GameEdits(app).media(gameId))
        screenshot("edit1073-open")

        ui.onNode(title).performClick()
        ui.onNode(title).performTextReplacement("My own name")
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text(R.string.edit1073_saved))).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("My own name", GameEdits(app).media(gameId)?.title)
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(text(R.string.edit1073_found_title))).fetchSemanticsNodes().isNotEmpty() }
        screenshot("edit1073-kept")

        // A change still waiting when the window closes is kept then.
        ui.onNode(title).performTextReplacement("Closed quickly")
        ui.onNode(hasText(text(R.string.edit1073_close))).performClick()
        ui.waitForIdle()
        assertFalse(open.value)
        ui.waitUntil(5_000) { GameEdits(app).media(gameId)?.title == "Closed quickly" }

        // Opened again: "Use the found title" means the game has no own title.
        open.value = true
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text(R.string.edit1073_found_title))).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText(text(R.string.edit1073_found_title))).performScrollTo().performClick()
        ui.waitUntil(10_000) { GameEdits(app).media(gameId) == null }
        assertEquals("Scraped name", GameEdits.overlay(GameEdits(app).media(gameId), ScrapedMedia(app).read(gameId))?.title)
    }

    /** The whole screen with the editor on it, kept in the app's cache for the actual-size review (pulled with run-as). */
    private fun screenshot(name: String) {
        ui.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(app.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
