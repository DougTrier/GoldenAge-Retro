/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.pm.ActivityInfo
import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-07.
/**
 * Baseline 302: the temporary filter's boundaries on the shipped MainActivity tree, store and theme, beyond the six
 * LibraryFilterLifecycleTest cases. A real portrait-to-landscape change of the activity's requested orientation, a
 * non-game search scope chosen and left through its own chips, and Show all and Hidden reached by bounded exploration
 * of the real focus graph with D-pad keys, never by a semantic focus request. After an orientation change each case
 * waits for the resumed, focused activity, its Library and a closed on-screen keyboard before acting.
 * Nothing here scans, hides, unhides, favorites, launches or changes a system setting; the requested orientation and
 * touch mode are restored after each case.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFilterBoundaryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val field = hasContentDescription(LibraryChromeHarness.FIELD)
    private val showAll = hasContentDescription("Show all games")
    private val words = "zzclosure302boundary"
    private var priorOrientation: Int? = null

    // Found through the shipped scope list and resources, never a guessed constant name.
    private val nonGame: LocalSearchScope = LocalSearchScope.entries.first { !it.games }
    private val nonGameLabel get() = chrome.context.getString(nonGame.label)
    private val allLabel get() = chrome.context.getString(LocalSearchScope.ALL.label)
    private val hiddenLabel get() = chrome.context.getString(R.string.browser_hidden_row)

    @After fun restore() {
        chrome.restoreTouchMode()
        priorOrientation?.let { prior -> ui.activityRule.scenario.onActivity { it.requestedOrientation = prior } }
        ui.waitForIdle()
    }

    @Test fun portraitToLandscapeKeepsTheTypedFilterAndItsShowAll() {
        orient(landscape = false)
        filtered()
        orient(landscape = true)
        assertKept()
        assertTrue("the filter line still names the words", described(words))
    }

    @Test fun aNonGameScopeChosenAndLeftByItsChipsKeepsTheWordsAndNarrowsOnlyWhileChosen() {
        filtered()
        assertFalse("All scope names no other scope", described(words, nonGameLabel))
        scopeChip(nonGameLabel)
        chrome.await("the filter line names the $nonGameLabel scope") { described(words, nonGameLabel) }
        assertKept()
        scopeChip(allLabel)
        chrome.await("back in All, the filter line no longer names $nonGameLabel") { !described(words, nonGameLabel) }
        assertKept()
        assertTrue(described(words))
    }

    @Test fun aNonGameScopeSurvivesLandscapeAndShowAllRetiresItWithTheWords() {
        orient(landscape = false)
        filtered()
        scopeChip(nonGameLabel)
        chrome.await("the $nonGameLabel scope is in force") { described(words, nonGameLabel) }
        orient(landscape = true)
        assertKept()
        chrome.expect("the scope came through the configuration change") { described(words, nonGameLabel) }
        // A short landscape page holds the top chrome in its own scrolling viewport (176 C2): an injected click lands at
        // the node's centre, so Show all is first revealed by that viewport's own scroll, as a person scrolls to it.
        val before = placement(ui.onNode(showAll).fetchSemanticsNode())
        val shown = chrome.reveal(ui.onNode(showAll).fetchSemanticsNode())
        val after = placement(shown)
        chrome.press({ shown }, "Show all")
        cleared("Show all clears the words (Show all before reveal: $before; after: $after)")
        assertEquals("no filter remains to show all of", 0, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
        // New words start in All again: the retired scope is not carried into a later search. Revealing Show all
        // scrolled the top chrome's viewport, so the field is first revealed by that same route; the harness's touch
        // then measures the field afresh where it now lies.
        val fieldBefore = placement(chrome.field())
        val fieldShown = placement(chrome.reveal(chrome.field()))
        try { chrome.typeWords(words) }
        catch (failure: AssertionError) {
            throw AssertionError("${failure.message}; field before reveal: $fieldBefore; after: $fieldShown; " +
                "at the touch: ${placement(chrome.field())}", failure)
        }
        chrome.await("the new search offers Show all") { ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1 }
        assertTrue(described(words))
        assertFalse("Show all retired the $nonGameLabel scope", described(words, nonGameLabel))
    }

    @Test fun aNonGameScopeIsKeptWhenLeavingLibraryForSettingsAndReturning() {
        filtered()
        scopeChip(nonGameLabel)
        chrome.await("the $nonGameLabel scope is in force") { described(words, nonGameLabel) }
        tab("Settings")
        assertEquals("Library composition left the page", 0,
            ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size)
        tab("Library")
        assertKept()
        assertTrue("the scope is part of the kept session", described(words, nonGameLabel))
    }

    @Test fun dpadTraversalReachesShowAllAndTheCentreKeyClearsTheFilter() {
        filtered()
        chrome.keyboardMode()
        traverseTo(showAll, "Show all")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        cleared("the centre key on Show all clears the words")
        assertEquals(0, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
    }

    @Test fun dpadTraversalOpensHiddenRecoveryAndShowAllReturnsToAllWithoutUnhiding() {
        orient(landscape = true)
        ready()
        val store = chrome.storeState()
        val hidden = hasText(hiddenLabel) and hasClickAction()
        assertEquals("no filter before Hidden is chosen", 0, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
        // Keys first, while the activity's own window has focus; a pull-down opened afterwards owns input itself.
        chrome.keyboardMode()
        // A wide layout pins Hidden in the sidebar; a compact one (landscape API37 included) keeps it in the Platforms
        // pull-down, opened here by the harness's existing route. Either way the row itself is reached by D-pad.
        if (ui.onAllNodes(hidden).fetchSemanticsNodes().isEmpty()) {
            chrome.await("the compact layout offers the Platforms pull-down") { chrome.dropdowns() == 1 }
            // Open the compact menu through the same real focus graph, including when enlarged chrome scrolls.
            traverseTo(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList), "the Platforms pull-down")
            chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
            chrome.await("the Platforms pull-down shows the Hidden row") { ui.onAllNodes(hidden).fetchSemanticsNodes().size == 1 }
            // Its modal window, not the activity's, now receives the keys: the activity correctly lost window focus.
            chrome.await("the pull-down's own window owns input") { !windowFocused() }
        }
        assertEquals("one Hidden row is in reach", 1, ui.onAllNodes(hidden).fetchSemanticsNodes().size)
        traverseTo(hidden, "the Hidden row")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("Hidden is a temporary view with Show all") { ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1 }
        // Back on the page: its window has input again before the keys go on.
        chrome.await("the activity's window has input again") { windowFocused() }
        assertTrue("the filter line names Hidden", described(hiddenLabel))
        traverseTo(showAll, "Show all")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("Show all returns to All games") { ui.onAllNodes(showAll).fetchSemanticsNodes().isEmpty() }
        assertEquals("choosing and leaving Hidden changes no game, favorite or hidden count", store, chrome.storeState())
    }

    @Test fun favoritesHasAnActiveFilterAndDpadShowAllPreservesDurableChoices() {
        ready()
        val stored = chrome.storeState()
        val original = activityIdentity()
        val label = chrome.context.getString(R.string.browser_favorites_row)
        val favorite = hasText(label) and hasClickAction()
        chrome.keyboardMode()
        if (ui.onAllNodes(favorite).fetchSemanticsNodes().isEmpty()) {
            chrome.await("one compact Platforms control") { chrome.dropdowns() == 1 }
            traverseTo(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList), "Platforms")
            chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
            chrome.await("Favorites in the actual menu") { ui.onAllNodes(favorite).fetchSemanticsNodes().size == 1 }
        }
        traverseTo(favorite, "Favorites")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("Favorites names the active presentation filter") {
            described(label) && ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1
        }
        chrome.await("the same activity owns input") { windowFocused() && chrome.resumed() }
        traverseTo(showAll, "Show all")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("Show all returns from Favorites to unfiltered search") {
            ui.onAllNodes(showAll).fetchSemanticsNodes().isEmpty() &&
                ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 && text().isEmpty()
        }
        assertEquals("navigation changes no durable game/favorite/hidden counts", stored, chrome.storeState())
        assertEquals("no replacement activity or task", original, activityIdentity())
        assertTrue("no external foreground activation", windowFocused() && chrome.resumed())
    }

    @Test fun alphabetHasAnActiveFilterAndDpadShowAllRetiresTheLetter() {
        ready()
        val stored = chrome.storeState()
        val original = activityIdentity()
        val letters = hasContentDescription(chrome.context.getString(R.string.browser_letters_name)) and hasClickAction()
        val group = hasText("G") and hasClickAction()
        chrome.keyboardMode()
        traverseTo(letters, "A–Z")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("one actual G group action") { ui.onAllNodes(group).fetchSemanticsNodes().size == 1 }
        traverseTo(group, "G")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        val named = chrome.context.getString(R.string.browser_filter_letter, "G")
        chrome.await("a successful G seek names the current presentation filter") {
            described(named) && ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1
        }
        assertEquals("prerequisite: G has a real match; absent-letter guidance is not successful seek", 0,
            ui.onAllNodes(hasText(chrome.context.getString(R.string.browser_no_letter, "G"))).fetchSemanticsNodes().size)
        traverseTo(showAll, "Show all")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("Show all retires the letter and restores empty search") {
            !described(named) && ui.onAllNodes(showAll).fetchSemanticsNodes().isEmpty() &&
                ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 && text().isEmpty()
        }
        assertEquals("letter navigation changes no durable game/favorite/hidden counts", stored, chrome.storeState())
        assertEquals("no replacement activity or task", original, activityIdentity())
        assertTrue("no external foreground activation", windowFocused() && chrome.resumed())
    }

    private fun activityIdentity(): Pair<Int, Int> {
        var value: Pair<Int, Int>? = null
        ui.activityRule.scenario.onActivity { value = System.identityHashCode(it) to it.taskId }
        return checkNotNull(value)
    }

    private fun ready() {
        chrome.await("actual MainActivity Library field") {
            composed { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        }
    }

    /**
     * [read], where only the transient moment of a configuration change with no Compose hierarchy attached yet reads as
     * false; every other error propagates.
     */
    private fun composed(read: () -> Boolean): Boolean = try { read() } catch (missing: IllegalStateException) {
        if (missing.message?.contains("No compose hierarchies found in the app") == true) false else throw missing
    }

    private fun windowFocused(): Boolean {
        var focused = false
        ui.activityRule.scenario.onActivity { focused = it.hasWindowFocus() }
        return focused
    }

    /** The live activity resumed and focused, its Library shown, and the on-screen keyboard down, before any action. */
    private fun settle(moment: String) {
        chrome.await("the activity is resumed with window focus $moment") { composed { chrome.resumed() && windowFocused() } }
        ready()
        // A restored focused field may raise the keyboard again; one Back closes only the keyboard it observed.
        if (composed { chrome.keyboardUp() }) chrome.key(KeyEvent.KEYCODE_BACK)
        chrome.await("the on-screen keyboard is down $moment") { composed { !chrome.keyboardUp() } }
        ui.waitForIdle()
    }

    /** Where [node] lies: on screen or not, and wholly inside its scrolling viewport or not (none: no viewport). */
    private fun placement(node: SemanticsNode): String {
        val root = ui.onMainRoot().fetchSemanticsNode().size
        val at = node.positionInRoot
        val onScreen = at.x >= 0f && at.y >= 0f && at.x + node.size.width <= root.width && at.y + node.size.height <= root.height
        val viewport = chrome.viewportOf(node)
        val inViewport = viewport?.let { chrome.inside(node, it).toString() } ?: "none"
        return "y ${at.y}, height ${node.size.height}, root ${root.height}, on screen $onScreen, inside viewport $inViewport"
    }

    /** The words are cleared; a failure names the focus, keyboard and words seen, never a guessed cause. */
    private fun cleared(what: String) {
        try { chrome.expect(what) { text().isEmpty() } }
        catch (failure: AssertionError) {
            throw AssertionError("${failure.message}; words '${text()}', focused ${focused()?.let(::name) ?: "nothing"}, " +
                "keyboard up ${chrome.keyboardUp()}, Show all shown ${ui.onAllNodes(showAll).fetchSemanticsNodes().size}", failure)
        }
    }

    private fun text(): String = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun filtered() {
        ready()
        assertEquals("the case starts with no typed presentation filter", "", text())
        chrome.assertRevealed(chrome.field(), "the search field before typing")
        chrome.typeWords(words)
        chrome.await("active search filter offers Show all") { ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1 }
        assertEquals(words, text())
        // The keyboard down, as in the lifecycle cases, so the scope chips and the filter line are in reach.
        chrome.await("the requested typing keyboard has actually appeared before Back") { chrome.keyboardUp() }
        chrome.key(KeyEvent.KEYCODE_BACK)
        settle("after dismissing the requested typing keyboard")
    }

    private fun assertKept() {
        ready()
        assertEquals("same words remain", words, text())
        assertEquals("one reachable Show all remains", 1, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
    }

    /** Whether a node's description holds every one of [parts]: the filter line names what narrows the list. */
    private fun described(vararg parts: String) =
        ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription), useUnmergedTree = true)
            .fetchSemanticsNodes().any { node ->
                val description = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
                parts.all { it in description }
            }

    /** The search band's scope chip named [label], pressed; never a header tab of the same name. */
    private fun scopeChip(label: String) {
        val chip = hasText(label) and hasClickAction() and !SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        chrome.await("one '$label' scope chip is shown") { ui.onAllNodes(chip).fetchSemanticsNodes().size == 1 }
        // A composed chip may be below the chrome's scrolling viewport; the Android click injects a real touch.
        chrome.assertRevealed(ui.onNode(chip).fetchSemanticsNode(), "the $label scope chip")
        ui.onNode(chip).performClick()
        ui.waitForIdle()
    }

    private fun tab(label: String) {
        ui.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        ui.waitForIdle()
    }

    /** Requests the orientation on the live activity and waits for the window to take that shape. */
    private fun orient(landscape: Boolean) {
        ui.activityRule.scenario.onActivity {
            if (priorOrientation == null) priorOrientation = it.requestedOrientation
            it.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        val shape = if (landscape) "landscape" else "portrait"
        // Reading Compose semantics during recreation can wait on a departing root's frame callback.
        // Observe the current native window first; the original Compose shape assertion below remains binding.
        chrome.await("the current native window is resumed, focused and $shape") {
            var shaped = false
            ui.activityRule.scenario.onActivity {
                val decor = it.window.decorView
                val orientation = if (landscape) android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    else android.content.res.Configuration.ORIENTATION_PORTRAIT
                shaped = it.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED &&
                    it.hasWindowFocus() && decor.isAttachedToWindow && decor.width > 0 && decor.height > 0 &&
                    it.resources.configuration.orientation == orientation &&
                    if (landscape) decor.width > decor.height else decor.height > decor.width
            }
            shaped
        }
        chrome.awaitLayoutSettled("after the native $shape window, before Compose semantics")
        chrome.await("the window is $shape") {
            composed {
                val root = ui.onMainRoot().fetchSemanticsNode().size
                if (landscape) root.width > root.height else root.height > root.width
            }
        }
        settle("after the $shape change")
    }

    private fun focused(): SemanticsNode? =
        ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes()
            .minByOrNull { it.size.width.toLong() * it.size.height }

    private fun reached(target: SemanticsMatcher) = ui.onAllNodes(target).fetchSemanticsNodes()
        .any { it.config.getOrNull(SemanticsProperties.Focused) == true }

    /**
     * Bounded exploration of the real focus graph by D-pad keys until [target] holds focus. Every press is a real
     * Android key and its edge (control, key → control) is recorded. From the focused control an untried direction is
     * pressed, those toward the target first; when every direction from it is known, the recorded edges are walked to
     * the nearest control that still has an untried direction. So no edge is pressed twice by choice, and a cycle such
     * as Pages → Platforms → Pages cannot repeat. Never Centre, never a semantic focus request. Fails with every edge.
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

    /** The four D-pad directions, those pointing most toward [goal] from [here] first (down first with no focus). */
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

    /** The recorded keys from [start] to the nearest control with a direction not yet pressed; null when none is known. */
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

    private companion object {
        const val MAX_PRESSES = 60
        /** No control holds focus. */
        const val NONE = -1
        val DIRECTIONS = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT)
    }
}
