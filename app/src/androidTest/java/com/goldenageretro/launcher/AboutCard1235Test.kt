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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.update.UpdateFeed
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Baseline 1235: About and Update in the Settings header, and the About card. Opens nothing outside the app. */
@RunWith(AndroidJUnit4::class)
class AboutCard1235Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    private fun text(id: Int) = ui.activity.getString(id)

    @Test fun settingsShowsAboutThenUpdateBeforeTheGroupList() {
        val sections = mutableListOf<String>()
        ui.activityRule.scenario.onActivity { it.setContent {
            SettingsTiles(theme, openHomeSettings = { true }, review = null) { sections += it }
        } }
        val about = ui.onNodeWithText(text(R.string.about1235_button)).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("this build names a release source", UpdateFeed.available)
        val update = ui.onNodeWithText(text(R.string.about1235_update)).assertIsDisplayed()
        val updateBounds = update.fetchSemanticsNode().boundsInRoot
        assertTrue("Update is to the right of About", updateBounds.left > about.left)
        update.performClick()
        ui.runOnIdle { assertEquals(listOf("updates"), sections) }
        ui.onNodeWithText(text(R.string.about1235_button)).performClick()
        ui.onNodeWithText(text(R.string.about1235_by)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.about1235_close)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.about1235_by)).assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf("updates"), sections) }
    }

    @Test fun theCardNamesTheAppItsMakerVersionBuildAndEveryLinkWithItsAddress() {
        val opened = mutableListOf<String>()
        var closed = 0
        ui.activityRule.scenario.onActivity { it.setContent {
            AboutCard1235(theme, onClose = { closed++ }, open = { _, url -> opened += url; true })
        } }
        ui.onNodeWithText(text(R.string.brand_wordmark)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.about1235_by)).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.about1235_version, BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE)).assertIsDisplayed()
        val every = AboutLinks1235.support + AboutLinks1235.project + AboutLinks1235.contact
        for (link in every) {
            ui.onNodeWithText(link.shown).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(text(link.label)).performScrollTo().performClick()
        }
        ui.runOnIdle {
            assertEquals(every.map { it.url }, opened)
            assertEquals(0, closed)
        }
    }

    @Test fun withNoBrowserTheCardSaysSoKeepsTheAddressAndStaysOpen() {
        var closed = 0
        ui.activityRule.scenario.onActivity { it.setContent {
            AboutCard1235(theme, onClose = { closed++ }, open = { _, _ -> false })
        } }
        val coffee = AboutLinks1235.support.last()
        ui.onNodeWithText(text(coffee.label)).performScrollTo().performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.about1235_no_browser, coffee.shown)).performScrollTo()
            .assertIsDisplayed()
        // The card stays open: its heading is still there (scrolled above), and nothing closed it.
        ui.onNodeWithText(text(R.string.about1235_by)).assertExists()
        ui.runOnIdle { assertEquals(0, closed) }
        ui.onNodeWithText(text(R.string.about1235_close)).performScrollTo().performClick()
        ui.runOnIdle { assertEquals(1, closed) }
    }

    /** With no email app the card says so with the address, and stays open (Doug, 2026-11-25). */
    @Test fun withNoEmailAppTheCardSaysSoAndKeepsTheAddress() {
        var closed = 0
        ui.activityRule.scenario.onActivity { it.setContent {
            AboutCard1235(theme, onClose = { closed++ }, open = { _, _ -> false })
        } }
        val email = AboutLinks1235.contact
        ui.onNodeWithText(text(email.label)).performScrollTo().performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.about1235_no_email, email.shown)).performScrollTo()
            .assertIsDisplayed()
        ui.runOnIdle { assertEquals(0, closed) }
    }
}
