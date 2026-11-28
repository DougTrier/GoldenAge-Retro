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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-793 through the Needs review page itself, on a fixed snapshot (nothing is pressed, so nothing is chosen): every
 * game is its own row with its choices as buttons, the folder's own system first; no step has to be opened first, and
 * setting a whole group is a second choice. Doug, 2026-11-04: "it is giving me file type but forces me to blankey apply
 * instead of doing it a game at a time ... we need simple and something a non techie can do". His own two GameCube
 * playlists are the case.
 */
@RunWith(AndroidJUnit4::class)
class NeedsReviewOneTap1121Test {
    @get:Rule val ui = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val gamecube = NeedsReviewService.System("gamecube", "GameCube")
    private val files = listOf(
        NeedsReviewService.File("review1121-a", "review1121-a", "Resident Evil (USA).m3u", "review1121-root"),
        NeedsReviewService.File("review1121-b", "review1121-b", "Resident Evil 4 (USA).m3u", "review1121-root"))

    private fun group(likely: List<NeedsReviewService.System>) = NeedsReviewService.Group(NeedsReviewService.Kind.Unresolved,
        "review1121-root", "review1121-folder", ".m3u", files, likely, "gc", gamecube)

    @Test fun eachGameIsItsOwnRowWithItsFoldersSystemFirst1121() {
        val review = NeedsReviewService.open(app)
        val likely = review.allSystems().filter { it.platformId in setOf("dreamcast", "playstation", "saturn") }
        val snapshot = NeedsReviewService.Snapshot(listOf(group(likely)), emptyList(), emptyList(), emptyList())
        ui.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Panel(theme) { NeedsReviewPanel(theme, review, null, false, readReview = { NeedsReviewService.Load.Ready(snapshot) }) }
            }
        }
        ui.waitUntil(10_000) { ui.onAllNodes(hasText("Resident Evil (USA)")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("Resident Evil 4 (USA)")).assertExists()
        assertEquals("a GameCube button on each game", 2, ui.onAllNodes(hasText("GameCube")).fetchSemanticsNodes().size)
        assertEquals("Other system on each game", 2,
            ui.onAllNodes(hasText(app.getString(R.string.review1121_other))).fetchSemanticsNodes().size)
        ui.onNode(hasText(app.resources.getQuantityString(R.plurals.review1121_all_same, 2, 2, ".m3u", "gc"))).assertExists()
        // Nothing has to be opened before a game can be set, and nothing asks for the whole group first.
        assertEquals(0, ui.onAllNodes(hasText("Set files one by one")).fetchSemanticsNodes().size)
        assertEquals(0, ui.onAllNodes(hasText(app.getString(R.string.review_choose))).fetchSemanticsNodes().size)
        screenshot("review1121-rows")
    }

    @Test fun theFoldersSystemComesFirstAndTheChoicesStayFew1121() {
        val many = (1..9).map { NeedsReviewService.System("s$it", "System $it") }
        val quick = reviewQuickChoices(group(many))
        assertEquals(gamecube, quick.first())
        assertEquals(REVIEW_QUICK_CHOICES, quick.size)
        // The folder's system is never offered twice.
        assertEquals(1, reviewQuickChoices(group(listOf(gamecube) + many)).count { it == gamecube })
    }

    /**
     * INV-835 (the Thor, 2026-11-05): a `.steam` file fits only Windows PC; in a folder named "pc" it was offered DOS
     * first. A folder hint the file type rules out is left out; one the type does not rule out still comes first.
     */
    @Test fun aFolderHintTheFileTypeRulesOutIsNotOffered1146() {
        val dos = NeedsReviewService.System("dos", "DOS")
        val windows = NeedsReviewService.System("windows", "Windows PC")
        val steamFile = NeedsReviewService.Group(NeedsReviewService.Kind.Unresolved, "review1146-root", "review1146-folder",
            ".steam", listOf(NeedsReviewService.File("g", "d", "Quake III Arena.steam", "review1146-root")), listOf(windows),
            "pc", dos)
        assertEquals(listOf(windows), reviewQuickChoices(steamFile))
        val fits = steamFile.copy(folderSystem = windows)
        assertEquals(listOf(windows), reviewQuickChoices(fits))
        val many = (1..9).map { NeedsReviewService.System("s$it", "System $it") }
        assertEquals("an open type keeps the folder first", gamecube, reviewQuickChoices(group(many)).first())
    }

    /** INV-835: two emulators are said as a list with "and" and the verb for more than one; one keeps "plays". */
    @Test fun theEmulatorsThatPlayASystemReadAsASentence1146() {
        val two = app.resources.getQuantityString(R.plurals.names1123_selected, 2, "Windows PC",
            android.icu.text.ListFormatter.getInstance(java.util.Locale.US).format(listOf("Winlator", "GameNative")))
        assertEquals("Windows PC picked. On this device Winlator and GameNative play it. Test that the game starts, or keep it now.", two)
        val one = app.resources.getQuantityString(R.plurals.names1123_selected, 1, "GameCube",
            android.icu.text.ListFormatter.getInstance(java.util.Locale.US).format(listOf("Dolphin")))
        assertEquals("GameCube picked. On this device Dolphin plays it. Test that the game starts, or keep it now.", one)
    }

    /** INV-805: a file its own contents narrowed is offered only the systems that still fit. */
    @Test fun aNarrowedFileIsOfferedOnlyWhatStillFits1126() {
        val many = (1..9).map { NeedsReviewService.System("s$it", "System $it") }
        val ps = listOf(NeedsReviewService.System("playstation", "PlayStation"), NeedsReviewService.System("playstation-2", "PlayStation 2"))
        val narrowed = NeedsReviewService.File("g", "d", "Disc.chd", "r", fits = ps)
        assertEquals(ps, reviewQuickChoices(group(many), narrowed))
        val plain = NeedsReviewService.File("g2", "d2", "Other.chd", "r")
        assertEquals(reviewQuickChoices(group(many)), reviewQuickChoices(group(many), plain))
    }

    private fun screenshot(name: String) {
        ui.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(app.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
