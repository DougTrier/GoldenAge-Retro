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
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.COUNT
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.F
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.PAGE
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.title
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.UnifiedLibraryRefresh
import com.goldenageretro.theme.ThemeResolver
import java.text.NumberFormat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closure367 (baselines 334, 367; INV-09/19/21/23/117/120/124/128): the real [LibraryBrowser] component over the
 * accepted, unchanged owned 100,000-game [LibraryLargeUiFixture], composed into the test activity with the fixture's
 * owned context, the activity's own result-registry owner and the bundled theme, as LibraryCollectionScopeWiringTest
 * does. Replacing the activity's content qualifies this component only, never the shipped whole MainActivity tree, an
 * IA procedure or a leaf. Expected titles, counts and the 48/49 boundary come from the fixture's constants, never from
 * the component's own output. Controls are reached and pressed with real Android D-pad keys (bounded exploration of the
 * real focus graph, then Centre) and text is typed through the harness's real touch on the field; nothing is clicked
 * semantically, no probe acts as a user and no reader is called as UI proof. Nothing here scans, launches, favorites,
 * hides or changes a durable choice; the composition is detached after each case and the owned store is drained and
 * erased once after the class. The UI exposes no game id, so identity is the fixture's unique deterministic title.
 */
@RunWith(AndroidJUnit4::class)
class LibraryLargeBrowserWiringTest {
    companion object {
        private var shared: LibraryLargeUiFixture? = null
        private val fixture: LibraryLargeUiFixture get() = checkNotNull(shared) { "prerequisite: the corpus was prepared" }

        @JvmStatic @BeforeClass fun prepare() {
            shared = LibraryLargeUiFixture()
            // Publish the same unified index a scan would, before timing any UI read.
            val start = android.os.SystemClock.elapsedRealtime()
            assertEquals(UnifiedLibraryRefresh.Outcome.PUBLISHED, runBlocking {
                UnifiedLibraryRefresh.now(fixture.context)
            })
            println("LIBRARY_LARGE_PUBLICATION_MS=" + (android.os.SystemClock.elapsedRealtime() - start))
        }

        @JvmStatic @AfterClass fun release() {
            shared?.close()
            shared = null
        }

        private const val MAX_PRESSES = 60
        /** No control holds focus. */
        private const val NONE = -1
        private val DIRECTIONS = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT)
        /** Generous bound for the owned 100,000-game first read; a timeout is a named prerequisite failure. */
        private const val FIRST_READ_MS = 60_000L
    }

    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val numbers = NumberFormat.getIntegerInstance()
    private val field = hasContentDescription(LibraryChromeHarness.FIELD)
    /** Show all and the filter line left the Library with owner 397 (2842c3c6); kept only to prove Show all is gone. */
    private val showAll = hasContentDescription("Show all games")
    /** The field's own Clear, which since owner 397 is how typed words are dropped. */
    private val clear by lazy { hasText(string(R.string.browser_clear)) and hasClickAction() }
    /** The letters' magnifier, which since owner 397/398 is how a chosen letter is left (it clears the letter). */
    private val backToSearch by lazy { hasContentDescription(string(R.string.browser_back_to_search)) and hasClickAction() }

    @After fun detach() {
        chrome.restoreTouchMode()
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
    }

    private fun string(id: Int, vararg args: Any) = chrome.context.getString(id, *args)

    /** The real component on the owned store, with the activity's own result registry and the bundled theme. */
    private fun show() {
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.context, LocalActivityResultRegistryOwner provides ui.activity) {
                // Use the same insets as FoundationShell. Keep the owned corpus independent of installed games.
                Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                    LibraryBrowser(theme, syncListedGames = {}, onOpenFolders = {})
                }
            }
        } }
    }

    /** The footer's "n of total shown" for exactly [loaded] games of the whole 100,000-game scope. */
    private fun shown(loaded: Int) = hasText(string(R.string.browser_shown, numbers.format(loaded.toLong()), numbers.format(COUNT.toLong())))

    /**
     * A typed search's own count, "n games found" for exactly [matches] games. Since owner 397 removed the filter line,
     * the words in the visible field and this count are what show a query is in force (baseline 538).
     */
    private fun found(matches: Int) = hasText(chrome.context.resources.getQuantityString(R.plurals.browser_found, matches,
        numbers.format(matches.toLong())))

    /** Merged nodes, as a control's text, click action and disabled state are one node there (the field excepted). */
    private fun count(matcher: SemanticsMatcher) = ui.onAllNodes(matcher).fetchSemanticsNodes().size
    private fun titled(index: Int) = count(hasText(title(index)))

    /** On a portrait phone the alphabet is lazy. Scrolling exposes keys without selecting any of them. */
    private fun revealLetter(letter: Char) {
        val strip = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
            SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)
        if (count(strip) == 1) {
            ui.onNode(strip).performScrollToIndex(1 + (letter - 'A'))
            ui.waitForIdle()
        }
    }

    /** The first page is rendered: 48 of 100,000 shown, its first known title present and the 49th not yet loaded. */
    private fun firstPage() {
        val start = android.os.SystemClock.elapsedRealtime()
        show()
        chrome.await("the owned 100,000-game first page is rendered", FIRST_READ_MS) {
            count(shown(PAGE)) == 1 && titled(0) == 1
        }
        assertEquals("the 49th known game is not loaded on the first page", 0, titled(PAGE))
        println("LIBRARY_LARGE_FIRST_PAGE_MS=" + (android.os.SystemClock.elapsedRealtime() - start))
    }

    private fun store(): Triple<Long, Long, Long> = runBlocking {
        val shelf = LibraryShelf.open(fixture.context)
        Triple(shelf.platforms().first, shelf.favorites(), shelf.hidden())
    }

    private fun activityIdentity(): Pair<Int, Int> {
        var value: Pair<Int, Int>? = null
        ui.activityRule.scenario.onActivity { value = System.identityHashCode(it) to it.taskId }
        return checkNotNull(value)
    }

    private fun windowFocused(): Boolean {
        var focused = false
        ui.activityRule.scenario.onActivity { focused = it.hasWindowFocus() }
        return focused
    }

    private fun text(): String = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    /** Nothing opened a game: no game view's Play or Close is shown and the same activity still owns input. */
    private fun noGameActivated(original: Pair<Int, Int>, moment: String) {
        assertEquals("no game view opened $moment", 0, count(hasText(string(R.string.view_play))))
        assertEquals("no game view's Close shown $moment", 0, count(hasText(string(R.string.view_close))))
        assertEquals("no replacement activity or task $moment", original, activityIdentity())
        assertTrue("the same activity is resumed and focused $moment", windowFocused() && chrome.resumed())
    }

    /**
     * (1) The rendered 48/49 boundary: the first page shows exactly 48 of 100,000 with its known first title; scrolling
     * the real lazy grid (its own scroll-to-index semantics, which move the same grid state its page loading observes)
     * to the 48th card loads the next page to 96 of 100,000, and the 49th known title then renders once.
     */
    @Test fun renderedGridCrossesThe48And49BoundaryWithKnownTitlesAndTheFullCount() {
        firstPage()
        ui.onNodeWithTag(BROWSER_GRID).performScrollToIndex(PAGE - 1)
        chrome.await("the 48th known title is rendered") { titled(PAGE - 1) == 1 }
        chrome.await("reaching the 48th card loads the next page: ${2 * PAGE} of $COUNT shown") { count(shown(2 * PAGE)) == 1 }
        ui.onNodeWithTag(BROWSER_GRID).performScrollToIndex(PAGE)
        chrome.await("the 49th known title is rendered once") { titled(PAGE) == 1 }
        assertEquals("still ${2 * PAGE} of the whole $COUNT shown with the 49th rendered", 1, count(shown(2 * PAGE)))
    }

    /**
     * (2) The F alphabet control while F is unloaded: reached and pressed by D-pad, the list starts at F's first known
     * title (the fixture's F.first), keeps the letter row and its magnifier in view (it named "from F" with Show all until
     * owner 397), and still counts the whole 100,000-game scope. The current
     * letter row offers no digit control (JUMP is # and A–Z), so no "3" control exists to press. Choosing absent Q says
     * so and activates no game; what Q leaves selected is recorded, not asserted (see RETURN: owner/Root decision).
     */
    @Test fun unloadedFControlStartsAtTheKnownFirstFAndAbsentGroupsActivateNoGame() {
        firstPage()
        assertEquals("prerequisite: F's first known game is not loaded", 0, titled(F.first))
        val stored = store()
        val original = activityIdentity()
        val letters = hasContentDescription(string(R.string.browser_letters_name)) and hasClickAction()
        val fKey = hasText(F.letter) and hasClickAction()
        chrome.keyboardMode()
        traverseTo(letters, "A–Z")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("one actual F group control") { count(fKey) == 1 }
        traverseTo(fKey, "F")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        // Owner 397 (2842c3c6) removed the filter line ("from F") and Show all: the letter row that filters stays in view
        // with its magnifier, the way out that clears the letter (398). Baseline 538 replaced those two checks with it.
        chrome.await("the F seek renders F's first known title with the letter row and its way out in view",
            FIRST_READ_MS) {
            titled(F.first) == 1 && count(backToSearch) == 1
        }
        assertEquals("no Show all returns (owner 397)", 0, count(showAll))
        assertEquals("the first library title is no longer the list's start", 0, titled(0))
        assertEquals("a successful F seek shows no absent-letter message", 0,
            count(hasText(string(R.string.browser_no_letter, F.letter))))
        chrome.await("the F seek counts the whole scope: $PAGE of $COUNT shown") { count(shown(PAGE)) == 1 }
        noGameActivated(original, "after the F seek")

        // No 3 control exists in the current JUMP row (# and A–Z): that prerequisite is recorded as unsupported in RETURN,
        // neither invented nor counted here. Unfiltered browse keeps every letter pickable by design (enabled = null), so
        // absent Q may change the browse letter; it must say there are no matches and open no game.
        val qKey = hasText("Q") and hasClickAction()
        if (count(backToSearch) == 0) {
            // The letter row may have closed with the seek; reopen it by the same D-pad route.
            traverseTo(letters, "A–Z")
            chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
            chrome.await("letter strip is open") { count(backToSearch) == 1 }
        }
        if (count(qKey) == 0) {
            traverseTo(fKey, "F before Q")
            repeat('Q' - 'F') { chrome.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        }
        chrome.await("one actual Q group control") { count(qKey) == 1 }
        traverseTo(qKey, "Q")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("choosing absent Q says no games start with Q", FIRST_READ_MS) {
            count(hasText(string(R.string.browser_no_letter, "Q"))) == 1
        }
        noGameActivated(original, "after absent Q")
        println("CLOSURE367_AFTER_ABSENT_Q letters=${count(backToSearch)} fFirst=${titled(F.first)} " +
            "libraryFirst=${titled(0)} showAll=${count(showAll)}")
        assertEquals("letter navigation changes no durable game/favorite/hidden counts", stored, store())
    }

    /**
     * (2b, Closure369) A ready game query's own letters, from a fresh composition so no earlier notice is shown: a
     * known-empty group is disabled there (TopChrome enabled = orderedMatches?.initials), and no fixture title starts
     * with Q, so Q is in no match set's initials. The words are typed in the visible field, A–Z, F and Back to search are
     * reached and pressed by D-pad, and one real Android touch lands on the disabled Q. No absent-letter Q notice is
     * shown before that touch or after it, so its absence after the touch is attributable to the touch alone.
     */
    @Test fun readyQueryLettersDisableAbsentQAndATouchOnItChangesNothing() {
        firstPage()
        val stored = store()
        val original = activityIdentity()
        val letters = hasContentDescription(string(R.string.browser_letters_name)) and hasClickAction()
        val backToSearch = hasContentDescription(string(R.string.browser_back_to_search)) and hasClickAction()
        val words = F.stem.substringBefore(' ')
        val filterWords = string(R.string.browser_filter_words, words)
        chrome.typeWords(words)
        // Owner 397 (2842c3c6) removed the filter line and Show all: the words in the field, its Clear and the query's
        // own count of F's known games show the query (baseline 538).
        chrome.await("the typed fixture words are an active query over F's ${F.count} known games", FIRST_READ_MS) {
            text() == words && count(found(F.count)) == 1 && count(clear) == 1
        }
        if (chrome.keyboardUp()) chrome.key(KeyEvent.KEYCODE_BACK)
        chrome.await("the on-screen keyboard is down before D-pad input") { !chrome.keyboardUp() }
        chrome.keyboardMode()
        traverseTo(letters, "A–Z within the query")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        val disabled = SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled)
        val qDisabled = hasText("Q") and disabled
        val fEnabled = hasText(F.letter) and hasClickAction() and !disabled
        chrome.await("back to search is available") { count(backToSearch) == 1 }
        revealLetter('Q')
        chrome.await("the query's known initials disable Q", FIRST_READ_MS) { count(qDisabled) == 1 }
        revealLetter('F')
        chrome.await("F remains pickable") { count(fEnabled) == 1 }
        traverseTo(fEnabled, "F within the query")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        val sorted = hasText(string(R.string.browser_sorted_az))
        // LetterRow shows the quoted query beside the magnifier while it replaces the field.
        chrome.await("the F match group is chosen: Title A–Z order jumps to F's first known title", FIRST_READ_MS) {
            count(sorted) == 1 && titled(F.first) == 1 && count(hasText(filterWords)) == 1
        }
        assertEquals("no absent-letter Q notice is shown before the disabled Q is touched", 0,
            count(hasText(string(R.string.browser_no_letter, "Q"))))
        // One real finger touch on the disabled Q control, through Android's input pipeline; nothing semantic.
        revealLetter('Q')
        LibraryTouchMode(ui).touch(ui.onNode(qDisabled).fetchSemanticsNode(), "the disabled Q control")
        ui.waitForIdle()
        assertEquals("Q stays disabled", 1, count(qDisabled))
        assertEquals("the visible query is unchanged", 1, count(hasText(filterWords)))
        assertEquals("the same games still match", 1, count(found(F.count)))
        assertEquals("the way back to search remains available", 1, count(backToSearch))
        assertEquals("no Show all returns (owner 397)", 0, count(showAll))
        assertEquals("the chosen F group's order and jump remain", 1, count(sorted))
        assertEquals("F's first known title remains shown", 1, titled(F.first))
        assertEquals("a disabled Q starts no absent-letter seek", 0, count(hasText(string(R.string.browser_no_letter, "Q"))))
        noGameActivated(original, "after touching the disabled Q")
        // Back to the search by D-pad: the actual field reappears holding exactly the same words.
        revealLetter('F')
        traverseTo(backToSearch, "Back to search within the query")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("the search field returns") { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        assertEquals("the returned field holds the unchanged query words", words, text())
        assertEquals("letter navigation changes no durable game/favorite/hidden counts", stored, store())
    }

    /**
     * (3) A temporary query and its way out by D-pad: typed fixture words narrow the list to exactly F's known games,
     * shown by the words in the field, its Clear and the query's own count; Clear, reached by D-pad and pressed with
     * Centre, empties the words, retires that count and itself, and restores the whole 100,000-game scope from its
     * first known title; no durable count changes. Until owner 397 (2842c3c6) the words were named by a filter line
     * with Show all, which this pressed; the field's Clear replaced both (baseline 538 brought the case to it; the
     * method keeps its mapped name).
     */
    @Test fun typedQueryShowsTheActiveFilterAndDpadShowAllRestoresTheWholeScope() {
        firstPage()
        val stored = store()
        val original = activityIdentity()
        val words = F.stem.substringBefore(' ')
        val query = found(F.count)
        assertEquals("the case starts with no typed filter", "", text())
        val start = android.os.SystemClock.elapsedRealtime()
        chrome.typeWords(words)
        chrome.await("the typed words narrow the list to F's ${F.count} known games, with Clear", FIRST_READ_MS) {
            text() == words && count(query) == 1 && count(clear) == 1
        }
        println("LIBRARY_LARGE_QUERY_WITH_KEYBOARD_MS=" + (android.os.SystemClock.elapsedRealtime() - start))
        assertEquals("no Show all returns (owner 397)", 0, count(showAll))
        if (chrome.keyboardUp()) chrome.key(KeyEvent.KEYCODE_BACK)
        chrome.await("the on-screen keyboard is down before D-pad input") { !chrome.keyboardUp() }
        assertEquals("the words remain after the keyboard closes", words, text())
        chrome.keyboardMode()
        traverseTo(clear, "Clear")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("Clear empties the words and retires the query's count and itself") {
            text().isEmpty() && count(clear) == 0 && count(query) == 0
        }
        chrome.await("the whole scope returns from its first known title: $PAGE of $COUNT shown", FIRST_READ_MS) {
            count(shown(PAGE)) == 1 && titled(0) == 1
        }
        noGameActivated(original, "after Clear")
        assertEquals("the query and Clear change no durable game/favorite/hidden counts", stored, store())
    }

    private fun focused(): SemanticsNode? =
        ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes()
            .minByOrNull { it.size.width.toLong() * it.size.height }

    private fun reached(target: SemanticsMatcher) = ui.onAllNodes(target).fetchSemanticsNodes()
        .any { it.config.getOrNull(SemanticsProperties.Focused) == true }

    /**
     * Bounded exploration of the real focus graph by D-pad keys until [target] holds focus, as LibraryFilterBoundaryTest
     * does (its helper is private there): every press is a real Android key through the harness, each edge is recorded,
     * untried directions toward the target go first, then the recorded edges are walked to the nearest control with an
     * untried direction. Never Centre, never a semantic focus request. Fails with every edge walked.
     */
    private fun traverseTo(target: SemanticsMatcher, what: String) {
        val edges = LinkedHashMap<Pair<Int, Int>, Int>()
        val names = HashMap<Int, String>()
        var presses = 0
        fun here(): Int = focused()?.also { names[it.id] = name(it) }?.id ?: NONE
        fun press(key: Int) {
            val from = here()
            chrome.key(key); presses++
            edges[from to key] = here()
        }
        while (presses < MAX_PRESSES && !reached(target)) {
            val goal = ui.onAllNodes(target).fetchSemanticsNodes().singleOrNull()
            assertTrue("prerequisite: one $what is shown", goal != null)
            val now = here()
            val untried = towards(focused(), checkNotNull(goal)).filter { (now to it) !in edges }
            if (untried.isNotEmpty()) { press(untried.first()); continue }
            val route = routeToUntried(now, edges) ?: break
            for (key in route) {
                if (presses >= MAX_PRESSES || reached(target)) break
                press(key)
            }
        }
        val walked = edges.entries.joinToString("; ") { (edge, to) ->
            "${names[edge.first] ?: edge.first} ${KeyEvent.keyCodeToString(edge.second)} -> ${names[to] ?: to}"
        }
        assertTrue("real D-pad exploration reaches $what within $MAX_PRESSES presses ($presses used): $walked", reached(target))
    }

    private fun towards(here: SemanticsNode?, goal: SemanticsNode): List<Int> {
        if (here == null) return DIRECTIONS
        val dx = centreX(goal) - centreX(here)
        val dy = centreY(goal) - centreY(here)
        return DIRECTIONS.sortedByDescending { key ->
            when (key) {
                KeyEvent.KEYCODE_DPAD_DOWN -> dy
                KeyEvent.KEYCODE_DPAD_UP -> -dy
                KeyEvent.KEYCODE_DPAD_RIGHT -> dx
                else -> -dx
            }
        }
    }

    private fun routeToUntried(start: Int, edges: Map<Pair<Int, Int>, Int>): List<Int>? {
        val via = HashMap<Int, Pair<Int, Int>>()
        val queue = ArrayDeque(listOf(start))
        val seen = hashSetOf(start)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node != start && DIRECTIONS.any { (node to it) !in edges }) {
                val keys = ArrayDeque<Int>()
                var at = node
                while (at != start) { val (from, key) = via.getValue(at); keys.addFirst(key); at = from }
                return keys.toList()
            }
            for (key in DIRECTIONS) {
                val next = edges[node to key] ?: continue
                if (seen.add(next)) { via[next] = node to key; queue.addLast(next) }
            }
        }
        return null
    }

    private fun centreX(node: SemanticsNode) = node.positionInRoot.x + node.size.width / 2f
    private fun centreY(node: SemanticsNode) = node.positionInRoot.y + node.size.height / 2f
    private fun name(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription)
        ?: node.config.getOrNull(SemanticsProperties.Text)?.map { it.text })?.joinToString("/") ?: "node ${node.id}"
}
