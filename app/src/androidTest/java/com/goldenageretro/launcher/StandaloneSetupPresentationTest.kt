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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Empty-list recovery is reachable without choosing a core, writing a default or starting an emulator. */
class StandaloneSetupPresentationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private var picks = 0
    private var confirms = 0
    private var refreshed: Any? = null
    private val rendered = Any()

    @Before fun proofOnly() { assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName) }
    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent {} } }

    private fun showEmpty() {
        val preferences = LaunchChoiceSnapshot(UUID.randomUUID(), 1, UUID.randomUUID().toString(), "nintendo-64",
            UUID.randomUUID(), 1, LaunchPreference(null, null, null, 1), LaunchPreference(null, null, null, 1))
        val choices = RouteChoices(preferences, emptyList(), RouteChoiceReason.Unchosen)
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { it.setContent {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                PlayWithBody(theme, LibraryPlayWithState.Ready(choices), rendered,
                    onPick = { _, _ -> picks++ }, onConfirm = { confirms++ }, onScope = { _, _ -> },
                    onAsk = {}, onRetryRead = { refreshed = it })
            }
        } }
        ui.waitForIdle()
        ui.waitUntil(5_000) { ui.activity.window.decorView.hasWindowFocus() }
    }

    @Test fun emptyChooserOffersStandaloneRecoveryWithoutLaunchingOrChoosingACore() {
        showEmpty()
        assertTrue(ui.onAllNodesWithText("RetroArch is optional", substring = true).fetchSemanticsNodes().isNotEmpty())
        ui.onNodeWithText("Add installed emulator…").performScrollTo().performClick()
        ui.waitForIdle()
        ui.onNodeWithText("Choose an emulator for this platform", substring = true).assertExists()
        ui.waitUntil(5_000) { ui.activity.window.decorView.hasWindowFocus() }
        ui.onNodeWithText("Back to emulators").performScrollTo().performClick()
        ui.onNodeWithText("Refresh emulators").performScrollTo().performClick()
        ui.waitForIdle()
        assertSame(rendered, refreshed)
        assertEquals(0, picks)
        assertEquals(0, confirms)
    }
}
