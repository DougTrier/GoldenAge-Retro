/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.Theme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import com.goldenageretro.theme.ThemeResolver

// T-case coverage (baseline 649): IA-18.
@RunWith(AndroidJUnit4::class)
class ControllerPromptContainmentTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    // The actual app host, excluding text-selection handle/toolbar popup roots introduced by touch.
    private fun draftRoot() = composeTestRule.onNode(isRoot() and hasAnyDescendant(hasTestTag("draft")),
        useUnmergedTree = true)

    @Test
    fun testBackgroundPointerShielded() {
        var backgroundClicks by mutableIntStateOf(0)
        val token = Any()

        composeTestRule.setContent {
            ControllerQuestionLayer(
                theme = theme,
                question = token,
                onShown = {},
                onNotNow = {},
                foreground = { true }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("background")
                        .clickable { backgroundClicks++ }
                )
            }
        }

        // Real touch coordinates to test shielding, rather than semantic click on a hidden background
        composeTestRule.onMainRoot().performTouchInput { click(percentOffset(0.1f, 0.1f)) }

        composeTestRule.runOnIdle {
            assertEquals(0, backgroundClicks)
        }
    }

    @Test
    fun testNotNowTouchWorksExactlyOnce() {
        var notNowCount by mutableIntStateOf(0)
        var currentToken: Any? by mutableStateOf(Any())
        val initialToken = currentToken!!

        composeTestRule.setContent {
            ControllerQuestionLayer(
                theme = theme,
                question = currentToken,
                onShown = {},
                onNotNow = { expected ->
                    if (expected === currentToken) {
                        notNowCount++
                        currentToken = null // simulating retirement
                    }
                },
                foreground = { true }
            ) {
                Box(Modifier.fillMaxSize())
            }
        }

        // Touch input directly on the Not now button
        composeTestRule.onNodeWithText("Not now", useUnmergedTree = true).performTouchInput { click() }

        composeTestRule.runOnIdle {
            assertEquals(1, notNowCount)
        }

        // Even if we attempted another touch, token is null now so it shouldn't be interactable or process
        composeTestRule.onNodeWithText("Not now", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun testFocusCaptureAndReturn() {
        val backgroundFocusRequester = FocusRequester()
        var currentToken: Any? by mutableStateOf(null)
        var draftText by mutableStateOf("Draft")

        composeTestRule.setContent {
            ControllerQuestionLayer(
                theme = theme,
                question = currentToken,
                onShown = {},
                onNotNow = { currentToken = null },
                foreground = { true }
            ) {
                BasicTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    modifier = Modifier
                        .testTag("draft")
                        .focusRequester(backgroundFocusRequester)
                )
            }
        }

        // A touch-focused draft must surrender to the modal even before Android changes to keyboard input mode.
        composeTestRule.onNodeWithTag("draft").performTouchInput { click() }
        composeTestRule.runOnIdle { backgroundFocusRequester.requestFocus() }
        composeTestRule.onNodeWithTag("draft").assertIsFocused()

        //406: the append assertion requires an explicit initial caret; native focus alone places it at zero.
        composeTestRule.onNodeWithTag("draft").performTextInputSelection(androidx.compose.ui.text.TextRange(5))

        // Ensure typing works normally
        draftRoot().performKeyPress(
            androidx.compose.ui.input.key.KeyEvent(
                android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_A)
            )
        )
        draftRoot().performKeyPress(
            androidx.compose.ui.input.key.KeyEvent(
                android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_A)
            )
        )
        composeTestRule.runOnIdle { assertEquals("Drafta", draftText) }

        composeTestRule.runOnIdle { currentToken = Any() }
        composeTestRule.waitForIdle()

        // Assert Action is focused using merged actual Action semantics
        try {
            composeTestRule.waitUntil(5_000) {
                composeTestRule.onAllNodes(androidx.compose.ui.test.hasText("Not now") and isFocused())
                    .fetchSemanticsNodes().size == 1
            }
        } catch (failure: Throwable) {
            println(draftRoot().printToString())
            throw failure
        }
        composeTestRule.onNodeWithText("Not now").assertIsFocused()

        // Attempt key input while prompt owns focus
        draftRoot().performKeyPress(
            androidx.compose.ui.input.key.KeyEvent(
                android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_B)
            )
        )
        draftRoot().performKeyPress(
            androidx.compose.ui.input.key.KeyEvent(
                android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_B)
            )
        )

        // Assert draft text unchanged
        composeTestRule.runOnIdle { assertEquals("Drafta", draftText) }

        composeTestRule.runOnIdle { currentToken = null }
        composeTestRule.waitForIdle()

        // Assert focus is returned and typing works
        composeTestRule.onNodeWithTag("draft").assertIsFocused()

        draftRoot().performKeyPress(
            androidx.compose.ui.input.key.KeyEvent(
                android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_C)
            )
        )
        draftRoot().performKeyPress(
            androidx.compose.ui.input.key.KeyEvent(
                android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_C)
            )
        )
        composeTestRule.runOnIdle { assertEquals("Draftac", draftText) }
    }

    @Test
    fun testForegroundRefusalKeepsDraftFocus() {
        val draftFocus = FocusRequester()
        var question: Any? by mutableStateOf(null)
        composeTestRule.setContent {
            ControllerQuestionLayer(theme, question, onShown = {}, onNotNow = {}, foreground = { false }) {
                BasicTextField("Draft", {}, Modifier.testTag("draft").focusRequester(draftFocus))
            }
        }
        composeTestRule.runOnIdle { draftFocus.requestFocus() }
        composeTestRule.onNodeWithTag("draft").assertIsFocused()
        composeTestRule.runOnIdle { question = Any() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Not now").assertIsNotFocused()
        composeTestRule.onNodeWithTag("draft", useUnmergedTree = true).assertIsFocused()
        composeTestRule.runOnIdle { question = null }
        composeTestRule.onNodeWithTag("draft").assertIsFocused()
    }
}
