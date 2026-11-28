/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit keyboard-inset snapshots in the real scaffold; actual normal IME wiring is separate device evidence. */
@RunWith(AndroidJUnit4::class)
class AppearanceInput872Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Before fun proofOnly() { assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName) }
    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    @Test fun tightKeyboardViewportKeepsTheWholeEditorAndUndoWithoutShrinkingTargets() {
        mount(1)
        val node = ui.onNodeWithTag("input872-field").assertIsDisplayed()
        assertEquals(theme.metric(MetricRole.ACTION), node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
        val undo = ui.onNodeWithText("Undo").assertIsDisplayed()
        assertEquals(theme.metric(MetricRole.ACTION), undo.fetchSemanticsNode().boundsInRoot.height, 0.5f)
        ui.onNodeWithText(ui.activity.getString(R.string.look_title)).assertDoesNotExist()
        ui.onNodeWithText(ui.activity.getString(R.string.theming1052_elements) + " ▾").assertDoesNotExist()
    }

    @Test fun equallyShortViewportWithoutKeyboardKeepsItsNavigation() {
        mount(0)
        val selector = ui.onNodeWithText(ui.activity.getString(R.string.theming1052_elements) + " ▾").assertIsDisplayed()
        assertEquals(theme.metric(MetricRole.ACTION), selector.fetchSemanticsNode().boundsInRoot.height, 0.5f)
        ui.onNodeWithText(ui.activity.getString(R.string.look_title)).assertIsDisplayed()
    }

    private fun mount(keyboardBottom: Int) {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(785.dp, 80.dp)) {
                    AppearanceShell872(theme, owner = Unit, header = {
                        AppearancePanel872(theme) { Action("Undo", theme, compact = true) { } }
                    }, keyboardVisible = keyboardBottom > 0) {
                        AppearancePanel872(theme) {
                            Box(Modifier.testTag("input872-field").heightIn(min = theme.metric(MetricRole.ACTION).dp)) {
                                SignInField(theme, "Name", "872Proof", secret = false) { }
                            }
                        }
                    }
                }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }
}
