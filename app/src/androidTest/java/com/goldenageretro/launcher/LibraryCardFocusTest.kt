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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Exercise the real shelf input and render lifetimes without opening a library. */
class LibraryCardFocusTest {
    @get:Rule val ui = createComposeRule()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Test fun downAndUpKeepCardContentsIdleAndRouteActionsToTheFocusedCard() {
        val actions = mutableListOf<String>()
        val renders = IntArray(2)
        val title = mutableStateOf("First")
        lateinit var input: InputModeManager
        lateinit var window: WindowInfo
        ui.setContent {
            val mode = LocalInputModeManager.current
            val info = LocalWindowInfo.current
            SideEffect { input = mode; window = info }
            Column {
                repeat(2) { index ->
                    val label = if (index == 0) title.value else "Second"
                    ShelfCardFrame(
                        theme, Modifier.testTag("card$index").height(80.dp), primary = false, active = false,
                        ticked = null, selectionOccurrence = null, open = label,
                        onOptions = { actions += "options $label" }, onOpen = { actions += "open $label" },
                    ) {
                        SideEffect { renders[index]++ }
                        Copy(label, theme)
                    }
                }
            }
        }
        val first = ui.onNodeWithTag("card0")
        val second = ui.onNodeWithTag("card1")
        // A touch-only start can leave combinedClickable outside keyboard traversal.
        ui.waitForIdle()
        ui.waitUntil(10_000) { window.isWindowFocused }
        ui.runOnIdle { assertTrue(input.requestInputMode(InputMode.Keyboard)) }
        first.assertHasClickAction().performSemanticsAction(SemanticsActions.RequestFocus)
        first.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        second.assertIsFocused().performKeyInput { pressKey(Key.ButtonSelect); pressKey(Key.DirectionUp) }
        first.assertIsFocused()
        ui.runOnIdle {
            assertEquals(listOf(1, 1), renders.toList())
            assertEquals(listOf("options Second"), actions)
            title.value = "Renamed"
        }
        ui.onNodeWithText("Renamed", useUnmergedTree = true).assertIsDisplayed()
        first.assertIsFocused().assertContentDescriptionEquals("Renamed").performClick()
        ui.runOnIdle { assertEquals(listOf("options Second", "open Renamed"), actions) }
    }

    @Test fun selectionReplacementCancelsAHeldPressAndKeepsChildActionsIndependent() {
        val owner = mutableStateOf(Any())
        val opened = mutableListOf<Any>()
        var childActions = 0
        ui.setContent {
            val rendered = owner.value
            ShelfCardFrame(
                theme, Modifier.height(140.dp).testTag("card"), primary = false, active = false,
                ticked = true, selectionOccurrence = rendered, open = "Pick",
                onOptions = {}, onOpen = { opened += rendered },
            ) {
                Box(Modifier.weight(1f).fillMaxSize())
                OwnedAction("Details", theme, rendered, compact = true) { childActions++ }
            }
        }
        val card = ui.onNodeWithTag("card")
        card.assertHasClickAction().performTouchInput { down(center.copy(y = 12f)) }
        ui.runOnIdle { owner.value = Any() }
        ui.waitForIdle()
        card.performTouchInput { up() }
        ui.runOnIdle { assertTrue(opened.isEmpty()) }
        card.performTouchInput { down(center.copy(y = 12f)); up() }
        ui.onNodeWithText("Details").assertIsDisplayed().performClick()
        ui.runOnIdle {
            assertSame(owner.value, opened.single())
            assertEquals(1, childActions)
        }
    }

    @Test fun queuedActionsCannotChangeMeaningBeforeTheNextComposition() {
        val vm = LibraryBrowserViewModel().apply { setSelecting(true) }
        fun authority() = PlayWithAuthority(Any(), "", false, LocalSearchScope.GAMES, null, 0, null, 0L)
        val rendered = authority()
        var live = rendered
        val token = Any()
        var currentToken = token
        var attempts = 0
        val allowed = mutableListOf<String>()
        lateinit var window: WindowInfo
        ui.setContent {
            val selecting = vm.state.collectAsState().value.selecting
            val drawn = token.takeIf { selecting }
            val info = LocalWindowInfo.current
            SideEffect { window = info }
            fun dispatch(action: String) {
                attempts++
                if (acceptsLibraryCardAction(drawn, vm.current.selecting, currentToken, rendered, live)) {
                    allowed += action
                }
            }
            ShelfCardFrame(
                theme, Modifier.height(140.dp).testTag("card"), primary = false, active = false,
                ticked = null, selectionOccurrence = drawn, open = if (selecting) "Pick" else "Open",
                onOptions = { dispatch("options") }, onOpen = { dispatch("open") },
            ) {
                if (drawn != null) OwnedAction("Details", theme, drawn, compact = true) { dispatch("details") }
                else Copy("Browse", theme)
            }
        }
        ui.waitForIdle()
        ui.waitUntil(10_000) { window.isWindowFocused }
        val card = ui.onNodeWithTag("card")
        val tick = checkNotNull(card.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val details = checkNotNull(ui.onNodeWithText("Details").fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action)
        ui.runOnIdle {
            tick(); details()
            assertEquals(listOf("open", "details"), allowed)
            allowed.clear()
            // All these releases reach the original handlers before Compose can retire them.
            vm.setSelecting(false)
            tick(); details()
            vm.setSelecting(true)
            live = authority()
            tick(); details()
            live = rendered
            currentToken = Any()
            tick(); details()
            assertEquals(8, attempts)
            assertTrue(allowed.isEmpty())
            vm.setSelecting(false)
        }
        val ordinary = card.assertContentDescriptionEquals("Open").fetchSemanticsNode().config
        val open = checkNotNull(ordinary[SemanticsActions.OnClick].action)
        val options = checkNotNull(ordinary[SemanticsActions.OnLongClick].action)
        ui.runOnIdle {
            open(); options()
            assertEquals(listOf("open", "options"), allowed)
            allowed.clear()
            live = authority()
            open(); options()
            live = rendered
            vm.setSelecting(true)
            open(); options()
            assertEquals(14, attempts)
            assertTrue(allowed.isEmpty())
        }
    }

    @Test fun leavingSearchOrSelectionRetiresOnlyTheDepartingRegistration() {
        val id = UUID.randomUUID()
        val key = id.toString()
        val query = LibraryQueryContext("title", null, 0)
        val first = QueryOccurrence(query)
        val next = QueryOccurrence(query)
        val renders = mutableMapOf<String, ProofCardRender>()
        val counts = mutableStateMapOf<UUID, Int>()
        val original = mutableStateOf(true)
        val replacing = mutableStateOf(false)
        val selecting = mutableStateOf(true)
        ui.setContent {
            if (original.value) {
                rememberCardProof(first, key, renders)
                if (selecting.value) RegisterSelectionCard(null, id, counts)
            }
            if (replacing.value) {
                rememberCardProof(next, key, renders)
                if (selecting.value) RegisterSelectionCard(null, id, counts)
            }
        }
        ui.runOnIdle {
            assertSame(first, renders.getValue(key).occurrence)
            assertEquals(1, counts.getValue(id))
            replacing.value = true
        }
        ui.runOnIdle {
            assertSame(next, renders.getValue(key).occurrence)
            assertEquals(2, counts.getValue(id))
            original.value = false
        }
        ui.runOnIdle {
            assertSame(next, renders.getValue(key).occurrence)
            assertEquals(1, counts.getValue(id))
            selecting.value = false
        }
        ui.runOnIdle {
            assertTrue(counts.isEmpty())
            assertSame(next, renders.getValue(key).occurrence)
            replacing.value = false
        }
        ui.runOnIdle { assertTrue(renders.isEmpty()) }
    }
}
