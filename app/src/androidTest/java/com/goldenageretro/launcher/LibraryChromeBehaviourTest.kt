/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.ALL
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.ALL_NAME
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.BACK_TO_SEARCH
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.CENTRE_PX
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.CLEAR
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.FAVORITES
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.HOLD_NAME
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.LETTERS_NAME
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.PLATFORMS
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.SEARCH
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.SEARCH_DP
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Library's search, platform pull-down and footer at ordinary text and their owners (baseline 176; INV-44/51/52/
 * 65/166/175/181/307/321/326): on a 360 dp phone each band shares one line exactly when its own measured parts fit
 * and the count-only footer keeps its one line; on a 960 dp screen the search keeps its 38 dp band with A–Z beside the
 * hint, typing and Clear included, and the count stands beneath the platform list; the footer's removed hints, keys,
 * Select and Favorite jobs stay gone (owner 399, 2842c3c6; brought to it by baseline 538); focus alone opens nothing;
 * stacked controls keep their roles, names and press-and-hold voice; the pull-down opens only when pressed; and with
 * twice-size text a scanned library's cards keep a usable, scrollable area. Profiles: 01–04 and 11 P360, 05–09 W960,
 * 10 and 12 F2_360.
 */
@RunWith(AndroidJUnit4::class)
class LibraryChromeBehaviourTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val touch = ThemeResolver.bundled().resolve(emptyMap()).theme.metric(MetricRole.ACTION)

    private fun px(dp: Float) = dp * ui.density.density

    /** Search at ordinary size on a 960 dp screen: whole, fitting one band by its own widths, and sharing it. */
    private fun assertWideSearch() {
        chrome.assertSearchWhole()
        assertTrue("the hint and actions fit one 960 dp band", chrome.searchFitsOneBand())
        chrome.assertSearchOneBand()
    }

    /** Focus alone on the search's box opens no keyboard, voice, page or write, and leaves the search whole. */
    private fun assertFocusAloneOpensNothing() {
        val before = chrome.storeState()
        chrome.keyboardMode()
        try {
            // Entering keyboard mode sends a real D-pad key and may itself take focus before the field lookup.
            chrome.assertNothingDispatched("after focus alone")
            chrome.focusSearchBox()
            // Leaving the page is checked first, so a focus that navigates fails here, not on a vanished field.
            chrome.assertNothingDispatched("after focus alone")
            chrome.assertSearchBoxFocused()
            assertFalse("focus alone opens no keyboard (INV-307)", chrome.keyboardUp())
            assertFalse("focus alone starts no listening", chrome.drawn("Listening… let go to search"))
            assertEquals("focus alone types nothing", "", chrome.typed().first)
            assertEquals("focus alone writes nothing to the library", before, chrome.storeState())
            chrome.assertSearchWhole()
        } finally {
            chrome.restoreTouchMode()
        }
    }

    private fun text(id: Int) = chrome.context.getString(id)

    private fun clickable(label: String) =
        ui.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()

    private fun pressText(label: String) {
        val target = ui.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().first().id
        val control = ui.onNode(SemanticsMatcher(label) { it.id == target })
        control.performScrollTo()
        ui.waitForIdle()
        val revealed = control.fetchSemanticsNode()
        assertTrue("prerequisite: '$label' is wholly revealed before its real touch",
            revealed.boundsInRoot.height >= revealed.size.height - EDGE_PX &&
                revealed.boundsInRoot.width >= revealed.size.width - EDGE_PX)
        control.performClick()
        ui.waitForIdle()
    }

    private fun removeFixtureFolders() = runBlocking {
        val folders = LibraryFolderSelection.open(chrome.context)
        folders.folders().filter { it.name == ScanFixtureProvider.TITLE }.forEach { folders.remove(it.id) }
    }

    /**
     * Grants ScanFixtureProvider's folder through the real system picker and scans it as a person does (the
     * LibraryBrowserTest route). A press answered Busy, while adding the folder still finishes, is pressed again once
     * that scan has ended; no fixed waits.
     */
    private fun scanTheFixture() {
        removeFixtureFolders()
        openGameFolders(ui)
        chrome.await("Add folder") { clickable(text(R.string.add_folder)) }
        // Still BLOCKED on both APIs at DocumentsUI's "Show roots": a failure here records what the device showed and
        // is then thrown unchanged (baseline 176 C2); the picker is not repaired by guessing.
        LibraryPickerDiagnostics.around("choose the fixture folder") {
            FixturePicker(instrumentation).chooseFixtureFolder { pressText(text(R.string.add_folder)) }
        }
        chrome.await("Scan games") { clickable(text(R.string.scan_games)) }
        var status: LibraryScanStatus? = null
        for (attempt in 1..SCAN_TRIES) {
            val before = ScanSession.finished.value?.sequence ?: 0L
            pressText(text(R.string.scan_games))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) FixturePicker(instrumentation).declineIfAsked()
            chrome.await("the scan to end", SCAN_MS) {
                (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value
            }
            status = ScanSession.finished.value?.status
            if (status != LibraryScanStatus.Busy) break
        }
        assertTrue("prerequisite: the fixture scan is published ($status)", status is LibraryScanStatus.Published)
    }

    /** The node's role, name and whether it offers a click. */
    private fun owner(node: SemanticsNode) = Triple(node.config.getOrNull(SemanticsProperties.Role),
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
        node.config.getOrNull(SemanticsActions.OnClick) != null)

    // 01
    @Test fun phoneSearchSharesOneBandOnlyWhenItsPartsFit() {
        chrome.show(Profile.P360)
        chrome.assertSearchWhole()
        if (chrome.searchFitsOneBand()) chrome.assertSearchOneBand() else chrome.assertSearchStacked()
    }

    // 02
    @Test fun phonePlatformSharesOneBandOnlyWhenItsPartsFit() {
        chrome.show(Profile.P360)
        chrome.assertPlatformWhole()
        if (chrome.platformFitsOneBand()) chrome.assertPlatformOneBand() else chrome.assertPlatformStacked()
    }

    // 03 (owner 399, 2842c3c6: the narrow footer keeps only its count; the touch hint and Select left it, Select for a
    // game's options. Baseline 538 replaced the removed hint's place and Select's presence with that contract.)
    @Test fun phoneFooterKeepsItsOneLine() {
        chrome.show(Profile.P360)
        val count = chrome.assertFooterCount()
        assertEquals("the count-only footer keeps its one line", 1, chrome.layout(count).lineCount)
        chrome.assertNoRemovedFooter()
    }

    // 04
    @Test fun phoneTypedWordsStayOneScrollingLine() {
        chrome.show(Profile.P360)
        val stacked = !chrome.searchFitsOneBand()
        chrome.typeWords("z")
        // The field keeps the empty hint's width while typing, so a first letter never raises the actions beside it.
        if (stacked) {
            assertTrue("a first typed letter leaves the actions below the field",
                chrome.top(chrome.lettersButton()) >= chrome.bottom(chrome.field()) - EDGE_PX)
        }
        val words = "z the legend of zelda a link to the past and the four swords adventures"
        chrome.typeWords(words.removePrefix("z"))
        assertEquals("long typed words stay one line in the field", words to 1, chrome.typed())
        chrome.assertWhole(CLEAR)
        chrome.assertRevealed(chrome.field(), "the field")
        chrome.pressClear()
        assertEquals("Clear empties the field", "", chrome.typed().first)
        chrome.assertSearchWhole()
    }

    // 05
    @Test fun wideSearchKeepsItsOneBand() {
        chrome.show(Profile.W960)
        assertWideSearch()
    }

    // 06 (owner 399, 2842c3c6: a wide page has no footer; its count stands beneath the platform list and the controller
    // hints and keys are gone. Baseline 538 replaced the hints' and keys' places beside the count with that contract.)
    @Test fun wideFooterKeepsItsOneLine() {
        chrome.show(Profile.W960)
        val count = chrome.assertFooterCount()
        // The wide sidebar has no "Platforms" title since baseline 1151 (INV-610 as amended, Doug 2026-11-05); the
        // list's top is its one pinned row, Favorites.
        val heading = chrome.label(instrumentation.targetContext.getString(R.string.browser_favorites_row))
        assertTrue("the count stands beneath the platform list", chrome.top(count) >= chrome.bottom(heading) - EDGE_PX)
        // Favorites' words sit inside its row's padding, so the column is where the count overlaps them across.
        assertTrue("the count is in the platform list's column",
            chrome.left(count) < chrome.right(heading) && chrome.right(count) > chrome.left(heading))
        ui.onAllNodes(hasTestTag(BROWSER_GRID)).fetchSemanticsNodes().singleOrNull()?.let { cards ->
            assertTrue("the count is beside the cards, not over them", chrome.right(count) <= chrome.left(cards) + EDGE_PX)
        }
        chrome.assertNoRemovedFooter()
    }

    // 07
    @Test fun wideTypingAndClearKeepTheOneBand() {
        chrome.show(Profile.W960)
        chrome.typeWords("zelda")
        assertEquals("the field holds the typed words in one line", "zelda" to 1, chrome.typed())
        val clear = chrome.clearButton()
        chrome.assertWhole(CLEAR)
        assertEquals("Clear is centred on the field's band", chrome.middle(chrome.field()), chrome.middle(clear),
            CENTRE_PX)
        val letters = chrome.lettersButton()
        assertTrue("A–Z follows Clear on the band", chrome.left(letters) >= chrome.right(clear) - EDGE_PX)
        assertEquals("A–Z is still held to the 38 dp band", px(SEARCH_DP), letters.size.height.toFloat(), EDGE_PX)
        chrome.pressClear()
        assertEquals("Clear empties the field", "", chrome.typed().first)
        assertWideSearch()
    }

    // 08
    @Test fun wideLettersSwitchAndBackToTheOneBand() {
        chrome.show(Profile.W960)
        chrome.pressLetters()
        assertTrue("A–Z turns the search into the letters", chrome.lettersShown() && !chrome.drawn(SEARCH))
        ui.onNode(hasContentDescription(BACK_TO_SEARCH) and hasClickAction()).performClick()
        ui.waitForIdle()
        assertTrue("the magnifier brings the search back", chrome.drawn(SEARCH) && !chrome.lettersShown())
        assertWideSearch()
        chrome.assertNothingDispatched("after the letters and back")
    }

    // 09
    @Test fun wideFocusAloneOpensNothing() {
        chrome.show(Profile.W960)
        assertFocusAloneOpensNothing()
    }

    // 10
    @Test fun stackedControlsKeepTheirRolesNamesAndHold() {
        chrome.show(Profile.F2_360)
        chrome.assertSearchStacked()
        assertEquals("the platform stays one drop-down", 1, chrome.dropdowns())
        assertEquals("A–Z is still the Letters button", Triple(Role.Button, LETTERS_NAME, true),
            owner(chrome.lettersButton()))
        // Voice is press and hold, ended by letting go (INV-321/326): no click can start it without a release.
        assertEquals("Hold Y is still the press-and-hold talk button", Triple(Role.Button, HOLD_NAME, false),
            owner(chrome.talkButton()))
        assertEquals("the pull-down is still one drop-down that opens on a press", Role.DropdownList to true,
            owner(chrome.platformButton()).let { it.first to it.third })
        val field = chrome.field()
        assertTrue("the field still searches from the keyboard's key",
            field.config.getOrNull(SemanticsActions.OnImeAction) != null)
        assertEquals("the field still holds the typed words, none yet", "",
            field.config.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    // 11
    @Test fun phonePullDownOpensOnlyWhenPressedAndClosesOnAChoice() {
        chrome.show(Profile.P360)
        val count = chrome.platformCount(chrome.total())
        chrome.assertWhole(count)
        assertFalse("no pull-down before a press", chrome.drawn(PLATFORMS))
        chrome.pressPlatform()
        chrome.expect("one press opens the pull-down") { chrome.drawn(PLATFORMS) }
        chrome.label(PLATFORMS)
        assertTrue("the pull-down offers Favorites", chrome.drawn(FAVORITES))
        ui.onNode(hasText(ALL) and hasClickAction()).performClick()
        chrome.expect("the pull-down closes on the choice") { !chrome.drawn(PLATFORMS) }
        chrome.assertWhole(ALL_NAME)
        chrome.assertWhole(count)
        chrome.assertNothingDispatched("after choosing All platforms")
    }

    // 12
    @Test fun twiceSizeCardsKeepAUsableArea() {
        chrome.show(Profile.F2_360, scanFixture = true)
        try {
            scanTheFixture()
            ui.onNode(hasText(text(R.string.library)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
            val total = chrome.total()
            chrome.await("the Library shows the scanned library's count") {
                total > 0L && chrome.footerCountNode(total) != null
            }
            val grid = ui.onNodeWithTag(BROWSER_GRID).fetchSemanticsNode()
            assertTrue("the cards have at least a touch target's height: ${grid.size.height} px",
                grid.size.height >= px(touch) - EDGE_PX)
            chrome.assertRevealed(grid, "the cards' area")
            val play = hasContentDescription("Play ", substring = true) and hasClickAction()
            ui.onNodeWithTag(BROWSER_GRID).performScrollToNode(play)
            ui.waitForIdle()
            val top = chrome.top(grid) - EDGE_PX
            val button = ui.onAllNodes(play).fetchSemanticsNodes().first { chrome.top(it) >= top }
            assertTrue("a card's Play scrolls wholly into the cards' area",
                chrome.top(button) >= top && chrome.bottom(button) <= chrome.bottom(grid) + EDGE_PX)
            chrome.assertSearchWhole()
            chrome.assertPlatformWhole()
            chrome.assertFooterCount()
            // Owner 399 (2842c3c6): the footer keeps only its count, with cards shown too; Select is in a game's options.
            chrome.assertNoRemovedFooter()
        } finally {
            removeFixtureFolders()
        }
    }

    private companion object {
        const val SCAN_TRIES = 3
        const val SCAN_MS = 240_000L
    }
}
