/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import java.text.NumberFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Renders the real keyboard-on-request search field without starting voice capture or accessing a library. */
@RunWith(AndroidJUnit4::class)
class LibraryListeningLayoutTest {
    @get:Rule val ui = createComposeRule()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val search = context.getString(R.string.a11y510_search_field)
    private val status = context.getString(R.string.voice_listening)
    private val instructions = context.getString(R.string.browser_listening)
    private val listening = mutableStateOf(false)
    private val primary = FocusRequester()
    private lateinit var mode: InputModeManager

    @Test fun refreshingThePlatformKeepsTheEditorAndUsesTheLatestSearchHandlers() {
        val generation = mutableStateOf(0)
        val words = mutableStateOf("Mario")
        val events = mutableListOf<String>()
        ui.setContent {
            val at = generation.value
            val voice = rememberTalkHold(enabled = { false }) {}
            CompositionLocalProvider(LocalPrimary provides primary) {
                LibraryTopChrome(
                    theme, 4.dp, lettersMode = false, query = null, matchGroup = null, letter = null,
                    orderedMatches = null, lettersWithGames = null, narrow = false, words = words.value,
                    talk = voice.controller.talk, voice = voice, searchFirst = false, matchSorted = false,
                    matchedNotEmpty = false, order = null, view = null, viewCount = at.toLong(),
                    numbers = NumberFormat.getIntegerInstance(), inlineShelfLabel = if (at == 2) "Apps" else null,
                    onHideLetters = {}, onPickLetter = {}, onFocusSearch = { events += "focus-$at" },
                    onShowLetters = { events += "letters-$at" }, onSubmitSearch = { events += "submit-$at" },
                    onEditWords = { events += "edit-$at-$it"; words.value = it },
                    onRestoreRanking = {}, onPlatformHeight = {}, onOpenPlatformPicker = {},
                )
            }
        }
        val field = ui.onNode(hasContentDescription(search), useUnmergedTree = true)
        val editorId = field.fetchSemanticsNode().id
        ui.runOnIdle { generation.value = 1 }
        field.performTouchInput { click() }
        field.performImeAction()
        val jump = ui.onNode(hasContentDescription(context.getString(R.string.browser_letters_name)))
        jump.performClick()
        ui.runOnIdle {
            assertTrue(events.toString(), "focus-1" in events)
            assertTrue(events.toString(), "submit-1" in events)
            assertTrue(events.toString(), "letters-1" in events)
            generation.value = 2
        }
        jump.assertDoesNotExist()
        assertEquals(editorId, field.fetchSemanticsNode().id)
        field.performTextReplacement("Golf")
        ui.runOnIdle {
            // Showing or hiding the Android IME can deliver another focus callback after the edit.
            assertEquals(listOf("edit-2-Golf"), events.filter { it.startsWith("edit-") })
            assertEquals("Golf", words.value)
            generation.value = 3
        }
        jump.performClick()
        ui.runOnIdle {
            assertEquals(listOf("letters-1", "letters-3"), events.filter { it.startsWith("letters-") })
            assertEquals(listOf("submit-1"), events.filter { it.startsWith("submit-") })
        }
    }

    private fun mount(query: String) {
        ui.setContent {
            val input = LocalInputModeManager.current
            SideEffect { mode = input }
            CompositionLocalProvider(
                LocalPrimary provides primary,
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Box(Modifier.requiredSize(280.dp, 156.dp)) {
                    SearchField(theme, query, listening.value, onFocus = {}, onSubmit = {}, primary = true,
                        onWords = { error("Voice status must not edit the query") }, onFocused = {})
                }
            }
        }
    }

    @Test fun listeningWithAnExistingQueryKeepsKeyboardFocusAndNeverCoversTheWords() {
        val query = "Pinball"
        mount(query)
        ui.runOnIdle { assertTrue(mode.requestInputMode(InputMode.Keyboard)) }
        ui.runOnIdle { primary.requestFocus() }
        fun focus() = ui.onNode(isFocused(), useUnmergedTree = true).fetchSemanticsNode().id
        val owner = focus()
        val field = ui.onNode(hasContentDescription(search), useUnmergedTree = true)
        val before = field.assertIsDisplayed().fetchSemanticsNode()
        val bounds = before.boundsInRoot
        ui.runOnIdle { listening.value = true }
        val during = field.assertIsDisplayed().fetchSemanticsNode()
        assertEquals(owner, focus())
        assertEquals(before.id, during.id)
        assertEquals(query, during.config[SemanticsProperties.EditableText].text)
        assertEquals(bounds, during.boundsInRoot)
        ui.onNodeWithText(instructions).assertDoesNotExist()
        val label = ui.onNodeWithText(status, useUnmergedTree = true).assertIsDisplayed()
        label.assertWholeLabel(status)
        val visible = label.fetchSemanticsNode()
        assertTrue("Listening overlaps the query", visible.boundsInRoot.top >= during.boundsInRoot.bottom)
        assertEquals(visible.size.height.toFloat(), visible.boundsInRoot.height, 0.5f)
        assertEquals(visible.size.width.toFloat(), visible.boundsInRoot.width, 0.5f)
        ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            useUnmergedTree = true).assertExists()
        ui.runOnIdle { listening.value = false }
        ui.onNodeWithText(status).assertDoesNotExist()
        val after = field.assertIsDisplayed().fetchSemanticsNode()
        assertEquals(owner, focus())
        assertEquals(before.id, after.id)
        assertEquals(bounds, after.boundsInRoot)
        assertEquals(query, after.config[SemanticsProperties.EditableText].text)
    }

    @Test fun anEmptyQueryKeepsTheFullListeningInstructionsInTheHintSlot() {
        mount("")
        val hint = context.getString(R.string.browser_search)
        ui.onNodeWithText(hint).assertIsDisplayed()
        ui.runOnIdle { listening.value = true }
        ui.onNodeWithText(hint).assertDoesNotExist()
        ui.onNodeWithText(status).assertDoesNotExist()
        ui.onNodeWithText(instructions, useUnmergedTree = true).assertIsDisplayed().assertWholeLabel(instructions)
        ui.runOnIdle { listening.value = false }
        ui.onNodeWithText(hint).assertIsDisplayed()
    }
}
