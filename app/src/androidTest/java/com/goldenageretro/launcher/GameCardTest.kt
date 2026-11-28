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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The focused result's card (IMPLEMENTATION-BASELINE-53 slice B). The picture itself is proven on the Odin with Doug's own Skraper media. */
@RunWith(AndroidJUnit4::class)
class GameCardTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    // Constructed before the rule launches the activity, so FrontWindow watches the launch whole (baseline 555).
    private val realTouch = LibraryTouchMode(ui)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private fun text(id: Int) = context.getString(id)
    private fun present(value: String) = ui.onAllNodes(hasText(value)).fetchSemanticsNodes().isNotEmpty()

    /** A game with nothing from a scraper shows its system and says there is no picture; nothing is invented. */
    @Test fun aGameWithoutMediaShowsItsSystemNotAnInventedPicture() {
        val game = SearchGame(UUID.randomUUID().toString(), "Star Racer", "psp")
        val art = GameArt(context)
        ui.activityRule.scenario.onActivity { it.setContent { GameCard(theme, game, art, false, {}, modifier = Modifier.size(384.dp, 322.dp)) } }
        ui.waitUntil(5_000) { present(text(R.string.card_no_picture)) }
        val system = SearchLibrary.systemName("psp")
        assertTrue("the title", present("Star Racer"))
        assertEquals("the system, in the picture's place and on the details line", 2, ui.onAllNodes(hasText(system)).fetchSemanticsNodes().size)
        listOf(R.string.card_play, R.string.card_play_with, R.string.card_hold_to_search).forEach { assertTrue(present(text(it))) }
    }

    /** INV-175: at the Odin's panel size, a long title and description never push the controls out of the card. */
    @Test fun theControlsStayInsideTheCardAtTheOdinsSize() {
        val game = SearchGame(UUID.randomUUID().toString(), "A Very Long Game Title That Keeps Going Well Past The Edge", "psp")
        val art = GameArt(context)
        ui.activityRule.scenario.onActivity { it.setContent { GameCard(theme, game, art, false, {}, modifier = Modifier.size(384.dp, 322.dp).testTag("card")) } }
        ui.waitUntil(5_000) { present(text(R.string.card_no_picture)) }
        val card = ui.onNodeWithTag("card").fetchSemanticsNode()
        val hint = ui.onNodeWithText(text(R.string.card_hold_to_search)).fetchSemanticsNode()
        val bottom = hint.positionInRoot.y + hint.size.height
        assertTrue("hint bottom $bottom inside ${card.size.height}", bottom <= card.positionInRoot.y + card.size.height)
    }

    /** Touching and holding "Hold to search" on the card holds the microphone, the same as the talk control. */
    @Test fun holdingTheCardsSearchHintTalks() {
        val game = SearchGame(UUID.randomUUID().toString(), "Star Racer", "psp")
        val holds = AtomicInteger()
        val art = GameArt(context)
        ui.activityRule.scenario.onActivity { it.setContent { GameCard(theme, game, art, false, { holds.incrementAndGet(); tryAwaitRelease() }, modifier =
            Modifier.size(384.dp, 322.dp)) } }
        ui.waitUntil(5_000) { present(text(R.string.card_hold_to_search)) }
        ui.onNode(hasContentDescription(text(R.string.voice_hold))).performTouchInput { longClick() }
        ui.waitForIdle()
        assertEquals(1, holds.get())
    }

    /** Doug, 2026-09-27: touching a game shows its card (it does not start it); touching the card starts it. */
    @Test fun touchingAGameShowsItsCardAndTouchingTheCardPlaysIt() {
        val games = listOf("Star Racer", "Star Racer Rally").map { SearchGame(UUID.randomUUID().toString(), it, "psp") }
        val outcome = voiceSearch("star racer", SearchLibraryRead.Ready(games)) as VoiceOutcome.Results
        val chosen = mutableListOf<String>(); val selected = mutableListOf<String>()
        val art = GameArt(context)
        ui.activityRule.scenario.onActivity { it.setContent { Row(Modifier.fillMaxSize()) {
            GameCard(theme, games[1], art, false, {}, onPlay = { chosen += games[1].title }, modifier = Modifier.size(384.dp, 322.dp).testTag("card"))
            Column { VoiceResults(outcome.all, "star racer", theme, onChoose = { g -> chosen += g.title }, onSelect = { g -> selected += g.title }) }
        } } }
        ui.waitForIdle()
        // A finger through Android's own input pipeline, once the activity is in front (baseline 555). A semantic click
        // never enters touch mode (baseline 187), which left "a touch" to whatever input the previous test ended with.
        realTouch.touch(ui.onNode(hasText("Star Racer Rally") and androidx.compose.ui.test.hasClickAction() and
            androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasScrollAction())).fetchSemanticsNode(),
            "the Star Racer Rally result")
        ui.waitForIdle()
        assertEquals("a touch selects", listOf("Star Racer Rally"), selected)
        assertTrue("a touch never starts the game", chosen.isEmpty())
        ui.onNodeWithTag("card").performClick()
        ui.waitForIdle()
        assertEquals("touching the card plays it", listOf("Star Racer Rally"), chosen)
    }

    /** The card follows focus: moving to a result tells the screen which game's card to show. */
    @Test fun focusingAResultChoosesTheCard() {
        val games = listOf("Star Racer", "Star Racer Rally").map { SearchGame(UUID.randomUUID().toString(), it, "psp") }
        val outcome = voiceSearch("star racer", SearchLibraryRead.Ready(games)) as VoiceOutcome.Results
        val focused = mutableListOf<String>()
        ui.activityRule.scenario.onActivity { it.setContent { Row(Modifier.fillMaxSize()) { Column {
            VoiceResults(outcome.all, "star racer", theme, onChoose = {}, onFocus = { g -> focused += g.title }, primaryRow = true) } } } }
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        val priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        try {
            instrumentation.waitForIdleSync(); ui.waitForIdle()
            repeat(3) { instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN); instrumentation.waitForIdleSync(); ui.waitForIdle() }
        } finally { instrumentation.setInTouchMode(priorTouchMode); instrumentation.waitForIdleSync() }
        assertTrue("both results were focused in order: $focused", focused.containsAll(games.map { it.title }) &&
            focused.indexOf(games[0].title) < focused.lastIndexOf(games[1].title))
    }
}
