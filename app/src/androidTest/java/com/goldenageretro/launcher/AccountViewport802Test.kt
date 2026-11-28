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
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.keys.RetroAchievementsPage
import com.goldenageretro.launcher.keys.SteamPage
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual page geometry in an owned short slot; no service operation or real credentials. */
@RunWith(AndroidJUnit4::class)
class AccountViewport802Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun showAccount802(steam802: Boolean, large802: Boolean = false) {
        val context802 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", context802.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("account802-mode"))
        val theme802 = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity802 ->
            activity802.setContent {
                val density802 = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density802, if (large802) 2f else 1f)) {
                    Box(Modifier.size(384.dp, if (large802) 300.dp else 180.dp)) {
                        if (steam802) SteamPage(theme802) else RetroAchievementsPage(theme802)
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    private fun readableAccount802(steam802: Boolean) {
        val title802 = if (steam802) "PC and Steam" else "RetroAchievements"
        val layouts802 = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(title802).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts802) }
        assertEquals("ordinary title fits one full-width line", 1, layouts802.single().lineCount)
        val label802 = if (steam802) "Steam ID" else "Username"
        val field802 = ui.onNode(hasSetTextAction() and hasContentDescription(label802))
        field802.performScrollTo().assertIsDisplayed()
        val node802 = field802.fetchSemanticsNode()
        val density802 = ui.activity.resources.displayMetrics.density
        assertTrue("account input retains readable full-pane width", node802.size.width >= 300f * density802)
        assertTrue("input is fully revealable", node802.boundsInRoot.height >= node802.size.height - 1f)
        val keyLabel802 = if (steam802) "Steam Web API key" else "Web API key"
        val key802 = ui.onNode(hasSetTextAction() and hasContentDescription(keyLabel802))
        key802.performScrollTo().assertIsDisplayed()
        val keyNode802 = key802.fetchSemanticsNode()
        assertTrue("key input retains readable full-pane width", keyNode802.size.width >= 300f * density802)
        assertTrue("key input is fully revealable", keyNode802.boundsInRoot.height >= keyNode802.size.height - 1f)
        wholeAction802("Sign in")
    }

    private fun wholeAction802(label802: String) {
        val node802 = ui.onNodeWithText(label802).assertIsDisplayed().fetchSemanticsNode()
        assertTrue("whole action width", node802.boundsInRoot.width >= node802.size.width - 1f)
        assertTrue("whole action height", node802.boundsInRoot.height >= node802.size.height - 1f)
    }

    private fun retainsPublicDraft802(steam802: Boolean, large802: Boolean = false) {
        showAccount802(steam802, large802)
        val label802 = if (steam802) "Steam ID" else "Username"
        val public802 = if (steam802) "76561198000000000" else "viewport802"
        val field802 = ui.onNode(hasSetTextAction() and hasContentDescription(label802))
        field802.performScrollTo().performTextReplacement(public802)
        val details802 = if (steam802) "Your games" else "Your progress"
        wholeAction802(details802)
        ui.onNodeWithText(details802).performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.account_view_account)).assertIsDisplayed().performClick()
        field802.performScrollTo().assertTextEquals(public802)
        wholeAction802("Sign in")
    }

    @Test fun aAchievementsUsesReadableWidthInTheShortManualSlot() {
        showAccount802(false); readableAccount802(false)
    }

    @Test fun bSteamUsesReadableWidthInTheShortManualSlot() {
        showAccount802(true); readableAccount802(true)
    }

    @Test fun cAchievementsViewSwitchRetainsThePublicDraft() { retainsPublicDraft802(false) }

    @Test fun dSteamViewSwitchRetainsThePublicDraft() { retainsPublicDraft802(true) }

    @Test fun eAchievementsLargeTextKeepsDraftAndActionsReachable() { retainsPublicDraft802(false, true) }

    @Test fun fSteamLargeTextKeepsDraftAndActionsReachable() { retainsPublicDraft802(true, true) }
}
