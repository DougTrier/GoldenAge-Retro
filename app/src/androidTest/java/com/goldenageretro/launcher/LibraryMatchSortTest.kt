/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchInterpreter
import com.goldenageretro.persistence.SearchMatcher
import java.text.Collator
import java.text.NumberFormat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A game query's Title A–Z sort and Restore ranking on the real Library (IMPLEMENTATION-BASELINE-255, 507; INV-04,
 * INV-117, INV-124, INV-128, INV-129, INV-166, INV-210): ScanFixtureProvider's 1,000 generated cartridges, granted
 * through the system picker and scanned as a user does, exactly as LibraryBrowserTest prepares them. The sort is started
 * with the controller's R1, so the typed words stay in the search field in view throughout. The expected match count is
 * the store's own games run through the same search, never a constant; card order is read from each card's accessible
 * name (its view number and release, baseline 282). Nothing here favorites, hides or launches a game.
 */
@RunWith(AndroidJUnit4::class)
class LibraryMatchSortTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val picker = FixturePicker(instrumentation)
    private val chrome = LibraryChromeHarness(ui)
    private val names = LibraryCardNames(context)
    private val numbers = NumberFormat.getIntegerInstance()
    private val field = hasContentDescription(LibraryChromeHarness.FIELD)

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun present(label: String) = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** Waits for [condition]; on a timeout the failure names what the screen showed, so it can be diagnosed from the log. */
    private fun waitFor(what: String, millis: Long = 20_000, condition: () -> Boolean) {
        try { ui.waitUntil(millis, condition) } catch (e: ComposeTimeoutException) {
            val shown = ui.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") }
            throw AssertionError("$what never appeared; the screen showed: ${shown.filter { it.length > 1 }}", e)
        }
    }

    private fun press(label: String) {
        ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst().performClick()
        ui.waitForIdle()
    }

    private fun removeFixtureFolders() = runBlocking {
        val folders = LibraryFolderSelection.open(context)
        folders.folders().filter { it.name == ScanFixtureProvider.TITLE }.forEach { folders.remove(it.id) }
    }

    @Before fun scanTheFixture() {
        removeFixtureFolders()
        ui.waitUntil(30_000) { ui.onAllNodesWithText(text(R.string.settings)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(15_000) { ui.activity.window.decorView.hasWindowFocus() }
        openGameFolders(ui)
        waitFor("Add folder") {
            ui.onAllNodesWithText(text(R.string.add_folder)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        picker.chooseFixtureFolder { press(text(R.string.add_folder)) }
        ui.waitUntil(20_000) { ui.onAllNodesWithText(text(R.string.scan_games)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        val before = ScanSession.finished.value?.sequence ?: 0L
        press(text(R.string.scan_games))
        if (android.os.Build.VERSION.SDK_INT >= 33) picker.declineIfAsked()
        ui.waitUntil(240_000) { (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value }
        // A first press right after a fresh install can answer Busy; a person presses Scan again, and so does this.
        if (ScanSession.finished.value?.status == LibraryScanStatus.Busy) {
            val again = ScanSession.finished.value?.sequence ?: 0L
            Thread.sleep(2_000)
            press(text(R.string.scan_games))
            ui.waitUntil(240_000) { (ScanSession.finished.value?.sequence ?: 0L) > again && !ScanSession.running.value }
        }
        assertTrue("${ScanSession.finished.value?.status}", ScanSession.finished.value?.status is LibraryScanStatus.Published)
        // Favorites and hidden games outlive a removed folder (INV-181): an earlier run's are cleared, so every case starts
        // from the whole fixture with none hidden or favorite.
        runBlocking {
            val shelf = LibraryShelf.open(context)
            LibraryShelf.every(context, LibraryBrowseScope.LOCAL_HIDDEN, null).forEach { shelf.hide(it, false) }
            LibraryShelf.every(context, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null).forEach { shelf.favorite(it, false) }
        }
        press(text(R.string.library))
        ui.waitUntil(15_000) { ui.activity.window.decorView.hasWindowFocus() }
    }

    @After fun cleanUp() {
        chrome.restoreTouchMode()
        ui.waitUntil(180_000) { !ScanSession.running.value }
        removeFixtureFolders()
    }

    private fun total() = runBlocking { LibraryShelf.open(context).platforms().first }

    /** "n games found" for [words], n being the store's visible games the same search matches. */
    private fun found(words: String): String {
        val games = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }
            .map { SearchGame(it.gameId.toString(), it.title.orEmpty(), it.platformId.orEmpty()) }
        val count = SearchMatcher.all(SearchInterpreter.parse(words, games.map { it.title }), games).size
        assertTrue("prerequisite: \"$words\" matches some, not all, of the ${games.size} games ($count)",
            count in 1 until games.size)
        return context.resources.getQuantityString(R.plurals.browser_found, count, numbers.format(count.toLong()))
    }

    private fun words(): String = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    /** The cards composed now, by view number: each card's Open names its number and release. */
    private fun cards(): Map<Long, String> =
        ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            .mapNotNull { names.read(R.string.browser_open_game, it) }.toMap()

    /** The release names of the first cards in the list shown now (at most [FIRST]), read from the top of the grid. */
    private fun fromTheTop(what: String): List<String> {
        ui.onNodeWithTag(BROWSER_GRID).performScrollToIndex(0)
        ui.waitForIdle()
        var shown = emptyMap<Long, String>()
        waitFor("$what from the first card") { shown = cards(); 1L in shown }
        return (1L..FIRST).takeWhile { it in shown }.map { shown.getValue(it) }
    }

    private val sorted get() = hasText(text(R.string.browser_sorted_az))
    private val restore get() = hasContentDescription(text(R.string.browser_restore_ranking_name)) and hasClickAction()
    private fun count(matcher: SemanticsMatcher) = ui.onAllNodes(matcher).fetchSemanticsNodes().size
    private fun gameViewOpen() = present(text(R.string.view_keys))

    /** Types [typed] as a person does and waits for its ranked matches; the keyboard is put away for controller input. */
    private fun search(typed: String, expected: String) {
        chrome.typeWords(typed)
        waitFor("the matches for \"$typed\"") { present(expected) }
        if (chrome.keyboardUp()) chrome.key(KeyEvent.KEYCODE_BACK)
        chrome.await("the on-screen keyboard is down before controller input") { !chrome.keyboardUp() }
        assertEquals("the words stay in the search field", typed, words())
    }

    /** R1 within a game query: the whole match list is sorted Title A–Z, and the sort says so with Restore ranking. */
    private fun sortWithR1() {
        chrome.keyboardMode()
        chrome.key(KeyEvent.KEYCODE_BUTTON_R1)
        waitFor("the matches sorted Title A–Z with Restore ranking") { count(sorted) == 1 && count(restore) == 1 }
    }

    // 01
    @Test fun aShoulderJumpSortsTheWholeMatchListAndRestoreRankingBringsTheRankingBack() {
        val total = total()
        waitFor("the library's first page") { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val stored = chrome.storeState()
        val expected = found(WORDS)
        search(WORDS, expected)
        val ranked = fromTheTop("the best-match ranking")
        assertEquals("no sort is shown before one is asked for", 0, count(sorted))

        sortWithR1()
        val byTitle = fromTheTop("the Title A–Z order")
        val collator = Collator.getInstance(context.resources.configuration.locales[0])
        assertTrue("the sorted cards run Title A–Z: $byTitle", byTitle.zipWithNext().all { (a, b) ->
            collator.compare(names.title(a), names.title(b)) <= 0
        })
        assertTrue("prerequisite: Title A–Z differs from the ranking at the top ($ranked, $byTitle)",
            byTitle.take(ranked.size) != ranked)
        assertTrue("sorting keeps the whole-query count", present(expected))
        assertEquals("sorting keeps the words in view", WORDS, words())

        ui.onNode(restore).performClick()
        ui.waitForIdle()
        waitFor("Restore ranking ends the sort") { count(sorted) == 0 && count(restore) == 0 }
        assertEquals("Restore ranking brings back the best-match order", ranked,
            fromTheTop("the restored ranking").take(ranked.size))
        assertTrue("restoring keeps the whole-query count", present(expected))
        assertEquals("restoring keeps the words", WORDS, words())
        assertTrue("no game view opened", !gameViewOpen())
        assertEquals("sorting and restoring change no durable game, Favorite or hidden count", stored, chrome.storeState())
    }

    // 02
    @Test fun newWordsAndClearRetireTheSortAndItDoesNotComeBack() {
        val total = total()
        waitFor("the library's first page") { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val stored = chrome.storeState()
        val expected = found(WORDS)
        search(WORDS, expected)
        val ranked = fromTheTop("the best-match ranking")
        sortWithR1()

        // New words are a new search: its matches are ranked, and the old sort is gone with Restore ranking.
        val narrower = found(NARROWER)
        ui.onNode(field).performTextReplacement(NARROWER)
        waitFor("the new words' matches, ranked") { present(narrower) && count(sorted) == 0 && count(restore) == 0 }
        assertEquals("the new words are in view", NARROWER, words())

        // Clear ends the search: the whole library again, with no sort.
        ui.onNode(hasText(LibraryChromeHarness.CLEAR) and hasClickAction()).performClick()
        // Any page of it: where the list lands after Clear is a separate question (root, 2026-10-10: it kept the sorted
        // search's position, 96 of 1,000 loaded), not what this test protects.
        waitFor("the whole library again") { present(text(R.string.browser_shown, "", numbers.format(total)).trim()) }
        assertEquals("no sort is left after Clear", 0, count(sorted))

        // The first words again are ranked as before: the retired sort does not come back.
        ui.onNode(field).performTextReplacement(WORDS)
        waitFor("the first words' matches again") { present(expected) }
        assertEquals("the retired sort does not come back", 0, count(sorted))
        assertEquals("the same best-match order as before the sort", ranked, fromTheTop("the ranking again").take(ranked.size))
        assertTrue("no game view opened", !gameViewOpen())
        assertEquals("nothing here changes a durable game, Favorite or hidden count", stored, chrome.storeState())
    }

    private companion object {
        /** The fixture's titles are "Game N"; these words rank "Game 4" first and match many others nearby. */
        const val WORDS = "Game 4"
        const val NARROWER = "Game 42"
        const val FIRST = 3L
    }
}
