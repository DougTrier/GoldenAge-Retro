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
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue

/**
 * Baseline 545: what the owner397 Library shows of its temporary filter, read on the shipped MainActivity tree. Owner397
 * removed the active-filter line, its Show all and the search-scope chips. What narrows the list is now shown where it
 * is chosen: the words in the search field, with the field's own Clear while there are any; the chosen view (All
 * platforms, one platform, Favorites or Hidden) by the compact selector's own label, or by the sidebar row's selected
 * emphasis checked against an unselected row, so a theme that drew every row alike could not pass; and a JUMP letter
 * only inside the letters row, by the colour the chosen key keeps while focus is elsewhere. Nothing here scans, writes a
 * game, favourite or hidden choice, saves a preference or launches anything.
 */
internal class LibraryFilter397Harness(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val chrome: LibraryChromeHarness,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation
    val context = chrome.context
    val ours: String = context.packageName
    val field = hasContentDescription(LibraryChromeHarness.FIELD)
    val clear = hasText(LibraryChromeHarness.CLEAR) and hasClickAction()
    /** The control owner397 removed; every case also proves it stays absent. */
    val showAll = hasContentDescription("Show all games")
    val allLabel: String get() = context.getString(R.string.browser_all_platforms)
    val favoritesLabel: String get() = context.getString(R.string.browser_favorites_row)
    val hiddenLabel: String get() = context.getString(R.string.browser_hidden_row)
    val dropdown = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)
    private val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    /** Keeps only this test activity awake while a case runs; [release] clears it. No device setting changes. */
    fun keepAwake() {
        ui.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    /** Clears the activity's keep-awake flag and puts the window's touch mode back as it was. */
    fun release() {
        ui.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        chrome.restoreTouchMode()
    }

    /** [read], where only Android resuming the activity before Compose registers its semantics owner reads as false. */
    fun composed(read: () -> Boolean): Boolean = try { read() } catch (missing: IllegalStateException) {
        if (missing.message?.contains("No compose hierarchies found in the app") == true) false else throw missing
    }

    /** The actual MainActivity Library field, once; a slow first start is given the lifecycle cases' 90 s. */
    fun ready(millis: Long = READY_MS) = chrome.await("the actual MainActivity Library field", millis) {
        composed { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
    }

    fun text(): String = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    fun clears(): Int = ui.onAllNodes(clear).fetchSemanticsNodes().size
    fun showAlls(): Int = ui.onAllNodes(showAll).fetchSemanticsNodes().size

    fun windowFocused(): Boolean {
        var focused = false
        ui.activityRule.scenario.onActivity { focused = it.hasWindowFocus() }
        return focused
    }

    /** This activity instance and its task: (task, instance). The same session must come back, not a new one. */
    fun identity(): Pair<Int, Int> {
        var task = -1
        var instance = 0
        ui.activityRule.scenario.onActivity { task = it.taskId; instance = System.identityHashCode(it) }
        return task to instance
    }

    /** The package of the window Android has in front now, by the instrumentation's own UiAutomation. */
    fun foreground(): String? = try { automation.rootInActiveWindow?.packageName?.toString() } catch (_: RuntimeException) { null }

    /** The latest recorded launch, by its ID and state; null when none was ever recorded. */
    fun latestLaunch(): Pair<Any?, Any?>? = runBlocking { GameLaunches.open(context).latest() }?.let { it.launchId to it.state }

    /** The live activity resumed and focused, its Library shown and the on-screen keyboard down, before any action. */
    fun settle(moment: String) {
        chrome.await("the activity is resumed with window focus $moment") { composed { chrome.resumed() && windowFocused() } }
        ready(LibraryChromeHarness.WAIT_MS)
        // A restored focused field may raise the keyboard again; one Back closes only the keyboard it observed.
        if (composed { chrome.keyboardUp() }) chrome.key(KeyEvent.KEYCODE_BACK)
        chrome.await("the on-screen keyboard is down $moment") { composed { !chrome.keyboardUp() } }
        ui.waitForIdle()
    }

    /**
     * Types [words] as a person does (a real touch, then the words), sees them and the field's one Clear, then closes
     * only the keyboard it saw appear, so the chrome is in reach.
     */
    fun typed(words: String) {
        ready()
        assertEquals("the case starts with no typed words", "", text())
        chrome.assertRevealed(chrome.field(), "the search field before typing")
        chrome.typeWords(words)
        chrome.await("the words and the field's one Clear are shown") { text() == words && clears() == 1 }
        chrome.await("the requested typing keyboard has actually appeared before Back") { chrome.keyboardUp() }
        chrome.key(KeyEvent.KEYCODE_BACK)
        settle("after dismissing the requested typing keyboard")
    }

    /** The same words remain in the field with its one Clear, and owner397's removed Show all has not come back. */
    fun kept(words: String) {
        ready(LibraryChromeHarness.WAIT_MS)
        assertEquals("the same words remain, not a later broad browse", words, text())
        assertEquals("the field's one Clear remains", 1, clears())
        assertEquals("owner397 removed the extra Show all control", 0, showAlls())
    }

    /** The words are cleared; a failure names the focus, keyboard and words seen, never a guessed cause. */
    fun cleared(what: String) {
        try { chrome.expect(what) { text().isEmpty() && clears() == 0 } }
        catch (failure: AssertionError) {
            throw AssertionError("${failure.message}; words '${text()}', Clear shown ${clears()}, focused " +
                "${focused()?.let(::name) ?: "nothing"}, keyboard up ${chrome.keyboardUp()}", failure)
        }
    }

    // The chosen view: the compact selector names it; the wide sidebar marks only its row.

    fun compact(): Boolean = chrome.dropdowns() == 1

    /**
     * The one platform list: the lazy list drawn beside the pinned Favorites row (INV-610 as amended 2026-11-05: Hidden
     * and All platforms lead the list); never a game card naming a system. It is found by its place, beside Favorites.
     */
    fun platformList(): SemanticsMatcher {
        val holder = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
            // Favorites is the one pinned row, always drawn.
            hasParent(hasAnyChild(row(favoritesLabel)))
        val holders = ui.onAllNodes(holder).fetchSemanticsNodes()
        assertEquals("one actual platform list beside the pinned rows", 1, holders.size)
        return chrome.byId(holders.single().id)
    }

    private fun pinned(name: String) = name == favoritesLabel

    /** The sidebar or pull-down row named [name]: Favorites is pinned, the rest (Hidden, All platforms first) in the list. */
    fun rowMatcher(name: String): SemanticsMatcher =
        if (pinned(name)) row(name) else row(name) and hasAnyAncestor(platformList())

    private fun row(name: String) = hasText(name) and hasClickAction() and button

    /** The weight the row named [name] draws its own label with, read from its actual text layout. */
    fun rowWeight(name: String): Int {
        val rows = ui.onAllNodes(rowMatcher(name)).fetchSemanticsNodes()
        assertEquals("exactly one '$name' row is shown", 1, rows.size)
        val label = ui.onNode(hasText(name) and hasAnyAncestor(chrome.byId(rows.single().id)), useUnmergedTree = true)
            .fetchSemanticsNode()
        return checkNotNull(layout(label).layoutInput.style.fontWeight) { "the '$name' label has a weight" }.weight
    }

    /** Whether [name] is visibly the chosen view now (no assertion: for bounded waits). */
    fun chosenNow(name: String): Boolean = composed {
        if (compact()) ui.onAllNodes(dropdown and hasText(SELECTOR_PREFIX + name)).fetchSemanticsNodes().size == 1
        else runCatching { rowWeight(name) == SELECTED_WEIGHT }.getOrDefault(false)
    }

    /**
     * [name] is visibly the chosen view: the compact selector reads exactly it, or its sidebar row alone is drawn with
     * the selected emphasis while another row is not (a prerequisite, so a theme that drew every row alike is named).
     */
    fun chosen(name: String) {
        chrome.expect("'$name' is visibly the chosen view") { chosenNow(name) }
        if (!compact()) {
            val other = if (name == allLabel) favoritesLabel else allLabel
            assertNotEquals("prerequisite: an unchosen row ('$other') is drawn without the chosen emphasis",
                SELECTED_WEIGHT, rowWeight(other))
        }
    }

    /**
     * Chooses [name] through the shipped platform list by an ordinary press, as a person taps it: in the compact
     * pull-down (opened by its own selector) or the wide sidebar, the row first scrolled into the list's own view.
     */
    fun choose(name: String) {
        if (compact()) chrome.pressPlatform()
        chrome.await("the platform list offers '$name'") {
            composed { runCatching { ui.onAllNodes(rowMatcher(name)).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false) }
        }
        if (!pinned(name)) ui.onNode(platformList()).performScrollToNode(rowMatcher(name))
        ui.waitForIdle()
        val node = ui.onAllNodes(rowMatcher(name)).fetchSemanticsNodes().single()
        chrome.press({ node }, "the '$name' row")
        settle("after choosing '$name'")
    }

    /** Hidden is pinned in reach: in the wide sidebar, or as a row of the compact pull-down, which is then closed. */
    fun assertHiddenRecoveryInReach() {
        val hidden = row(hiddenLabel)
        if (!compact()) {
            assertEquals("the sidebar pins the Hidden row", 1, ui.onAllNodes(hidden).fetchSemanticsNodes().size)
            return
        }
        chrome.pressPlatform()
        chrome.expect("the Platforms pull-down pins the Hidden row") { ui.onAllNodes(hidden).fetchSemanticsNodes().size == 1 }
        // Back closes only the pull-down's own window; the page and its filter stay.
        chrome.key(KeyEvent.KEYCODE_BACK)
        settle("after closing the Platforms pull-down")
    }

    // The letters row (JUMP keys) and its return to the search.

    val lettersButton: SemanticsMatcher get() =
        hasContentDescription(context.getString(R.string.browser_letters_name)) and hasClickAction()
    val backToSearch: SemanticsMatcher get() =
        hasContentDescription(context.getString(R.string.browser_back_to_search)) and hasClickAction()

    /** The one JUMP key reading [key] (a clickable button whose whole text is the key). */
    fun letterKey(key: String): SemanticsMatcher = hasText(key) and hasClickAction() and button

    /** The JUMP key holding keyboard focus now, by its text; null when no JUMP key does. */
    fun focusedLetter(): String? = ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true) and button)
        .fetchSemanticsNodes().mapNotNull { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }?.takeIf { it in JUMP_KEYS }
        }.singleOrNull()

    /**
     * The first letter from A to Z the library has a shown game under, by the store's own bounded seek (one closed
     * single-use session per letter, read only); a library with none fails as a prerequisite, as the original did.
     */
    fun letterWithGames(): String {
        val found = JUMP_KEYS.drop(1).firstOrNull { key ->
            runBlocking {
                val catalog = LibraryBrowseCatalog.open(context)
                try { (catalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, null, key) as? LibraryBrowseView.Page)?.letterFound == true }
                finally { catalog.close() }
            }
        }
        assertTrue("prerequisite: this library has a shown game under a letter from A to Z", found != null)
        return checkNotNull(found)
    }

    /** The game cards composed now (each named "Open …" by the shipped card). */
    fun cards(): Int = ui.onAllNodes(hasContentDescription(context.getString(R.string.browser_open_game, ""), substring = true)
        and hasClickAction()).fetchSemanticsNodes().size

    /**
     * From the search row, by real D-pad keys and Centre only: A–Z, then the [key] group; waits for that seek to settle
     * (its cards shown, or the list saying none start with it), requires a real match, then moves focus one key toward
     * the start and requires [key] to keep the chosen key's colour, which only the letter in force has: the colour of
     * the focused key, unlike an unchosen, unfocused one.
     */
    fun seekByDpad(key: String) {
        traverseTo(lettersButton, "A–Z")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("the letters row offers $key") { ui.onAllNodes(letterKey(key)).fetchSemanticsNodes().size == 1 }
        traverseTo(letterKey(key), "the $key key")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        val absent = hasText(context.getString(R.string.browser_no_letter, key))
        chrome.await("the $key seek settles: its cards are shown, or the list says none start with it") {
            cards() > 0 || ui.onAllNodes(absent).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("prerequisite: $key has a real match; absent-letter guidance is not a successful seek", 0,
            ui.onAllNodes(absent).fetchSemanticsNodes().size)
        val at = JUMP_KEYS.indexOf(key)
        val neighbour = JUMP_KEYS[at - 1]
        chrome.key(KeyEvent.KEYCODE_DPAD_LEFT)
        chrome.await("focus moves from $key to $neighbour") { focusedLetter() == neighbour }
        val other = listOfNotNull(JUMP_KEYS.getOrNull(at + 1), JUMP_KEYS.getOrNull(at - 2))
            .first { ui.onAllNodes(letterKey(it)).fetchSemanticsNodes().size == 1 }
        val focusInk = letterInk(neighbour)
        assertNotEquals("prerequisite: the theme draws the focused key apart from an unchosen, unfocused one ($other)",
            focusInk, letterInk(other))
        assertEquals("$key keeps the chosen key's colour while focus is elsewhere: it is the letter in force", focusInk,
            letterInk(key))
    }

    /**
     * Reopens the letters by D-pad and requires them to start on their first key, which LetterRow does only when no
     * letter is in force (with one, it starts on that key); then returns to the search by the magnifier.
     */
    fun assertNoLetterInForce(what: String) {
        traverseTo(lettersButton, "A–Z")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("the letters row opens with a key focused") { focusedLetter() != null }
        assertEquals("$what: reopened, the letters start on their first key, so no letter is left in force",
            JUMP_KEYS.first(), focusedLetter())
        traverseTo(backToSearch, "Back to search")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.expect("the search row is back") { !chrome.lettersShown() }
    }

    /** The colour key [key]'s own label is drawn in now, read from its actual text layout. */
    fun letterInk(key: String): Color {
        val keys = ui.onAllNodes(letterKey(key)).fetchSemanticsNodes()
        assertEquals("exactly one '$key' key is shown", 1, keys.size)
        val label = ui.onNode(hasText(key) and hasAnyAncestor(chrome.byId(keys.single().id)), useUnmergedTree = true)
            .fetchSemanticsNode()
        return layout(label).layoutInput.style.color
    }

    private fun layout(label: SemanticsNode): TextLayoutResult {
        val laid = mutableListOf<TextLayoutResult>()
        ui.runOnIdle {
            assertTrue("the label's actual text layout is available",
                label.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laid) == true)
        }
        assertEquals("one text layout for the label", 1, laid.size)
        return laid.single()
    }

    // Leaving the page: header tabs, an external activity, Home and the existing task.

    /** One header tab, by its localized page name and its tab role. */
    fun tab(name: Int) =
        hasText(context.getString(name)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    fun tabSelected(name: Int): Boolean =
        ui.onAllNodes(tab(name)).fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.Selected) == true

    fun pressTab(name: Int) {
        val label = context.getString(name)
        val tabs = ui.onAllNodes(tab(name)).fetchSemanticsNodes()
        assertEquals("one header tab reads '$label'", 1, tabs.size)
        chrome.press({ tabs.single() }, "the $label tab")
    }

    /**
     * Opens Android Settings from the activity, positively observes another package in front while Goldenage is no
     * longer resumed, then one system Back returns Goldenage to the front.
     */
    fun leaveForSettingsAndComeBack() {
        var missing: ActivityNotFoundException? = null
        ui.activityRule.scenario.onActivity {
            try { it.startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (absent: ActivityNotFoundException) { missing = absent }
        }
        assertTrue("prerequisite: an external Settings activity is available ($missing)", missing == null)
        chrome.await("an external Settings package is in front and Goldenage is not resumed") {
            foreground().let { it != null && it != ours } && !chrome.resumed()
        }
        val external = foreground()
        assertNotEquals("the foreground package is not Goldenage", ours, external)
        assertTrue("one system Back is accepted", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        chrome.await("Back from $external returns Goldenage to the front") { foreground() == ours && chrome.resumed() }
        settle("after returning from $external")
    }

    /** Home, positively observed taking Goldenage out of front, then the existing task brought forward unchanged. */
    fun homeThenTheExistingTask() {
        assertTrue("Home is accepted", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
        chrome.await("Home brings another app forward (Goldenage is not this device's Home app)") {
            foreground().let { it != null && it != ours } && !chrome.resumed()
        }
        // The launcher entry for the existing task: no clearing, multiple-task or document flags, so Android brings the
        // existing singleTask task forward instead of making a new one.
        val launch = checkNotNull(context.packageManager.getLaunchIntentForPackage(ours)) { "Goldenage's own launch entry" }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals("no flag that clears or multiplies the task", 0, launch.flags and (Intent.FLAG_ACTIVITY_CLEAR_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT))
        context.startActivity(launch)
        chrome.await("the existing Goldenage task is in front again") { foreground() == ours && chrome.resumed() }
        settle("after the task came forward")
    }

    // Real D-pad exploration (unchanged from the 302 boundary cases).

    fun focused(): SemanticsNode? =
        ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes()
            .minByOrNull { it.size.width.toLong() * it.size.height }

    private fun reached(target: SemanticsMatcher) = ui.onAllNodes(target).fetchSemanticsNodes()
        .any { it.config.getOrNull(SemanticsProperties.Focused) == true }

    /**
     * Bounded exploration of the real focus graph by D-pad keys until [target] holds focus. Every press is a real
     * Android key and its edge (control, key → control) is recorded. From the focused control an untried direction is
     * pressed, those toward the target first; when every direction from it is known, the recorded edges are walked to
     * the nearest control that still has an untried direction. Never Centre, never a semantic focus request. Fails with
     * every edge walked.
     */
    fun traverseTo(target: SemanticsMatcher, what: String) {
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
    fun name(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription)
        ?: node.config.getOrNull(SemanticsProperties.Text)?.map { it.text })?.joinToString("/") ?: "node ${node.id}"

    companion object {
        /** The compact selector's own prefix before the chosen view's name (LibraryBrowser's PlatformButton). */
        const val SELECTOR_PREFIX = "▾  "
        /** The weight a chosen sidebar row's label is drawn with (LibraryBrowser's PlatformRow). */
        const val SELECTED_WEIGHT = 600
        const val READY_MS = 90_000L
        const val MAX_PRESSES = 60
        /** No control holds focus. */
        const val NONE = -1
        /** The letters row's keys, in its own order: # then A to Z. */
        val JUMP_KEYS = listOf("#") + ('A'..'Z').map { it.toString() }
        val DIRECTIONS = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT)
    }
}
