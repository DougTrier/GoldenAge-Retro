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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.MostPlayed
import com.goldenageretro.persistence.PlayRecording
import com.goldenageretro.persistence.PlayWindow
import com.goldenageretro.persistence.PlayedGame
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real panel, real touch and finite scroll viewport; callbacks never write a store or clear real history. */
@RunWith(AndroidJUnit4::class)
class HistoryConfirmation867Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val game = "00000000-0000-4000-8000-000000000867"
    private var clears = 0

    @Test
    fun openingAllClearRevealsBothWholeActionsWithoutAnotherScroll() {
        show(MostPlayed(emptyList(), 0, 0, 0), 1f)
        ui.onNodeWithText(text(R.string.history497_clear_all)).performScrollTo()
            .assertIsDisplayed().performTouchInput { click() }
        whole(R.string.history497_clear_all_confirm)
        whole(R.string.history497_keep)
        ui.onNodeWithText(text(R.string.history497_keep)).performTouchInput { click() }
        ui.runOnIdle { assertEquals("Opening and Keep never clear", 0, clears) }
        ui.onNodeWithText(text(R.string.history497_clear_all)).assertIsDisplayed()
    }

    @Test
    fun selectingGameRevealsBothWholeActionsAtLargerText() {
        show(MostPlayed(listOf(PlayedGame(game, "snes", "Owned867 Racer", 1_000, 1, 0)), 1, 0, 1_000), 1.5f)
        val rank = ui.activity.getString(R.string.history497_rank, 1, "Owned867 Racer")
        ui.onNodeWithText(rank).performScrollTo().assertIsDisplayed().performTouchInput { click() }
        whole(R.string.history497_clear_game)
        whole(R.string.history497_keep)
        ui.onNodeWithText(text(R.string.history497_keep)).performTouchInput { click() }
        ui.runOnIdle { assertEquals("Selecting and Keep never clear", 0, clears) }
    }

    @Test
    fun ordinaryWidePageShowsSettingsActionsWithoutAnyScroll() {
        show(MostPlayed(emptyList(), 0, 0, 0), 1f, viewport = true)
        whole(R.string.history497_record_on)
        whole(R.string.history497_record_off)
        whole(R.string.history497_period_week)
        whole(R.string.history497_period_month)
        whole(R.string.history497_period_all)
        whole(R.string.history497_clear_all)
        wholeText(R.string.history497_title)
        wholeText(R.string.history497_subtitle)
        wholeText(R.string.history497_empty)
    }

    @Test
    fun ordinaryWideConfirmationKeepsRecordingAndPeriodActionsInView() {
        show(MostPlayed(emptyList(), 0, 0, 0), 1f, viewport = true)
        whole(R.string.history497_clear_all)
        ui.onNodeWithText(text(R.string.history497_clear_all)).performTouchInput { click() }
        whole(R.string.history497_clear_all_confirm)
        whole(R.string.history497_keep)
        whole(R.string.history497_record_on)
        whole(R.string.history497_record_off)
        whole(R.string.history497_period_week)
        whole(R.string.history497_period_month)
        whole(R.string.history497_period_all)
        ui.onNodeWithText(text(R.string.history497_keep)).performTouchInput { click() }
        ui.runOnIdle { assertEquals("Opening and Keep never clear", 0, clears) }
    }

    @Test
    fun ordinaryWideRecordingOffAndFailedClearKeepControlsWhole() {
        show(MostPlayed(emptyList(), 0, 0, 0), 1f, viewport = true, recordingOn = false,
            notice = PlayHistoryNotice.ClearFailed)
        whole(R.string.history497_record_on)
        whole(R.string.history497_record_off)
        whole(R.string.history497_period_week)
        whole(R.string.history497_period_month)
        whole(R.string.history497_period_all)
        whole(R.string.history497_clear_all)
        wholeText(R.string.history497_state_off)
        wholeText(R.string.history497_clear_failed)
        wholeText(R.string.history497_empty)
        ui.runOnIdle { assertEquals("Layout never clears", 0, clears) }
    }

    @Test
    fun enlargedTextUsesReachableViewportFallbackWithoutClippingNewActions() {
        show(MostPlayed(emptyList(), 0, 0, 0), 1.5f, viewport = true)
        ui.onNodeWithText(text(R.string.history497_clear_all)).performScrollTo()
            .assertIsDisplayed().performTouchInput { click() }
        whole(R.string.history497_clear_all_confirm)
        whole(R.string.history497_keep)
        ui.onNodeWithText(text(R.string.history497_keep)).performTouchInput { click() }
        ui.runOnIdle { assertEquals("Fallback and Keep never clear", 0, clears) }
    }

    private fun wholeText(id: Int) {
        val node = ui.onNodeWithText(text(id)).assertIsDisplayed()
        val bounds = node.getUnclippedBoundsInRoot()
        assertEquals("Entire status text height", bounds.bottom.value - bounds.top.value,
            node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
    }

    private fun text(id: Int) = ui.activity.getString(id)

    private fun whole(id: Int) {
        val node = ui.onNodeWithText(text(id)).assertIsDisplayed()
        // The fixture uses density1; these labels fit a single line at both qualified text scales.
        assertEquals("Entire confirmation action height", theme.metric(MetricRole.ACTION),
            node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
    }

    private fun show(played: MostPlayed, fontScale: Float, viewport: Boolean = false,
        recordingOn: Boolean = true, notice: PlayHistoryNotice? = null) {
        var view by mutableStateOf(PlayHistoryView(
            recording = PlayRecording(recordingOn, false, 0),
            window = PlayWindow(0, 1, LocalDate.of(2026, 10, 18)),
            played = played, notice = notice
        ))
        val actions = PlayHistoryActions({}, {}, { view = view.copy(selected = it) }, { clears++ },
            { view = view.copy(confirmAll = it) }, { clears++ }, {})
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    Box(Modifier.requiredSize(784.dp, 288.dp)) {
                        if (viewport) PlayHistoryViewport(theme, view, Locale.US, actions)
                        else Column(Modifier.verticalScroll(rememberScrollState())) {
                            PlayHistoryPanel(theme, view, Locale.US, actions)
                        }
                    }
                }
            }
        }
    }
}
