/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.accessibilityservice.AccessibilityService
import android.net.Uri
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import java.text.NumberFormat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 545: owner397 replacements for the LibraryFilterReturnDisplayTest cases that need a chosen platform or the
 * generated fixture games (302 RETURN, 320, 326). Where the originals read the filter line and its Show all, these read
 * the chosen platform where it was chosen (the compact selector's label, or the sidebar row's selected emphasis against
 * an unchosen row), the words in the field with its one Clear, and All platforms as the view's own reset. Every other
 * observation and bound is the original's: the same activity and task, foreground and window focus, Details window and
 * its two exits, exact fixture UUID/release/card index and view number, focus and nonzero viewport restored without any
 * scroll or focus request after return, durable counts and the launch journal.
 *
 * The library is the device's own, read only, exactly as the originals used it (Root-prepared generated documents for
 * the Details and focus cases); or, with Root's `owned_fixture` authority on the owned API 37 emulator, the generated
 * ScanFixtureProvider library prepared and released by [LibraryFilter397Fixture]. The display case also needs Root's
 * `goldenageDisplayOverride` authority. The owned Hidden case temporarily hides and restores one generated game;
 * personal data stays read-only. Nothing here plays, favorites or saves a game; the original class stays.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFilterFixtureReturn397Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val page = LibraryFilter397Harness(ui, chrome)
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation
    private var releaseLibrary: (() -> Unit)? = null

    @After fun restore() {
        try { page.release() } finally { releaseLibrary?.invoke() }
    }

    /** The library this case reads: Root's generated fixture when Root passed its authority, else the device's own. */
    private fun library(hiddenForRecovery: Boolean = false) {
        page.keepAwake()
        page.ready()
        val fixture = LibraryFilter397Fixture(ui, chrome, FIXTURE_AUTHORITY)
        releaseLibrary = fixture::release
        fixture.prepare(hiddenForRecovery)
        page.ready()
    }

    /**
     * Replaces platformFilterHiddenRecoveryAndShowAllSurviveAnExternalSettingsActivityAndBack: a chosen platform survives
     * an actual external Settings activity and Back to the same activity and task, Hidden recovery stays in reach, and
     * All platforms then leaves the platform.
     */
    @Test fun platformAndHiddenRecoverySurviveAnExternalSettingsActivityAndAllPlatformsLeavesIt() {
        library(hiddenForRecovery = true)
        val platform = choosePlatformWithGames()
        val before = page.identity()
        page.leaveForSettingsAndComeBack()
        assertEquals("Back returned to the same activity in the same task", before, page.identity())
        page.chosen(platform)
        assertEquals("owner397 removed the extra Show all control", 0, page.showAlls())
        page.assertHiddenRecoveryInReach()
        page.choose(page.allLabel)
        page.chosen(page.allLabel)
        assertFalse("All platforms leaves $platform", page.chosenNow(platform))
    }

    /**
     * Replaces platformFilterSurvivesNarrowWideNarrowOnAnAuthorizedEmulator: a chosen platform is still visibly chosen
     * wide and narrow again after an actual display change, and All platforms then leaves it.
     */
    @Test fun platformSurvivesNarrowWideNarrowAndAllPlatformsStillLeavesIt() {
        val display = LibraryFilter397Display(ui, chrome, page, DISPLAY_AUTHORITY)
        display.assertAuthorized()
        library()
        display.withOverride { narrow, wide ->
            display.resize(narrow, wide = false)
            val platform = choosePlatformWithGames()
            val first = display.width()
            display.resize(wide, wide = true)
            val widened = display.width()
            assertTrue("the display grew wider: $first -> $widened", widened.first > first.first && widened.second > first.second)
            page.chosen(platform)
            assertEquals("wide: owner397 removed the extra Show all control", 0, page.showAlls())
            display.resize(narrow, wide = false)
            assertEquals("narrow again, as it began", first, display.width())
            page.chosen(platform)
            page.choose(page.allLabel)
            page.chosen(page.allLabel)
            assertFalse("All platforms leaves $platform", page.chosenNow(platform))
        }
    }

    // Baseline 320: the two Details exits, its real Close control and system Back, from the card of the exact generated
    // fixture document (ScanFixtureProvider scan-fixture/System 1/Game 0.gbc, canonical platform gameboy-color), found by
    // one bounded catalog page and its own launch source, and its card by the shipped grid's own key-to-index mapping and
    // that card's view number. Nothing is played, favorited, hidden, scanned or saved.

    @Test fun platformAndWordsSurviveTheFixtureDetailsClosedByItsCloseControl(): Unit = fixtureDetailsExit("its Close control") {
        val close = hasContentDescription(chrome.context.getString(R.string.view_close)) and hasAnyAncestor(isDialog())
        val closes = ui.onAllNodes(close).fetchSemanticsNodes()
        assertEquals("one Close control in the Details window", 1, closes.size)
        chrome.press({ closes.single() }, "the Details Close control")
    }

    @Test fun platformAndWordsSurviveTheFixtureDetailsLeftBySystemBack(): Unit = fixtureDetailsExit("system Back") {
        assertTrue("one system Back is accepted", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    // Baseline 326: exact game focus and nonzero viewport restoration across Activity recreation and Settings tab/Back,
    // with gameboy-color chosen and "Game" typed; System 1 / Game 1.gbc bound to its exact current UUID and release.
    // After recreation or Settings/Back, UI state is observed only (no scroll, reveal, or focus reapplication).

    @Test fun exactGameFocusAndNonzeroViewportSurviveActivityRecreation() {
        val before = prepareFocusAnchor()
        ui.activityRule.scenario.recreate()
        page.settle("after activity recreation")
        assertRestoredFocusAnchor(before, recreated = true)
    }

    @Test fun exactGameFocusAndNonzeroViewportSurviveSettingsTabAndBack() {
        val before = prepareFocusAnchor()
        page.pressTab(R.string.settings)
        chrome.expect("the Settings tab is shown and selected while Library has left") {
            page.composed {
                page.tabSelected(R.string.settings) && !page.tabSelected(R.string.library) &&
                    ui.onAllNodes(page.field, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
        }
        assertEquals("Settings is in the same activity and task", before.identity, page.identity())
        chrome.expect("Goldenage stays resumed in front with window focus on Settings") {
            page.foreground() == page.ours && page.composed { chrome.resumed() && page.windowFocused() }
        }
        assertTrue("one system Back is accepted", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        page.settle("after returning from Settings")
        chrome.expect("the Library tab is current again and Settings has left") {
            page.tabSelected(R.string.library) && !page.tabSelected(R.string.settings)
        }
        assertRestoredFocusAnchor(before, recreated = false)
    }

    // The chosen platform.

    /**
     * The first platform the store has games for, chosen through the Library's own platform list by an ordinary press;
     * its name. All platforms is first required to be the chosen view, and the list's All row to carry the store's
     * whole count, the positive readiness observation the original used. The row is scrolled into the list's own view.
     */
    private fun choosePlatformWithGames(): String {
        val shelf = runBlocking { LibraryShelf.open(chrome.context).platforms() }
        val entry = shelf.second.firstOrNull { it.games > 0 }
        assertTrue("prerequisite: this device's library has a platform with games to select ($shelf)", entry != null)
        val name = checkNotNull(entry).platformId?.let(SearchLibrary::systemName)
            ?: chrome.context.getString(R.string.browser_no_system)
        page.chosen(page.allLabel)
        if (page.compact()) chrome.pressPlatform()
        chrome.await("the page's own platform read lists All with the store's ${shelf.first} games") {
            page.composed {
                ui.onAllNodes(hasText(page.allLabel) and hasClickAction() and
                    hasText(NumberFormat.getIntegerInstance().format(shelf.first))).fetchSemanticsNodes().size == 1
            }
        }
        val row = page.rowMatcher(name)
        ui.onNode(page.platformList()).performScrollToNode(row)
        ui.waitForIdle()
        chrome.await("exactly one selectable '$name' row in the platform list") {
            ui.onAllNodes(row).fetchSemanticsNodes().size == 1
        }
        val node = ui.onAllNodes(row).fetchSemanticsNodes().single()
        chrome.press({ node }, "the $name platform row")
        page.settle("after choosing $name")
        page.chosen(name)
        return name
    }

    /** The chosen [platform] and exactly [words] in the field with its one Clear, and no Show all. */
    private fun assertFilter(platform: String, words: String) {
        page.chosen(platform)
        assertEquals("the field holds exactly '$words'", words, page.text())
        assertEquals("the field's one Clear", 1, page.clears())
        assertEquals("owner397 removed the extra Show all control", 0, page.showAlls())
    }

    // The Details exits (baseline 320), unchanged but for the filter observation.

    /**
     * The exact generated fixture game: its grid key (its UUID), its source label and the release the card and Details
     * present now (the source label's own name and qualifiers, with the current media title when there is one).
     */
    private class DetailsFixture(val key: String, val sourceTitle: String, val release: ReleaseLabel, val detailsTitle: String)

    /** The fixture's actual card: its node, its index in the shipped grid and the view number its name carries. */
    private class FixtureCard(val node: SemanticsNode, val index: Int, val ordinal: Long)

    /**
     * Chooses the fixture's platform and types its exact title through the shipped controls, proves the filter and the
     * fixture's own card, opens Details by that card, positively observes the actual Details window over the same
     * resumed activity, then leaves by [leave] ([exit]) and requires the same session, filter, card and stored state.
     */
    private fun fixtureDetailsExit(exit: String, leave: () -> Unit) {
        library()
        assertEquals("the case starts with no typed words", "", page.text())
        val before = page.identity()
        val stored = chrome.storeState()
        val launched = page.latestLaunch()
        val fixture = gameFixture(DETAILS_LABEL, DETAILS_WORDS, DETAILS_DOCUMENT)
        val platform = choosePlatformWithGames()
        assertEquals("the platform chosen is the fixture's own", SearchLibrary.systemName(FIXTURE_PLATFORM), platform)
        chrome.typeWords(DETAILS_WORDS)
        chrome.await("the field holds exactly the fixture's title") { page.text() == DETAILS_WORDS }
        page.settle("after typing the fixture's title")
        assertFilter(platform, DETAILS_WORDS)
        val card = fixtureCard(fixture)
        assertTrue("no window is over the Library before Details", ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
        val shown = chrome.reveal(card.node)
        chrome.press({ shown }, "the fixture's own card")
        val inDetails = hasAnyAncestor(isDialog())
        val line = listOfNotNull(platform, GameTitles.split(fixture.sourceTitle).second).joinToString(" · ")
        chrome.expect("the actual Details window shows the fixture's current title and system") {
            ui.onAllNodes(isDialog()).fetchSemanticsNodes().size == 1 &&
                ui.onAllNodes(hasText(fixture.detailsTitle) and inDetails, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodes(hasText(line) and inDetails, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        // The Details window holds input: the activity stays resumed beneath it while its own window has lost focus.
        chrome.expect("Details holds input over the same resumed activity") {
            page.foreground() == page.ours && page.composed { chrome.resumed() && !page.windowFocused() }
        }
        assertEquals("Details is over the same activity and task", before, page.identity())
        assertEquals("opening Details recorded or changed no launch", launched, page.latestLaunch())
        leave()
        chrome.expect("Details has left by $exit") { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        page.settle("after leaving Details by $exit")
        assertEquals("the same activity in the same task after Details", before, page.identity())
        chrome.expect("Goldenage is resumed in front with window focus on the Library") {
            page.foreground() == page.ours && page.composed { chrome.resumed() && page.windowFocused() }
        }
        assertFilter(platform, DETAILS_WORDS)
        assertEquals("the same current release after Details", fixture.release, release(fixture.key, fixture.sourceTitle))
        val after = fixtureCard(fixture)
        assertEquals("the same card at the same place in the grid after Details", card.index to card.ordinal,
            after.index to after.ordinal)
        assertEquals("no durable game, favorite or hidden count changed", stored, chrome.storeState())
        assertEquals("no launch was recorded or changed", launched, page.latestLaunch())
    }

    /**
     * One generated fixture game, read only and bounded: exactly one firstAtPlatform page of the fixture's platform from
     * its letter (a genuine Page, at most its fixed preview bound, closed in finally), its exact-title candidates (at
     * most [SOURCE_READS]), and of those exactly one whose own launch source is Ready at the generated provider's
     * authority, [document] and platform. Anything missing, ambiguous or out of bound fails as a prerequisite.
     */
    private fun gameFixture(label: String, title: String, document: String): DetailsFixture = runBlocking {
        val catalog = LibraryBrowseCatalog.open(chrome.context)
        val candidates = try {
            val first = catalog.firstAtPlatform(FIXTURE_PLATFORM, FIXTURE_LETTER)
            assertTrue("prerequisite: one genuine $FIXTURE_PLATFORM page from $FIXTURE_LETTER ($first)",
                first is LibraryBrowseView.Page && first.letterFound)
            val games = (first as LibraryBrowseView.Page).games
            assertTrue("prerequisite: the page keeps its fixed bound (${games.size})", games.size <= PAGE_PREVIEWS)
            games.filter { GameTitles.clean(it.title.orEmpty()) == title }
        } finally {
            catalog.close()
        }
        assertTrue("prerequisite: 1 to $SOURCE_READS exact-title candidates on the page (${candidates.size})",
            candidates.size in 1..SOURCE_READS)
        val launches = GameLaunches.open(chrome.context)
        val exact = candidates.filter { preview ->
            val source = launches.source(preview.gameId.toString())
            source is LaunchSource.Ready && Uri.parse(source.treeUri).authority == ScanFixtureProvider.AUTHORITY &&
                source.documentId == document && source.platformId == FIXTURE_PLATFORM
        }
        assertEquals("prerequisite: exactly one candidate is the generated document $document", 1, exact.size)
        val game = exact.single()
        val sourceTitle = game.title.orEmpty()
        assertEquals("prerequisite: the fixture's source label", label, GameTitles.release(sourceTitle).sourceLabel)
        assertTrue("prerequisite: the fixture is a visible, available $FIXTURE_PLATFORM game ($game)",
            game.platformId == FIXTURE_PLATFORM && game.hidden != true && !game.unavailable)
        val key = game.gameId.toString()
        val media = GameArt.shared(chrome.context).cardOrEmpty(key, ART_WIDTH).media?.title
        DetailsFixture(key, sourceTitle, GameTitles.release(sourceTitle, media), media ?: GameTitles.split(sourceTitle).first)
    }

    /** The release the card presents now for [key]: its source label with this UUID's current media title, if any. */
    private fun release(key: String, sourceTitle: String): ReleaseLabel = runBlocking {
        GameTitles.release(sourceTitle, GameArt.shared(chrome.context).cardOrEmpty(key, ART_WIDTH).media?.title)
    }

    /** The shipped grid's own index for item [key], or null while no single grid is composed. */
    private fun gridIndex(key: Any): Int? = ui.onAllNodes(hasTestTag(BROWSER_GRID)).fetchSemanticsNodes().singleOrNull()
        ?.config?.getOrNull(SemanticsProperties.IndexForKey)?.invoke(key)

    /** The view number the card at grid [index] carries: its place after any leading header row. */
    private fun ordinal(index: Int): Long {
        val header = checkNotNull(gridIndex(GAMES_HEADER)) { "the shipped grid" }
        val ordinal = (index - (if (header >= 0) header + 1 else 0) + 1).toLong()
        assertTrue("the fixture's card follows any leading rows (index $index, header $header)", ordinal >= 1L)
        return ordinal
    }

    /**
     * The fixture's actual card: the grid's own index for its UUID key, brought into view by the grid's own scroll; the
     * view number its card carries; and exactly one clickable card whose name is that number with its current release.
     */
    private fun fixtureCard(fixture: DetailsFixture): FixtureCard {
        chrome.await("the shipped grid lists the fixture's own game") { page.composed { (gridIndex(fixture.key) ?: -1) >= 0 } }
        ui.onNode(hasTestTag(BROWSER_GRID)).performScrollToKey(fixture.key)
        ui.waitForIdle()
        val index = checkNotNull(gridIndex(fixture.key)) { "the shipped grid" }
        val ordinal = ordinal(index)
        val name = chrome.context.getString(R.string.browser_open_game, selectionName(fixture.release, ordinal))
        val cards = ui.onAllNodes(hasContentDescription(name) and hasClickAction()).fetchSemanticsNodes()
        assertEquals("exactly one card is the fixture's, by the grid's own key and its view number ('$name')", 1, cards.size)
        return FixtureCard(cards.single(), index, ordinal)
    }

    /** The card's numbered selection name for [label], composed from the same resources the card uses. */
    private fun selectionName(label: ReleaseLabel, ordinal: Long): String {
        val context = chrome.context
        val qualifiers = label.qualifiers
        val description = when {
            !qualifiers.isNullOrBlank() && label.sourceLabel.isNotBlank() && label.sourceLabel != label.title ->
                context.getString(R.string.release282_selection_full, label.title, qualifiers, label.sourceLabel)
            !qualifiers.isNullOrBlank() -> context.getString(R.string.release282_selection_qualifiers, label.title, qualifiers)
            label.sourceLabel.isNotBlank() && label.sourceLabel != label.title ->
                context.getString(R.string.release282_selection_source, label.title, label.sourceLabel)
            else -> label.title
        }
        return context.getString(R.string.release282_selection_numbered, ordinal, description)
    }

    // The focus anchor (baseline 326), unchanged but for the filter observation.

    /**
     * Captured state before the transition: target fixture, card index, ordinal, description, bounds, nonzero scroll,
     * platform/words, activity identity, durable counts and launch journal.
     */
    private class FocusAnchorState(
        val fixture: DetailsFixture,
        val cardIndex: Int,
        val cardName: String,
        val cardBounds: Rect,
        val scrollValue: Float,
        val scrollMax: Float,
        val platform: String,
        val identity: Pair<Int, Int>,
        val storeState: Triple<Long, Long, Long>,
        val latestLaunch: Pair<Any?, Any?>?,
    )

    /** Reads the scroll position and range from the shipped grid's SemanticsProperties.VerticalScrollAxisRange. */
    private fun gridScroll(): Pair<Float, Float> {
        val node = ui.onNode(hasTestTag(BROWSER_GRID)).fetchSemanticsNode()
        val range = node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("prerequisite: BROWSER_GRID has VerticalScrollAxisRange", range != null)
        return checkNotNull(range).value() to range.maxValue()
    }

    /** [block], whose assertion failure carries [state] as read at that moment. */
    private fun diagnosed(state: () -> String, block: () -> Unit) {
        try { block() } catch (failure: AssertionError) { throw AssertionError("${failure.message}; ${state()}", failure) }
    }

    /**
     * Binds the exact target fixture document (System 1/Game 1.gbc), chooses its platform and types "Game", awaits the
     * target key in the grid and a positive scroll range, scrolls the target card into a nonzero viewport, gives it
     * keyboard focus through its own RequestFocus action, and captures all pre-departure state.
     */
    private fun prepareFocusAnchor(): FocusAnchorState {
        library()
        assertEquals("the case starts with no typed words", "", page.text())
        val beforeIdentity = page.identity()
        val stored = chrome.storeState()
        val launched = page.latestLaunch()
        val fixture = gameFixture(FOCUS_LABEL, FOCUS_TARGET_TITLE, FOCUS_DOCUMENT)
        val platform = choosePlatformWithGames()
        assertEquals("the platform chosen is the fixture's own", SearchLibrary.systemName(FIXTURE_PLATFORM), platform)
        chrome.typeWords(FOCUS_WORDS)
        chrome.await("the field holds exactly the search words '$FOCUS_WORDS'") { page.text() == FOCUS_WORDS }
        page.settle("after typing the search words")
        assertFilter(platform, FOCUS_WORDS)
        chrome.await("the shipped grid lists the target fixture game") { page.composed { (gridIndex(fixture.key) ?: -1) >= 0 } }
        val index = checkNotNull(gridIndex(fixture.key)) { "the shipped grid" }
        val cardName = chrome.context.getString(R.string.browser_open_game, selectionName(fixture.release, ordinal(index)))
        diagnosed({ "grid index=$index key=${fixture.key} scroll=${runCatching { gridScroll() }.getOrNull()}" }) {
            chrome.await("filtered grid can scroll") {
                page.composed { runCatching { gridScroll() }.getOrNull()?.let { it.second > 0f } == true }
            }
        }
        ui.onNode(hasTestTag(BROWSER_GRID)).performScrollToKey(fixture.key)
        ui.waitForIdle()
        chrome.keyboardMode()
        val cardMatcher = hasContentDescription(cardName) and hasClickAction()
        chrome.await("target card is composed in the grid") { ui.onAllNodes(cardMatcher).fetchSemanticsNodes().size == 1 }
        ui.onNode(cardMatcher).performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        val targetNode = ui.onAllNodes(cardMatcher).fetchSemanticsNodes().single()
        assertEquals("prerequisite: exactly the target card has keyboard focus", true,
            targetNode.config.getOrNull(SemanticsProperties.Focused))
        assertTrue("prerequisite: activity is resumed and has window focus", chrome.resumed() && page.windowFocused())
        assertFilter(platform, FOCUS_WORDS)
        val departureScroll = gridScroll()
        assertTrue("prerequisite: nonzero scroll axis value after focus (${departureScroll.first})", departureScroll.first > 0f)
        val departureBounds = targetNode.boundsInRoot
        assertTrue("prerequisite: target card has positive dimensions (${departureBounds.width}x${departureBounds.height})",
            departureBounds.width > 0f && departureBounds.height > 0f)
        val departureIdentity = page.identity()
        assertEquals("departure activity identity unchanged during focus preparation", beforeIdentity, departureIdentity)
        return FocusAnchorState(fixture, index, cardName, departureBounds, departureScroll.first, departureScroll.second,
            platform, departureIdentity, stored, launched)
    }

    /**
     * Post-return/post-recreation observation ONLY: the same query/platform/target/release/focus/anchor, the correct
     * Activity/task/foreground/window focus, unchanged durable counts and latest launch. No scroll, focus request, reveal
     * or focus reapplication.
     */
    private fun assertRestoredFocusAnchor(before: FocusAnchorState, recreated: Boolean) {
        val currentIdentity = page.identity()
        if (recreated) {
            assertEquals("recreation keeps the same Android task", before.identity.first, currentIdentity.first)
            assertNotEquals("recreation creates a new Activity instance", before.identity.second, currentIdentity.second)
        } else {
            assertEquals("the same activity instance and task", before.identity, currentIdentity)
        }
        assertEquals("Goldenage is the foreground package", page.ours, page.foreground())
        chrome.expect("Goldenage is resumed with window focus on the restored Library") {
            page.foreground() == page.ours && page.composed { chrome.resumed() && page.windowFocused() }
        }
        assertTrue("Library tab is selected", page.tabSelected(R.string.library))
        assertTrue("Settings tab is not selected", !page.tabSelected(R.string.settings))
        assertTrue("Manual tab is not selected", !page.tabSelected(R.string.manual))
        assertFilter(before.platform, FOCUS_WORDS)
        assertEquals("the same current release after return", before.fixture.release,
            release(before.fixture.key, before.fixture.sourceTitle))
        diagnosed({ restoredState(before) }) {
            chrome.await("restored grid lists the target key and can scroll") {
                page.composed {
                    (gridIndex(before.fixture.key) ?: -1) >= 0 && runCatching { gridScroll() }.getOrNull()?.let { it.second > 0f } == true
                }
            }
        }
        diagnosed({ restoredState(before) }) {
            val restoredScroll = gridScroll()
            assertEquals("scroll axis value restored within tolerance", before.scrollValue, restoredScroll.first, SCROLL_TOLERANCE)
            assertEquals("scroll max value restored within tolerance", before.scrollMax, restoredScroll.second, SCROLL_TOLERANCE)
            assertEquals("grid index for target key is unchanged", before.cardIndex, checkNotNull(gridIndex(before.fixture.key)))
            val afterCards = ui.onAllNodes(hasContentDescription(before.cardName) and hasClickAction()).fetchSemanticsNodes()
            assertEquals("exactly one card matches the fixture description ('${before.cardName}')", 1, afterCards.size)
            val afterCard = afterCards.single()
            assertEquals("the target card retains keyboard focus without re-requesting", true,
                afterCard.config.getOrNull(SemanticsProperties.Focused))
            val afterBounds = afterCard.boundsInRoot
            assertEquals("card bounds left restored within tolerance", before.cardBounds.left, afterBounds.left, GEOMETRY_TOLERANCE_PX)
            assertEquals("card bounds top restored within tolerance", before.cardBounds.top, afterBounds.top, GEOMETRY_TOLERANCE_PX)
            assertEquals("card bounds width restored within tolerance", before.cardBounds.width, afterBounds.width, GEOMETRY_TOLERANCE_PX)
            assertEquals("card bounds height restored within tolerance", before.cardBounds.height, afterBounds.height, GEOMETRY_TOLERANCE_PX)
        }
        assertEquals("no durable game, favorite or hidden count changed", before.storeState, chrome.storeState())
        assertEquals("no launch was recorded or changed", before.latestLaunch, page.latestLaunch())
    }

    /** Bounded diagnostic of restored grid state for lookup or assertion failure. */
    private fun restoredState(before: FocusAnchorState): String {
        val keyIndex = runCatching { gridIndex(before.fixture.key) }.getOrNull()
        val scroll = runCatching { gridScroll() }.getOrNull()
        val cards = runCatching {
            ui.onAllNodes(hasContentDescription(before.cardName) and hasClickAction()).fetchSemanticsNodes()
        }.getOrNull().orEmpty()
        val focused = cards.singleOrNull()?.config?.getOrNull(SemanticsProperties.Focused)
        val bounds = cards.singleOrNull()?.boundsInRoot
        return "targetKey=${before.fixture.key} keyIndex=$keyIndex scroll=$scroll cardsFound=${cards.size} " +
            "focused=$focused bounds=$bounds task=${runCatching { page.identity() }.getOrNull()} " +
            "route=Library(${runCatching { page.tabSelected(R.string.library) }.getOrNull()})/" +
            "Settings(${runCatching { page.tabSelected(R.string.settings) }.getOrNull()})"
    }

    private companion object {
        /** Root's exact runner arguments for these cases: `-e owned_fixture` and `-e goldenageDisplayOverride`. */
        const val FIXTURE_AUTHORITY = "baseline545-api37"
        const val DISPLAY_AUTHORITY = "avd"
        /** The generated fixture's canonical platform and the letter its titles start with. */
        const val FIXTURE_PLATFORM = "gameboy-color"
        const val FIXTURE_LETTER = "G"
        /** Baseline 320's exact generated document, label and words. */
        const val DETAILS_WORDS = "Game 0"
        const val DETAILS_LABEL = "Game 0.gbc"
        const val DETAILS_DOCUMENT = ScanFixtureProvider.ROOT + "/System 1/Game 0.gbc"
        /** Baseline 326's exact generated document, label, title and words. */
        const val FOCUS_WORDS = "Game"
        const val FOCUS_TARGET_TITLE = "Game 1"
        const val FOCUS_LABEL = "Game 1.gbc"
        const val FOCUS_DOCUMENT = ScanFixtureProvider.ROOT + "/System 1/Game 1.gbc"
        /** The catalog page's existing fixed bound and the most exact-title candidates whose source may be read. */
        const val PAGE_PREVIEWS = 48
        const val SOURCE_READS = 10
        /** The bounded width the media title is read at (the Details view's own card width). */
        const val ART_WIDTH = 480
        /** The shipped grid's key for the games header that follows lookup rows in a combined grid. */
        const val GAMES_HEADER = "games:header"
        /** Tolerance for scroll axis value comparison in SemanticsProperties.VerticalScrollAxisRange. */
        const val SCROLL_TOLERANCE = 0.00001f
        /** Tolerance for on-screen pixel geometry bounds. */
        const val GEOMETRY_TOLERANCE_PX = 1f
    }
}
