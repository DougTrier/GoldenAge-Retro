/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.custom.CustomProviderPage
import com.goldenageretro.launcher.keys.RetroAchievementsPage
import com.goldenageretro.launcher.keys.SteamPage
import com.goldenageretro.launcher.scrape.ScraperPage
import com.goldenageretro.launcher.scrape.ScreenScraperCredentials
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import java.io.File
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual ordinary pages, no page scrolling or account/source action; disposable proof package only. */
@RunWith(AndroidJUnit4::class)
class ConnectedSettings875Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Before fun proofOnly() { assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName) }
    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    @Test fun achievementsOrdinaryFieldsAndActionAreWholeWithoutPageScrolling() {
        mount { RetroAchievementsPage(theme) }
        field(R.string.ra_user)
        field(R.string.ra_key)
        action(R.string.scraper_sign_in)
    }

    @Test fun steamOrdinaryFieldsAndActionAreWholeWithoutPageScrolling() {
        mount { SteamPage(theme) }
        field(R.string.steam_id)
        field(R.string.steam_key)
        action(R.string.scraper_sign_in)
    }

    @Test fun scraperOrdinaryFieldsOrUnavailableNoticeAreWholeWithoutPageScrolling() {
        mount { ScraperPage(theme, standalone = true) }
        if (ScreenScraperCredentials.available) {
            field(R.string.scraper_user)
            field(R.string.scraper_password)
            action(R.string.scraper_sign_in)
        } else {
            val node = ui.onNodeWithText(ui.activity.getString(R.string.scraper_not_in_build))
                .assertIsDisplayed().fetchSemanticsNode()
            assertEquals("Full unavailable notice", node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
        }
    }

    @Test fun customSourceCheckAndSaveAreWholeWithoutPageScrolling() {
        mount { CustomProviderPage(theme) }
        action(R.string.custom_check)
        action(R.string.custom_save)
    }

    @Test fun customDraftAndInvalidDefinitionSurviveSelectionWithoutPublishing() {
        val saved = File(ui.activity.filesDir, "custom-provider.json")
        assertFalse(saved.exists())
        mount { CustomProviderPage(theme) }
        val name = ui.activity.getString(R.string.custom_name)
        val header = ui.activity.getString(R.string.custom_header)
        val definition = ui.activity.getString(R.string.custom_definition)
        ui.onNodeWithContentDescription(name).performTextReplacement("875Proof")
        ui.onNodeWithContentDescription(header).performTextReplacement("X-API-Key")
        pick("Source ▾", "Definition")
        ui.onNodeWithContentDescription(definition).performTextReplacement("not-json")
        ui.onNodeWithText(ui.activity.getString(R.string.custom_check)).performClick()
        val refusal = ui.activity.getString(R.string.custom_not_json)
        ui.onNodeWithText(refusal).assertIsDisplayed()
        pick("Definition ▾", "Optional key")
        field(R.string.custom_key)
        ui.onNodeWithText(refusal).assertIsDisplayed()
        pick("Optional key ▾", "Source")
        ui.onNodeWithContentDescription(name).assertTextEquals("875Proof")
        ui.onNodeWithContentDescription(header).assertTextEquals("X-API-Key")
        pick("Source ▾", "Definition")
        ui.onNodeWithContentDescription(definition).assertTextEquals("not-json")
        assertFalse(saved.exists())
    }

    @Test fun enlargedCustomDefinitionKeepsItsActionsReachable() {
        mount(1.7f) { CustomProviderPage(theme) }
        pick("Source ▾", "Definition")
        ui.onNodeWithText(ui.activity.getString(R.string.custom_save)).performScrollTo()
        action(R.string.custom_save)
    }

    private fun field(label: Int) {
        val host = hasAnyDescendant(hasContentDescription(ui.activity.getString(label))) and
            SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)
        val node = checkNotNull(ui.onAllNodes(host, useUnmergedTree = true).fetchSemanticsNodes()
            .minByOrNull { it.size.width.toLong() * it.size.height }) { "Field focus host must exist" }
        assertEquals("Full field width", node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
        assertEquals("Full field host: ${ui.activity.getString(label)}",
            theme.metric(MetricRole.ACTION), node.boundsInRoot.height, 0.5f)
    }

    private fun action(label: Int) {
        val node = ui.onNodeWithText(ui.activity.getString(label)).assertIsDisplayed().fetchSemanticsNode()
        assertEquals("Full action: ${ui.activity.getString(label)}",
            theme.metric(MetricRole.ACTION), node.boundsInRoot.height, 0.5f)
    }

    private fun pick(button: String, choice: String) {
        ui.onNodeWithText(button).performClick()
        ui.waitUntil(5_000) { ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
            it.hasWindowFocus() &&
                (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
        } } }
        ui.onNodeWithText(choice).assertIsDisplayed().performClick()
    }

    private fun mount(fontScale: Float = 1f, content: @Composable () -> Unit) {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                Box(Modifier.requiredSize(785.dp, 300.dp)) { content() }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        ui.waitForIdle()
    }
}
