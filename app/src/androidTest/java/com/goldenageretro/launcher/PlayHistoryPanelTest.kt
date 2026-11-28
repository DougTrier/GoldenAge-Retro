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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.MostPlayed
import com.goldenageretro.persistence.PlayPeriod
import com.goldenageretro.persistence.PlayRecording
import com.goldenageretro.persistence.PlayWindow
import com.goldenageretro.persistence.PlayedGame
import com.goldenageretro.theme.ThemeResolver
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The play history page as drawn (baseline 497; INV-34, INV-35, INV-90): a pending or failed recording choice is never
 * shown as kept, My most played shows measured time with its period and quality, and clearing is scoped and confirmed
 * before anything is removed. Fixed views; actions are recorded, nothing is stored.
 */
@RunWith(AndroidJUnit4::class)
class PlayHistoryPanelTest {
    @get:Rule
    val ui = createAndroidComposeRule<MainActivity>()

    private val context by lazy { InstrumentationRegistry.getInstrumentation().targetContext }
    private val theme by lazy { ThemeResolver.bundled().resolve(emptyMap()).theme }
    private val calls = mutableListOf<String>()
    private val actions = PlayHistoryActions(record = { calls += "record:$it" }, period = { calls += "period:$it" },
        select = { calls += "select:$it" }, clearGame = { calls += "clear:$it" }, askClearAll = { calls += "ask:$it" },
        clearAll = { calls += "clearAll" }, retry = { calls += "retry" })
    private val first = "00000000-0000-4000-8000-000000000001"
    private val second = "00000000-0000-4000-8000-000000000002"
    private val week = PlayWindow(0, 1, LocalDate.of(2026, 10, 4))
    private val played = MostPlayed(listOf(PlayedGame(first, "psp", "Star Racer", 3_900_000, 2, 0),
        PlayedGame(second, "snes", null, 30_000, 1, 1)), 3, 1, 3_930_000)

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)
    private fun plural(id: Int, count: Int, vararg args: Any): String = context.resources.getQuantityString(id, count, *args)
    private fun present(value: String) = ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()

    private fun show(view: PlayHistoryView) {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
                    PlayHistoryPanel(theme, view, Locale.US, actions)
                }
            }
        }
        ui.waitForIdle()
    }

    @Test fun aPendingOrFailedChoiceIsNeverShownAsKept() {
        val on = PlayRecording(on = true, chosen = true, revision = 2)
        show(PlayHistoryView(recording = on, saving = false, window = week, played = played))
        assertTrue(present(text(R.string.history497_saving)))
        assertFalse("pending is not kept", present(text(R.string.history497_state_on)))
        assertFalse(present(text(R.string.history497_state_off)))
        show(PlayHistoryView(recording = on, notSaved = true, window = week, played = played))
        assertTrue("the choice that still applies is named", present(text(R.string.history497_not_saved,
            text(R.string.history497_state_on))))
        show(PlayHistoryView(recording = PlayRecording(false, true, 3), window = week, played = played))
        assertTrue(present(text(R.string.history497_state_off)))
        ui.onNodeWithText(text(R.string.history497_record_on)).performClick()
        ui.waitForIdle()
        assertEquals(listOf("record:true"), calls)
    }

    @Test fun mostPlayedShowsMeasuredTimeItsPeriodAndItsQuality() {
        show(PlayHistoryView(recording = PlayRecording(true, false, 0), window = week, played = played))
        assertTrue(present(text(R.string.history497_period_since,
            DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(Locale.US).format(week.first))))
        assertTrue(present(text(R.string.history497_rank, 1, "Star Racer")))
        assertTrue(present(plural(R.plurals.history497_sessions, 2, text(R.string.history497_hours, 1, 5), 2)))
        assertTrue(present(text(R.string.history497_quality_measured)))
        assertTrue("an untitled game is said plainly", present(text(R.string.history497_rank, 2, text(R.string.history497_untitled))))
        assertTrue("half a minute is never rounded up", present(plural(R.plurals.history497_sessions, 1,
            text(R.string.history497_under_minute), 1)))
        assertTrue(present(plural(R.plurals.history497_quality_incomplete, 1, 1)))
        ui.onNodeWithText(plural(R.plurals.history497_period_incomplete, 1, 1)).performScrollTo()
        show(PlayHistoryView(period = PlayPeriod.All, recording = PlayRecording(true, false, 0),
            window = PlayWindow(null, null, null), played = MostPlayed(emptyList(), 0, 0, 0)))
        assertTrue(present(text(R.string.history497_period_everything)))
        assertTrue(present(text(R.string.history497_empty)))
    }

    @Test fun clearingIsScopedAndConfirmedBeforeAnythingIsRemoved() {
        val base = PlayHistoryView(recording = PlayRecording(true, false, 0), window = week, played = played)
        show(base)
        val target734 = ui.onNodeWithText(text(R.string.history497_rank, 1, "Star Racer"))
        target734.performScrollTo()
        assertTrue("the first row is visible before its single tap", target734.isDisplayed())
        target734.performClick()
        ui.waitForIdle()
        assertEquals("choosing a game only selects it", listOf("select:$first"), calls)
        show(base.copy(selected = first))
        assertTrue(present(text(R.string.history497_clear_game_prompt, "Star Racer")))
        ui.onNodeWithText(text(R.string.history497_clear_game)).performScrollTo().performClick()
        ui.waitForIdle()
        assertEquals("select:$first|clear:$first", calls.joinToString("|"))
        calls.clear()
        show(base)
        ui.onNodeWithText(text(R.string.history497_clear_all)).performScrollTo().performClick()
        ui.waitForIdle()
        assertEquals(listOf("ask:true"), calls)
        show(base.copy(confirmAll = true))
        assertTrue(present(text(R.string.history497_clear_all_prompt)))
        ui.onNodeWithText(text(R.string.history497_clear_all_confirm)).performScrollTo().performClick()
        ui.waitForIdle()
        assertEquals(listOf("ask:true", "clearAll"), calls)
    }

    @Test fun anUnreadableStoreOffersOnlyRetry() {
        show(PlayHistoryView(unavailable = true))
        assertTrue(present(text(R.string.history497_unavailable)))
        assertFalse(present(text(R.string.history497_record_on)))
        assertFalse(present(text(R.string.history497_clear_all)))
        ui.onNodeWithText(text(R.string.history497_retry)).performClick()
        ui.waitForIdle()
        assertEquals(listOf("retry"), calls)
    }
}
