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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onRoot
import androidx.compose.foundation.layout.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.appearance.LookParts955
import com.goldenageretro.launcher.appearance.LookScope955
import com.goldenageretro.launcher.appearance.Scanlines
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.theme.BuiltInLooks
import com.goldenageretro.theme.LibraryView
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Baseline 1075, IMP-32.05 and IMP-32.07, through the cells and looks themselves: a grid's and a carousel's cells keep one
 * fixed size whatever their picture, and a view change keeps the place (INV-690, INV-691); a cell is pressed and held as a
 * list card is; a view is a look value a shared look carries (INV-690); every built-in look is offered and draws (INV-693).
 */
@RunWith(AndroidJUnit4::class)
class LibraryViews1075ScreenTest {
    @get:Rule val ui = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = ThemeResolver.bundled()
    private val theme = resolver.resolve(emptyMap()).theme
    private val games = (1..60).map { n ->
        LibraryGamePreview(UUID.randomUUID(), "gamecube", "View Check $n (USA).iso", LibraryTitleSource.UNKNOWN,
            unavailable = false, favorite = n % 7 == 0, hidden = null, favoriteRevision = 0, hiddenRevision = 0,
            identityLinkRevision = 0, editable = false)
    }

    @Test fun gridAndCarouselCellsKeepOneSizeAndAViewChangeKeepsThePlace() {
        val state = LazyGridState()
        val layout = mutableStateOf(LibraryView.GRID)
        val opened = mutableListOf<String>()
        val held = mutableListOf<String>()
        ui.setContent {
            Box(Modifier.fillMaxSize()) {
                val cells: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit = {
                    itemsIndexed(games, key = { _, g -> g.gameId.toString() }) { index, game ->
                        CoverCell(theme, game, GameArt.shared(app), CoverStyle.Flat, index + 1L, layout.value,
                            Modifier.coverCellSize(layout.value),
                            primary = false, onOptions = { held += game.title.orEmpty() }, onOpen = { opened += game.title.orEmpty() })
                    }
                }
                if (layout.value == LibraryView.CAROUSEL) androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                    LazyHorizontalGrid(GridCells.Fixed(1), Modifier.align(androidx.compose.ui.Alignment.Center)
                        .height(carouselHeight(maxWidth, maxHeight)), state = state, content = cells)
                } else LazyVerticalGrid(GridCells.Adaptive(GRID_CELL_MIN), state = state, content = cells)
            }
        }
        ui.waitForIdle()
        val sizes = (0 until 6).map { ui.onNode(hasContentDescription("View Check ${it + 1} (", substring = true)).fetchSemanticsNode().size }
        assertEquals("every grid cell is the same size", 1, sizes.toSet().size)
        assertEquals(COVER_CELL_ASPECT, sizes.first().width.toFloat() / sizes.first().height, 0.02f)
        screenshot("views1075-grid")

        ui.onNode(hasContentDescription("View Check 1 (", substring = true)).performClick()
        ui.onNode(hasContentDescription("View Check 2 (", substring = true)).performTouchInput { longClick() }
        ui.waitForIdle()
        assertEquals(listOf("View Check 1 (USA).iso"), opened)
        assertEquals(listOf("View Check 2 (USA).iso"), held)

        ui.runOnIdle { kotlinx.coroutines.runBlocking { state.scrollToItem(30) } }
        ui.waitForIdle()
        layout.value = LibraryView.CAROUSEL
        ui.waitForIdle()
        assertEquals("the place carries over to the carousel", 30, state.firstVisibleItemIndex)
        val carousel = (30 until 33).map { ui.onNode(hasContentDescription("View Check ${it + 1} (", substring = true)).fetchSemanticsNode().size }
        assertEquals("every carousel cell is the same size", 1, carousel.toSet().size)
        assertTrue("covers beside the focused one show", carousel.first().width * 2 < ui.onRoot().fetchSemanticsNode().size.width)
        screenshot("views1075-carousel")
    }

    @Test fun aViewIsALookValueThatASharedLookCarries() {
        Appearance.load(app)
        val key = ThemeResolver.viewKey("gamecube")
        val look = Look(mapOf(key to "carousel", ThemeResolver.viewKey(null) to "grid"), emptyMap())
        assertEquals(LibraryView.CAROUSEL, Appearance.theme(theme, look).view("gamecube"))
        assertEquals(LibraryView.GRID, Appearance.theme(theme, look).view("nintendo-3ds"))
        assertTrue("views are in the shareable catalog", key in LookParts955.supported && "view.default" in LookParts955.supported)
        assertEquals(mapOf(key to "carousel"), LookParts955.select(look, LookScope955(setOf(key))).overrides)
        assertTrue(resolver.resolve(look.overrides).rejectedKeys.isEmpty())
    }

    @Test fun everyBuiltInLookIsOfferedAndTheCrtLookDrawsScanlines() {
        val looks = BuiltInLooks.all()
        assertEquals(BuiltInLooks.IDS, looks.map { it.id })
        for (builtIn in looks) assertTrue(builtIn.id, resolver.resolve(builtIn.overrides).rejectedKeys.isEmpty())
        val crt = resolver.resolve(looks.first { it.id == "crt-phosphor" }.overrides).theme
        val plain = mutableStateOf(true)
        ui.setContent {
            Box(Modifier.fillMaxSize().background(crt.ink(com.goldenageretro.theme.ColorRole.BACKGROUND))) {
                if (!plain.value) LazyVerticalGrid(GridCells.Adaptive(GRID_CELL_MIN)) {
                    itemsIndexed(games.take(12)) { index, game ->
                        CoverCell(crt, game, GameArt.shared(app), CoverStyle.Flat, index + 1L, LibraryView.GRID,
                            Modifier.coverCellSize(LibraryView.GRID), primary = false, onOptions = {}, onOpen = {})
                    }
                }
                Scanlines(crt)
            }
        }
        ui.waitForIdle()
        // Over a plain background, three rows in a row are never all alike: one of them is a scanline.
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        assertTrue("a screenshot", shot != null)
        val y = shot!!.height / 2
        val columns = (0 until shot.width step 37).toList()
        val striped = columns.count { x -> (0 until 3).map { luminance(shot.getPixel(x, y + it)) }.toSet().size > 1 }
        assertTrue("scanlines drawn across the screen ($striped of ${columns.size})", striped >= columns.size * 0.9)
        plain.value = false
        screenshot("views1075-crt")
    }

    private fun luminance(color: Int): Int = (color shr 16 and 255) + (color shr 8 and 255) + (color and 255)

    private fun screenshot(name: String) {
        ui.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(app.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
