/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import android.view.KeyEvent
import android.view.inspector.WindowInspector
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import java.io.File
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline393, INV-44/51/175/166: the actual bundled shell and LibraryBrowser over a uniquely owned fictional
 * store at the legacy handheld's 832x426dp usable size. A search must leave at least 180dp for a complete artwork-led
 * card row, not just expose a clipped title or a count. Real lazy-grid scrolling must reveal further whole cards
 * without altering the query or launching a game. Typed input exercises the same rendered results as heard input;
 * this is layout qualification, not microphone or physical-controller proof. Run only on an adequately sized
 * disposable landscape window with ordinary text. No personal store, scan or recognizer is used.
 */
@RunWith(AndroidJUnit4::class)
class LibrarySearchViewportTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var fixture: GenreEditorFixture? = null
    private val field = hasContentDescription("search")
    // The artwork and fallback buttons both expose this name and the same button role.
    private val clear = hasContentDescription("Clear") and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    @After fun detach() {
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        fixture?.close()
        fixture = null
    }

    private fun search() {
        val owned = GenreEditorFixture()
        fixture = owned
        owned.publishUnified()
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides owned.context, LocalActivityResultRegistryOwner provides ui.activity) {
                val density = LocalDensity.current
                val insets = WindowInsets.safeDrawing
                val width = 832.dp + with(density) { (insets.getLeft(this, androidx.compose.ui.unit.LayoutDirection.Ltr) + insets.getRight(this, androidx.compose.ui.unit.LayoutDirection.Ltr)).toDp() }
                val height = 426.dp + with(density) { (insets.getTop(this) + insets.getBottom(this)).toDp() }
                Box(Modifier.requiredSize(width, height).testTag("search393-window")) {
                    FoundationShell(theme, openHomeSettings = { false })
                }
            }
        } }
        ui.waitUntil(30_000) { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        val window = ui.onNodeWithTag("search393-window").fetchSemanticsNode()
        assertEquals("prerequisite: ordinary text", 1f, ui.density.fontScale, 0.01f)
        assertTrue("prerequisite: the entire handheld test window is visible", window.boundsInRoot.height >= 425f * ui.density.density)
        ui.onNode(field, useUnmergedTree = true).performTextInput("Harbor")
        ui.waitUntil(30_000) { ui.onAllNodes(hasText("9 games found")).fetchSemanticsNodes().size == 1 }
        ui.waitForIdle()
        ui.onNodeWithTag(BROWSER_GRID).performScrollToIndex(0)
        ui.waitForIdle()
    }

    private fun assertArtworkViewport() {
        val window = ui.onNodeWithTag("search393-window").fetchSemanticsNode().boundsInRoot
        val grid = ui.onNodeWithTag(BROWSER_GRID).fetchSemanticsNode().boundsInRoot
        val heightDp = grid.height / ui.density.density
        println("SEARCH393_GEOMETRY window=$window grid=$grid density=${ui.density.density}")
        for (label in listOf("GoldenAge Retro", "Library", "Clear", "9 games found")) {
            println("SEARCH393_LABEL $label " + ui.onAllNodes(hasText(label)).fetchSemanticsNodes().map { it.boundsInRoot })
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(instrumentation.targetContext.filesDir, "search393-layout.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            bitmap.recycle()
        }
        assertTrue("search leaves a substantial artwork-led viewport: $heightDp dp, minimum 180dp", heightDp >= 180f)
        assertTrue("the whole results viewport is inside the handheld window", grid.top >= window.top && grid.bottom <= window.bottom)
        val cards = ui.onAllNodes(hasContentDescription("Open ", substring = true)).fetchSemanticsNodes()
        assertTrue("at least one whole game card is visible", cards.any {
            val bounds = it.boundsInRoot
            bounds.height >= grid.height - 2f && bounds.top >= grid.top - 1f && bounds.bottom <= grid.bottom + 1f
        })
        // Owner399 removes the normal footer; bulk actions remain in their explicit menus/modes.
        for (label in listOf("Favorite jobs", "☐ Select", LibraryChromeHarness.HINTS,
            LibraryChromeHarness.KEYS, LibraryChromeHarness.HINTS_TOUCH)) {
            assertEquals("$label is absent from the normal Library footer", 0,
                ui.onAllNodes(hasText(label)).fetchSemanticsNodes().size)
        }
        val count = ui.onNode(hasText("9 games found")).fetchSemanticsNode().boundsInRoot
        assertTrue("the retained count belongs below the left list, outside the artwork viewport",
            count.right <= grid.left && count.bottom <= grid.bottom && count.top >= grid.top)
        for (label in listOf("Clear")) {
            assertTrue("$label remains wholly visible without shrinking or hiding it",
                ui.onAllNodes(clear).fetchSemanticsNodes().any {
                val bounds = it.boundsInRoot
                bounds.width > 0f && bounds.height > 0f && bounds.left >= window.left && bounds.right <= window.right &&
                    bounds.top >= window.top && bounds.bottom <= window.bottom
            })
        }
    }

    @Test fun searchKeepsACompleteArtworkLedCardRowAtHandheldSize() {
        search()
        assertArtworkViewport()
    }

    @Test fun scrollingResultsRevealsWholeCardsAndKeepsTheQuery() {
        search()
        assertArtworkViewport()
        ui.onNodeWithTag(BROWSER_GRID).performScrollToIndex(4)
        ui.waitForIdle()
        assertArtworkViewport()
        assertEquals("scrolling keeps the exact query", "Harbor", ui.onNode(field, useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        assertEquals("scrolling opens no game view", 0, ui.onAllNodes(hasText("Close")).fetchSemanticsNodes().size)
        println("SEARCH393_VIEWPORT_DP=" + ui.onNodeWithTag(BROWSER_GRID).fetchSemanticsNode().boundsInRoot.height / ui.density.density)
    }

    @Test fun matchingSearchShowsGamesWithoutScopeButtonsOrEmptyPlatformRows() {
        search()
        assertEquals("an unrelated empty platform group does not obscure game matches", 0,
            ui.onAllNodes(hasText("No platforms match this search.")).fetchSemanticsNodes().size)
        assertArtworkViewport()
        for (label in listOf("All", "Games", "Pages", "Settings", "Help", "Platforms", "Show all")) {
            assertEquals("$label is not an extra search-scope button", 0, ui.onAllNodes(hasText(label) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).fetchSemanticsNodes().size)
        }
        assertEquals("search keeps the exact query", "Harbor", ui.onNode(field, useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    @Test fun gameOptionsStillEnterAndLeaveSelectionWithoutTheNormalFooter() {
        search()
        ui.onAllNodes(hasContentDescription("Open ", substring = true)).onFirst().performTouchInput { longClick() }
        ui.waitUntil(30_000) { ui.onAllNodes(hasText("☐ Select")).fetchSemanticsNodes().size == 1 }
        // Compose exposes the dialog before Android hands it input. Owned actions reject
        // clicks during either window transition, so wait for the receiver before each click.
        ui.waitUntil(30_000) {
            ui.runOnUiThread {
                val page = ui.activity.window.decorView
                WindowInspector.getGlobalWindowViews().any { it !== page && it.isShown && it.hasWindowFocus() }
            }
        }
        ui.onNode(hasText("☐ Select")).performClick()
        ui.waitUntil(30_000) { ui.onAllNodes(hasText("Done")).fetchSemanticsNodes().size == 1 }
        assertEquals("selection keeps the current query", "Harbor", ui.onNode(field, useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        ui.waitUntil(30_000) { ui.runOnUiThread { ui.activity.hasWindowFocus() } }
        ui.onNode(hasText("Done")).performClick()
        ui.waitUntil(30_000) { ui.onAllNodes(hasText("Done")).fetchSemanticsNodes().isEmpty() }
        assertArtworkViewport()
        assertEquals("selection never launches a game", 0, ui.onAllNodes(hasText("Close")).fetchSemanticsNodes().size)
    }

    @Test fun favoritesControllerMenuKeepsJobInspectionReachableWithNoMatches() {
        search()
        ui.onNode(field, useUnmergedTree = true).performTextInput("zz399missing")
        ui.waitUntil(30_000) { ui.onAllNodes(hasText("0 games found")).fetchSemanticsNodes().size == 1 }
        val query = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.EditableText)?.text
        val chrome = LibraryChromeHarness(ui)
        chrome.keyboardMode()
        val name = ui.activity.getString(R.string.browser_favorites_row)
        val favorites = (hasText(name) or hasContentDescription(name, substring = true)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        ui.onNode(favorites).performSemanticsAction(SemanticsActions.RequestFocus) { request ->
            assertTrue("Favorites grants controller focus", request())
        }
        ui.waitForIdle()
        assertTrue(ui.onNode(favorites).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true)
        chrome.key(KeyEvent.KEYCODE_BUTTON_SELECT)
        ui.waitUntil(30_000) { ui.onAllNodes(hasText("Favorite jobs")).fetchSemanticsNodes().size == 1 }
        chrome.key(KeyEvent.KEYCODE_BACK)
        ui.waitUntil(30_000) { ui.onAllNodes(hasText("Favorite jobs")).fetchSemanticsNodes().isEmpty() }
        assertEquals("job inspection keeps the exact no-match query", query, ui.onNode(field, useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        chrome.restoreTouchMode()
        assertEquals("job inspection never launches a game", 0, ui.onAllNodes(hasText("Close")).fetchSemanticsNodes().size)
    }

    @Test fun clearSearchReturnsToGamesWithoutAddingScopeControls() {
        search()
        ui.onNode(clear).performClick()
        ui.waitUntil(30_000) {
            ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode().config
                .getOrNull(SemanticsProperties.EditableText)?.text.orEmpty().isEmpty()
        }
        assertEquals("Clear removes only the search words", "", ui.onNode(field, useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        assertEquals(0, ui.onAllNodes(hasText("Show all")).fetchSemanticsNodes().size)
    }
}
