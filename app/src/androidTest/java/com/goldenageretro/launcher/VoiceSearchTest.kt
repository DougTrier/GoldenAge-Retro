/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.pm.PackageManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.persistence.SearchMatcher
import com.goldenageretro.persistence.SearchInterpreter
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Foundation Voice search (IMPLEMENTATION-BASELINE-29). Smoke tier on emulators; the live recognizer proof is on the Odin. */
@RunWith(AndroidJUnit4::class)
class VoiceSearchTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val now = AtomicLong(1_000)
    private fun text(id: Int) = context.getString(id)
    private fun present(id: Int) = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()

    @Test fun settingsOpensVoiceSearch() {
        val settings = hasText(text(R.string.settings)) and hasClickAction()
        ui.waitUntil(5_000) { ui.onAllNodes(settings).fetchSemanticsNodes().size == 1 }
        ui.onNode(settings).scrollIfNeeded().performClick()
        // Settings shows one group at a time since baseline 882; Voice search is under Device and controls.
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.onNodeWithText(text(R.string.voice_title)).performScrollTo().performClick()
        // 15 s: a repeat right after an emulator boot once took longer than 5 s (2026-09-28); a failure names what showed.
        try { ui.waitUntil(15_000) { present(R.string.voice_hold_hint) } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val shown = ui.onAllNodes(androidx.compose.ui.test.hasText("", substring = true)).fetchSemanticsNodes()
                .mapNotNull { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString(" ") }
            throw AssertionError("the hold hint never showed; the screen showed: $shown", e)
        }
        assertTrue(present(R.string.voice_hold))
        assertTrue("the results panel waits for words", present(R.string.voice_results_later))
    }

    /** Uses the real permission state: no test grants the microphone, so this run has it off. */
    @Test fun withTheMicrophoneOffHoldingExplainsAndNothingListens() {
        assertFalse("RECORD_AUDIO must not be granted on the test device for this case",
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        // At the Odin's size, so the question's answers are checked in view without scrolling (INV-175).
        ui.activityRule.scenario.onActivity { it.setContent { androidx.compose.foundation.layout.Box(
            Modifier.requiredSize(784.dp, 322.dp).testTag("voice")) { VoiceScreen(theme, inputCheck = { VoiceInput.Available }) } } }
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center); up() }
        // The first hold asks through the platform dialog. After earlier denials Android answers without showing it, so
        // Back is sent only when a visible dialog is still waiting on top after a moment.
        // The request is launched asynchronously: first wait for Android to pause the app for it (it does so even when it
        // answers without showing anything), otherwise the app still looks resumed and the dialog arrives afterwards.
        val paused = System.currentTimeMillis() + 10_000
        while (ui.activityRule.scenario.state == Lifecycle.State.RESUMED) {
            check(System.currentTimeMillis() < paused) { "The permission request never paused the app" }
            Thread.sleep(100)
        }
        waitForState(Lifecycle.State.RESUMED, allowOnTop = true)
        waitForState(Lifecycle.State.RESUMED)
        // RESUMED can be reported a moment before the window is drawn and readable again.
        ui.waitUntil(10_000) { runCatching { present(R.string.voice_unavailable) }.getOrDefault(false) }
        assertTrue(present(R.string.voice_permission_off))
        assertTrue(present(R.string.voice_allow))
        // Doug on the Odin 2026-09-28: "Only this time" kept the question coming back; the answer that lasts is named.
        assertTrue(present(R.string.voice_choose_while_using))
        assertFalse(present(R.string.voice_listening))
        val area = ui.onNodeWithTag("voice").fetchSemanticsNode()
        for (id in listOf(R.string.voice_choose_while_using, R.string.voice_allow, R.string.voice_not_now)) {
            val node = ui.onNodeWithText(text(id)).fetchSemanticsNode()
            assertTrue("${text(id)} in view: ${node.positionInRoot} ${node.size} area ${area.positionInRoot} ${area.size}", node.positionInRoot.y + node.size.height <= area.positionInRoot.y + area.size.height)
        }
    }

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    /**
     * The dialog's window holds input focus. Resumed is not enough: on 2026-09-25 a Back sent 12 ms after the dialog became
     * the top activity still reached the app, which finished itself. Read through accessibility, never `dumpsys window`:
     * polling that dump took the window manager's global lock often enough that the emulator's watchdog killed the system.
     */
    private fun dialogOnTop() = instrumentation.uiAutomation.rootInActiveWindow?.packageName?.contains("permissioncontroller") == true

    /** Waits for [state]; with [allowOnTop], a permission dialog still on top after a second is declined with one Back. */
    private fun waitForState(state: Lifecycle.State, allowOnTop: Boolean = false) {
        val deadline = System.currentTimeMillis() + 10_000
        var onTopSince = 0L
        var sentBack = false
        while (ui.activityRule.scenario.state != state) {
            check(System.currentTimeMillis() < deadline) {
                "Activity never reached $state (now ${ui.activityRule.scenario.state}); " +
                    shell("dumpsys activity activities").lines().filter { "topResumedActivity" in it || "mResumedActivity" in it }.joinToString(" | ")
            }
            if (allowOnTop && !sentBack && dialogOnTop()) {
                if (onTopSince == 0L) onTopSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - onTopSince > 1_000) {
                    // Once only: a second Back after a slow dialog exit would close the app itself.
                    instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); sentBack = true
                }
            } else onTopSince = 0L
            Thread.sleep(200)
        }
    }

    private fun recordingPanel(effects: MutableList<TalkEffect>, shown: androidx.compose.runtime.State<Boolean>) {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column(Modifier.fillMaxSize()) {
                    if (shown.value) VoiceScreen(theme, clock = { now.get() }, permittedCheck = { true },
                        recognizerCheck = { Recognizer.OnDevice }, inputCheck = { VoiceInput.Available }, effects = { e -> effects += e })
                }
            }
        }
    }

    /** Voice switched off in Settings: holding does nothing at all, and the microphone is never opened or asked for. */
    @Test fun withVoiceOffHoldingDoesNothing() {
        VoiceSwitch.set(context, false)
        try {
            val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
            recordingPanel(effects, mutableStateOf(true))
            ui.onNodeWithText(text(R.string.voice_switch_off)).assertExists()
            ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center) }
            ui.waitForIdle()
            assertFalse(present(R.string.voice_listening))
            assertTrue("nothing opened: $effects", effects.isEmpty())
            ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { up() }
        } finally {
            VoiceSwitch.set(context, true)
        }
    }

    /**
     * Wiring: the recognizer is replaced by a recorder of the state machine's own effects, so the microphone opening and
     * closing can be observed without granting the permission. Leaving the screen and the app going to the background
     * must both send Cancel for the open talk (INV-161).
     */
    @Test fun leavingTheScreenClosesTheMicrophone() {
        val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
        val shown = mutableStateOf(true)
        recordingPanel(effects, shown)
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center) }
        ui.waitUntil(5_000) { present(R.string.voice_listening) }
        assertEquals(listOf<TalkEffect>(TalkEffect.Start(1, true)), effects.toList())
        ui.runOnIdle { shown.value = false }
        ui.waitForIdle()
        assertEquals(listOf(TalkEffect.Start(1, true), TalkEffect.Cancel(1)), effects.toList())
        liftFinger()
    }

    @Test fun hidingTheAppClosesTheMicrophone() {
        val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
        recordingPanel(effects, mutableStateOf(true))
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center) }
        ui.waitUntil(5_000) { present(R.string.voice_listening) }
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(listOf(TalkEffect.Start(1, true), TalkEffect.Cancel(1)), effects.toList())
        // androidx.test hides the app behind its blank EmptyActivity; bring the app back so teardown does not stall on it.
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        liftFinger()
    }

    /** The 10-second limit stops listening without a release. */
    @Test fun holdingPastTheLimitStops() {
        val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
        recordingPanel(effects, mutableStateOf(true))
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center) }
        ui.waitUntil(5_000) { present(R.string.voice_listening) }
        now.addAndGet(10_000)
        ui.waitUntil(5_000) { effects.contains(TalkEffect.Stop(1)) }
        liftFinger()
    }

    /**
     * Ends a test's held touch. A gesture left pressed at teardown kept the activity from reaching DESTROYED on API 37
     * ("Activity never becomes requested state [DESTROYED]", 2026-09-25 and 2026-09-27): the harness's stall, not the app's.
     */
    private fun liftFinger() {
        ui.onMainRoot().performTouchInput { up() }
        ui.waitForIdle()
    }

    /** VS-02 rows are SearchMatcher's page for the heard text, in its order, with each system's shipped name. */
    @Test fun resultsAreTheSearchPageInOrder() {
        val games = listOf(
            SearchGame("3", "Mario Kart 64", "n64"), SearchGame("1", "Super Mario Kart", "snes"),
            SearchGame("2", "Mario Kart: Double Dash!!", "gamecube"), SearchGame("4", "Wave Race 64", "n64"))
        val outcome = voiceSearch("play mario cart", SearchLibraryRead.Ready(games)) as VoiceOutcome.Results
        val expected = SearchMatcher.page(SearchInterpreter.parse("play mario cart", games.map { it.title }), games)
        assertEquals(expected, outcome.page)
        ui.activityRule.scenario.onActivity { it.setContent { Column { VoiceResults(outcome.all, "play mario cart", theme) } } }
        ui.waitForIdle()
        val tops = outcome.page.results.map { r ->
            ui.onNodeWithText(r.game.title).fetchSemanticsNode().positionInRoot.y
        }
        assertEquals(tops.sorted(), tops)
        outcome.page.results.forEach { assertTrue(ui.onAllNodesWithText(SearchLibrary.systemName(it.game.platformId)).fetchSemanticsNodes().isNotEmpty()) }
        assertEquals(VoiceOutcome.NoLibrary, voiceSearch("anything", SearchLibraryRead.NoLibrary))
    }

    /** Doug, 2026-09-27: every match in one scrolling list, numbered through the list, with no page turns. */
    @Test fun resultsAreOneScrollingListNumberedThrough() {
        val games = (1..30).map { SearchGame("$it", "Star Racer %02d".format(it), if (it % 2 == 0) "n64" else "snes") }
        val outcome = voiceSearch("star racer", SearchLibraryRead.Ready(games)) as VoiceOutcome.Results
        assertEquals("the whole list, in the matcher's order", SearchMatcher.all(outcome.page.query, games), outcome.all)
        ui.activityRule.scenario.onActivity { it.setContent { Row(Modifier.fillMaxSize()) { VoiceResultsPane(theme, outcome, modifier = Modifier.weight(1f).fillMaxSize()) } } }
        ui.waitUntil(5_000) { ui.onAllNodesWithText(context.resources.getQuantityString(R.plurals.voice_count, 30, "30")).fetchSemanticsNodes().isNotEmpty() }
        val list = ui.onNode(androidx.compose.ui.test.hasScrollAction())
        val last = outcome.all.last()
        list.performScrollToNode(androidx.compose.ui.test.hasText(last.game.title))
        ui.waitForIdle()
        assertEquals("numbered through the list", 30, last.number)
        assertTrue("the last game is reached by scrolling", ui.onAllNodesWithText(last.game.title).fetchSemanticsNodes().isNotEmpty())
        assertTrue("its number is its place in the list", ui.onAllNodesWithText("30").fetchSemanticsNodes().isNotEmpty())
    }

    /** Concept R001: no match says what was searched and what to try, in the Results panel. */
    @Test fun noMatchSaysWhatWasSearched() {
        val games = listOf(SearchGame("1", "Star Racer", "snes"))
        val outcome = voiceSearch("zelda", SearchLibraryRead.Ready(games)) as VoiceOutcome.Results
        ui.activityRule.scenario.onActivity { it.setContent { Row(Modifier.fillMaxSize()) { VoiceResultsPane(theme, outcome, modifier = Modifier.weight(1f).fillMaxSize()) } } }
        ui.waitUntil(5_000) { present(R.string.voice_no_match) }
        assertTrue(ui.onAllNodesWithText(context.getString(R.string.voice_no_match_line, outcome.page.query.heard)).fetchSemanticsNodes().isNotEmpty())
        assertTrue("no count without results", ui.onAllNodesWithText(context.resources.getQuantityString(R.plurals.voice_count, 1, "1")).fetchSemanticsNodes().isEmpty())
    }

    /** Slice A2: a result opens "Play with…" by a long press or by X; a plain press chooses the game (INV-19). */
    @Test fun aResultOffersPlayWithByLongPressOrX() {
        val games = listOf(SearchGame(java.util.UUID.randomUUID().toString(), "Star Racer", "psp"))
        val outcome = voiceSearch("star racer", SearchLibraryRead.Ready(games)) as VoiceOutcome.Results
        val chosen = mutableListOf<String>(); val more = mutableListOf<String>()
        ui.activityRule.scenario.onActivity { it.setContent { Column { VoiceResults(outcome.all, "star racer", theme, { chosen += it.title }, { more += it.title }) } } }
        val row = androidx.compose.ui.test.hasText("Star Racer") and androidx.compose.ui.test.hasClickAction()
        ui.onNode(row).performTouchInput { longClick() }
        ui.waitForIdle()
        assertEquals(listOf("Star Racer"), more)
        // X through Android's real key route, out of touch mode, as the controller tests do (Compose test keys are inert).
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        instrumentation.setInTouchMode(false)
        try {
            instrumentation.waitForIdleSync(); ui.waitForIdle()
            // Focus the row the way a controller does: D-pad until it holds focus.
            repeat(4) {
                if (ui.onAllNodes(row and androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().isEmpty()) {
                    instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN); instrumentation.waitForIdleSync(); ui.waitForIdle()
                }
            }
            ui.onNode(row).assertIsFocused()
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BUTTON_X)
            instrumentation.waitForIdleSync(); ui.waitForIdle()
        } finally { instrumentation.setInTouchMode(true); instrumentation.waitForIdleSync() }
        assertEquals(listOf("Star Racer", "Star Racer"), more)
        ui.onNode(row).performClick()
        ui.waitForIdle()
        assertEquals(listOf("Star Racer"), chosen)
    }
}
