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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Spoken choice wired into Voice search (IMP-28.03, baseline 114). Holds go through MainActivity's real Y route, final words
 * through the controller's own session check, and a choice through the real shared choose and its quick-return check. Only
 * the library read and the launch call itself are replaced (VoiceScreen's wiring-test hooks): the hook receives the game
 * and the exact return query that call would hand the launch journal. These tests therefore prove which game the shared
 * choice reached and that no heard words were passed for storage — never that a game started, nor what SQLite holds —
 * and they use no live recognizer or real games. The quick-return check only reads this device's journal for synthetic IDs.
 */
@RunWith(AndroidJUnit4::class)
class VoiceChoiceWiringTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val now = AtomicLong(1_000)
    private val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
    private val chosen = Collections.synchronizedList(mutableListOf<String>())
    /** The return query each launch call would have stored, in the same order as [chosen]. */
    private val queries = Collections.synchronizedList(mutableListOf<String?>())
    @Volatile private var controller: VoiceController? = null
    @Volatile private var games: List<SearchGame> = racers(30)
    /** When set, the next library read waits for it: the list can change while a hold listens. */
    @Volatile private var gate: CompletableDeferred<Unit>? = null

    private fun racers(count: Int) = (1..count).map { SearchGame("racer-%02d".format(it), "Star Racer %02d".format(it), if (it % 2 == 0) "n64" else "snes") }
    /** The shown order, worked out the way the screen searches. */
    private fun shown(words: String) = (voiceSearch(words, SearchLibraryRead.Ready(games)) as VoiceOutcome.Results).all.map { it.game }
    private fun present(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    /**
     * A person's touch on [game]'s result row (INV-875): its row is scrolled into view by its key first, as a person
     * scrolls to it. On a portrait phone the card and the scope chips leave the list room for about one row, and a
     * lazy list composes only the rows in view, so a row further down has no node to touch until it is shown.
     */
    private fun tapRow(game: SearchGame) {
        ui.onNode(hasScrollToKeyAction()).performScrollToKey(game.gameId)
        ui.onNode(hasText(game.title) and hasClickAction()).performClick()
    }
    private fun count(n: Int) = context.resources.getQuantityString(R.plurals.voice_count, n, "$n")
    /** The game whose card is shown: the highlighted result. */
    private fun selected(): String? = games.firstOrNull {
        ui.onAllNodes(hasContentDescription(context.getString(R.string.card_play_game, it.title))).fetchSemanticsNodes().isNotEmpty()
    }?.gameId

    /** A choice reaches the launch call asynchronously (the quick-return check reads the journal first). */
    private fun expectChosen(expected: List<String>, message: String = "chosen") {
        try { ui.waitUntil(5_000) { chosen.size >= expected.size } }
        catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("$message: expected shared choices $expected; observed ${chosen.toList()}", timeout)
        }
        assertEquals(message, expected, chosen.toList())
    }
    /** Nothing more reaches the launch call for a full second. */
    private fun expectStays(expected: List<String>, message: String) {
        repeat(10) { Thread.sleep(100); ui.waitForIdle(); assertEquals(message, expected, chosen.toList()) }
    }
    /** INV-162: no launch call is ever handed words for durable storage. */
    private fun assertNoStoredWords(vararg canaries: String) {
        assertTrue("every launch call's return query is null: $queries", queries.all { it == null })
        canaries.forEach { canary -> assertFalse(queries.any { it?.contains(canary, ignoreCase = true) == true }) }
    }

    private var previousVoiceOn = true
    @Before fun voiceOn() { previousVoiceOn = VoiceSwitch.on(context); VoiceSwitch.set(context, true) }
    @After fun restoreVoiceSetting() = VoiceSwitch.set(context, previousVoiceOn)

    private fun screen(shownState: State<Boolean> = mutableStateOf(true)) {
        controller = null
        // Dispose the earlier composition before installing another screen inside the same test. Otherwise Compose
        // retains its remembered controller and the keyed onController effect does not run again.
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column(Modifier.fillMaxSize()) {
                    if (shownState.value) VoiceScreen(theme, clock = { now.get() }, permittedCheck = { true },
                        recognizerCheck = { Recognizer.OnDevice }, inputCheck = { VoiceInput.Available },
                        effects = { e -> effects += e },
                        library = { gate?.await(); SearchLibraryRead.Ready(games) },
                        onChosen = { game, query -> queries += query; chosen += game.gameId },
                        onController = { c -> controller = c })
                }
            }
        }
        ui.waitUntil(5_000) { controller != null && ui.activity.unhandledY != null }
    }

    /** Y pressed through MainActivity's route; returns the session the press opened. */
    private fun hold(): Long {
        val before = effects.size
        ui.runOnUiThread { ui.activity.unhandledY!!.invoke(true) }
        ui.waitForIdle()
        return effects.drop(before).filterIsInstance<TalkEffect.Start>().single().session
    }
    private fun release() { ui.runOnUiThread { ui.activity.unhandledY!!.invoke(false) }; ui.waitForIdle() }
    private fun deliver(session: Long, text: String) { ui.runOnUiThread { controller!!.deliver(session, text) }; ui.waitForIdle() }
    private fun say(text: String): Long = hold().also { release(); deliver(it, text) }
    private fun searchFor(words: String, matches: Int) { say(words); ui.waitUntil(5_000) { present(count(matches)) } }

    @Test fun aFirstSearchOnlyShowsTheNumberedList() {
        games = racers(30) + SearchGame("unique-search", "Lunar Quokka Meadow", "n64")
        screen()
        say("two")
        ui.waitUntil(5_000) { present(context.getString(R.string.voice_no_match)) }
        searchFor("play star racer", 30)
        say("start lunar quokka meadow")
        ui.waitUntil(5_000) { present(count(1)) }
        expectStays(emptyList(), "search, play and start words only search")
    }

    @Test fun aSpokenNumberChoosesThatExactGameOnceThroughTheSharedChoiceAndStoresNoWords() {
        games = racers(30) + SearchGame("canary-game", "Zephyr Quokka Canary", "n64")
        screen()
        // A distinctive speech canary: it is searched, chosen by number, and never handed to the launch journal.
        searchFor("zephyr quokka canary", 1)
        say("one")
        expectChosen(listOf("canary-game"))
        assertEquals(listOf<String?>(null), queries.toList())
        searchFor("star racer", 30)
        val order = shown("star racer")
        val session = say("number two")
        expectChosen(listOf("canary-game", order[1].gameId))
        deliver(session, "number two")
        deliver(session, "three")
        expectStays(listOf("canary-game", order[1].gameId), "one hold chooses at most once")
        // A title contains the word "12", so title precedence makes the bare number another search. The explicit
        // number prefix selects its global place without changing that shared title rule.
        say("12")
        expectStays(listOf("canary-game", order[1].gameId), "a number that strongly matches a title remains a search")
        searchFor("star racer", 30)
        say("number 12")
        expectChosen(listOf("canary-game", order[1].gameId, order[11].gameId), "a number beyond nine is its place in the whole list")
        say("forty")
        expectStays(listOf("canary-game", order[1].gameId, order[11].gameId), "out of range chooses nothing")
        assertTrue("the list stays", present(count(30)))
        assertNoStoredWords("zephyr", "quokka", "canary", "star racer", "number", "twelve", "12")
    }

    @Test fun yesChoosesTheHighlightOnlyWhileItIsTheSameRow() {
        screen()
        searchFor("star racer", 30)
        val order = shown("star racer")
        ui.waitUntil(5_000) { selected() == order[0].gameId }
        say("yes")
        expectChosen(listOf(order[0].gameId))
        val session = hold()
        tapRow(order[2])
        ui.waitUntil(5_000) { selected() == order[2].gameId }
        release(); deliver(session, "yes")
        expectStays(listOf(order[0].gameId), "the highlight changed during the hold")
        say("zelda")
        ui.waitUntil(5_000) { present(context.getString(R.string.voice_no_match)) }
        say("yes")
        expectStays(listOf(order[0].gameId), "no highlight, no choice")
    }

    @Test fun moreRevealsTheNextUnseenRowsOfTheSameListWithoutStartingAnything() {
        screen()
        searchFor("star racer", 30)
        val order = shown("star racer").map { it.gameId }
        var last = order.indexOf(selected())
        assertEquals(0, last)
        var moves = 0
        while (true) {
            say("more")
            val now = order.indexOf(selected())
            if (now == last) break
            assertTrue("forward through the same list: $last then $now", now > last)
            assertTrue("the revealed row is drawn", present(games.first { it.gameId == order[now] }.title))
            last = now; moves++
            check(moves < 30) { "more never reached the end" }
        }
        assertTrue("more moved at least once", moves > 0)
        assertTrue("the last numbered row is visible in the final group", present(games.first { it.gameId == order.last() }.title))
        say("more")
        assertEquals("at the end the first selected row of that final group stays selected", last, order.indexOf(selected()))
        assertTrue(present(count(30)))
        expectStays(emptyList(), "more never starts a game")

        say("zelda")
        ui.waitUntil(5_000) { present(context.getString(R.string.voice_no_match)) }
        searchFor("star racer", 30)
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        val priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        try {
            val row = hasClickAction() and hasText("Star Racer", substring = true)
            repeat(6) {
                if (ui.onAllNodes(row and isFocused()).fetchSemanticsNodes().isEmpty()) {
                    instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
                    instrumentation.waitForIdleSync(); ui.waitForIdle()
                }
            }
            val before = order.indexOf(selected())
            say("more")
            ui.waitUntil(5_000) { order.indexOf(selected()) > before }
            val target = games.first { it.gameId == selected() }
            ui.onNode(hasText(target.title) and hasClickAction()).assertIsFocused()
            expectStays(emptyList(), "controller more moves focus without starting anything")
        } finally { instrumentation.setInTouchMode(priorTouchMode); instrumentation.waitForIdleSync() }
    }

    @Test fun cancelClosesTheListAndALateResultDoesNothing() {
        screen()
        searchFor("star racer", 30)
        val session = say("cancel")
        ui.waitUntil(5_000) { present(context.getString(R.string.voice_results_later)) }
        assertFalse(present(count(30)))
        deliver(session, "two")
        say("two")
        ui.waitUntil(5_000) { present(context.getString(R.string.voice_no_match)) }
        expectStays(emptyList(), "cancelled and later words choose nothing")
    }

    @Test fun aListThatChangedDuringTheHoldOrLeavingTheScreenRejectsALateChoice() {
        screen()
        searchFor("star racer", 30)
        gate = CompletableDeferred()
        say("star racer 07")
        val session = hold()
        games = racers(30).reversed().map { it.copy(gameId = "new-" + it.gameId) }
        gate!!.complete(Unit); gate = null
        ui.waitUntil(5_000) { present("Star Racer 07") && selected()?.startsWith("new-") == true }
        release(); deliver(session, "two")
        expectStays(emptyList(), "the list changed after the hold began")

        searchFor("star racer", 30)
        val hidden = hold()
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertTrue(effects.contains(TalkEffect.Cancel(hidden)))
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        deliver(hidden, "two")
        val shownState = mutableStateOf(true)
        screen(shownState)
        searchFor("star racer", 30)
        val leaving = hold()
        val left = controller!!
        ui.runOnIdle { shownState.value = false }
        ui.waitForIdle()
        ui.runOnUiThread { left.deliver(leaving, "two") }
        expectStays(emptyList(), "hidden or left: nothing chosen")
    }

    @Test fun repeatedHoldsAndResultsNeverChooseTwiceAndEachCaptureCloses() {
        screen()
        searchFor("star racer", 30)
        val order = shown("star racer")
        val session = hold()
        repeat(3) { ui.runOnUiThread { ui.activity.unhandledY!!.invoke(true) } }
        ui.waitForIdle()
        assertEquals("one hold opens one session", 1, effects.filterIsInstance<TalkEffect.Start>().count { it.session == session })
        release()
        assertTrue(effects.contains(TalkEffect.Stop(session)))
        repeat(3) { deliver(session, "two") }
        expectChosen(listOf(order[1].gameId))
        expectStays(listOf(order[1].gameId), "a repeated result chooses once")
        val next = say("two")
        expectChosen(listOf(order[1].gameId, order[1].gameId))
        repeat(2) { deliver(next, "two"); deliver(session, "two") }
        expectStays(listOf(order[1].gameId, order[1].gameId), "each hold at most once")
    }

    @Test fun aTitleOrNoisyWordsStaySearchAndTouchAndControllerChoiceIsUnchanged() {
        games = racers(5) + SearchGame("two-worlds", "Two Worlds", "n64")
        screen()
        searchFor("star racer", 5)
        say("two")
        ui.waitUntil(5_000) { present("Two Worlds") && present(count(1)) }
        searchFor("star racer", 5)
        say("um two please")
        ui.waitUntil(5_000) { present(context.getString(R.string.voice_no_match)) }
        expectStays(emptyList(), "a title and noisy words only search")

        searchFor("star racer", 5)
        val order = shown("star racer")
        tapRow(order[3])
        ui.waitUntil(5_000) { selected() == order[3].gameId }
        expectStays(emptyList(), "a touch selects, it does not start")
        ui.onNode(hasContentDescription(context.getString(R.string.card_play_game, order[3].title))).performSemanticsAction(SemanticsActions.OnClick)
        expectChosen(listOf(order[3].gameId))
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        val priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        try {
            instrumentation.waitForIdleSync(); ui.waitForIdle()
            val row = hasClickAction() and hasText("Star Racer", substring = true)
            repeat(6) {
                if (ui.onAllNodes(row and isFocused()).fetchSemanticsNodes().isEmpty()) {
                    instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN); instrumentation.waitForIdleSync(); ui.waitForIdle()
                }
            }
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            instrumentation.waitForIdleSync(); ui.waitForIdle()
        } finally { instrumentation.setInTouchMode(priorTouchMode); instrumentation.waitForIdleSync() }
        ui.waitUntil(5_000) { chosen.size == 2 }
        assertTrue("a controller press on a focused row chooses it", chosen.last() in order.map { it.gameId })
        assertNoStoredWords("star racer", "two", "worlds")
    }
}
