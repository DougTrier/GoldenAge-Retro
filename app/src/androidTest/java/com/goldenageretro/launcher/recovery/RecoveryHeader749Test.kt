/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real compiled recovery headers at compact width; local text scaling, no system/daily-app changes. */
@RunWith(AndroidJUnit4::class)
class RecoveryHeader749Test {
    @get:Rule val ui = createComposeRule()

    @Before fun explicit749OperatorOnly() {
        assertEquals("com.goldenageretro.launcher.proof", InstrumentationRegistry.getInstrumentation().targetContext.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("recovery749-mode"))
    }

    @Test fun helpReturnControlIsReadableAndReturnsAtCompactWidth() {
        show749(1f)
        verify749Header("Offline help", "Safe mode help")
    }

    @Test fun appsRefreshAndReturnControlsAreReadableAtCompactWidth() {
        show749(1f)
        verify749Header("Open an app", "Installed applications", refresh = true)
    }

    @Test fun bothHeadersRemainReadableAndOperableAtDoubleTextScale() {
        show749(2f)
        verify749Header("Offline help", "Safe mode help")
        verify749Header("Open an app", "Installed applications", refresh = true)
    }

    private fun show749(scale: Float) {
        ui.setContent {
            val density = LocalDensity.current
            Box(Modifier.width(320.dp).heightIn(max = 380.dp).fillMaxHeight()) {
                CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                    RecoveryScreen(tryAgain = {})
                }
            }
        }
    }

    private fun scroll749To(text: String) {
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToNode(hasText(text))
    }

    private fun verify749Header(choice: String, title: String, refresh: Boolean = false) {
        scroll749To(choice)
        ui.onNodeWithText(choice).assertIsDisplayed().performClick()
        scroll749To(title)
        readable749("◀ Safe mode menu")
        if (refresh) readable749("Refresh")
        scroll749To("◀ Safe mode menu")
        ui.onNodeWithText("◀ Safe mode menu").assertIsDisplayed().performClick()
        scroll749To("Offline help")
        ui.onNodeWithText("Offline help").assertIsDisplayed()
        ui.onNodeWithText("Open an app").assertExists()
    }

    private fun readable749(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("one actual label layout", 1, layouts.size)
        assertTrue("recovery label must not become a vertical strip: $label", layouts.single().lineCount <= 2)
        assertFalse("recovery label must not clip its text: $label", layouts.single().hasVisualOverflow)
    }
}
