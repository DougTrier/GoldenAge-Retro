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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Controlled menu snapshots only; no file, account, peer, original preference or external activity writes. */
@RunWith(AndroidJUnit4::class)
class ManualMenu871Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val state = ManualWorkspaceState(true).apply { openTopic = "manual.panels"; goTo("panels") }
    private var view by mutableStateOf(ManualFollowView(desired = true, saved = true, loaded = true))
    private var toggles = 0
    private var closes = 0

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    @Test fun keyboardCancelHasInitialFocusAndDoesNotCloseOrWrite() {
        mount()
        open()
        ui.onNodeWithText(text(R.string.workspace871_cancel)).assertIsFocused().performKeyInput {
            keyDown(Key.Enter)
            keyUp(Key.Enter)
        }
        ui.onNodeWithText(text(R.string.workspace871_actions)).assertDoesNotExist()
        ui.runOnIdle { assertEquals(0, toggles); assertEquals(0, closes) }
    }

    @Test fun changedViewRetiresMenuAndReturningToOldValuesCannotReviveItsOpening() {
        mount()
        open()
        val old = view
        ui.runOnIdle { view = old.copy(desired = false) }
        ui.onNodeWithText(text(R.string.workspace871_actions)).assertDoesNotExist()
        ui.runOnIdle { view = old }
        ui.onNodeWithText(text(R.string.workspace871_actions)).assertDoesNotExist()
        val a = ManualBarFrame871(state, old, {}, {})
        val b = ManualBarFrame871(state, old, {}, {})
        val opening = ManualOpening871(a)
        assertFalse(opening.accepts(opening, b))
        opening.retire()
        assertFalse(opening.accepts(opening, a))
        ui.runOnIdle { assertEquals(0, toggles); assertEquals(0, closes) }
    }

    @Test fun largeTextKeepsPinnedCancelAndTheExplicitFollowActionReachable() {
        mount(1.5f)
        open()
        val cancel = ui.onNodeWithText(text(R.string.workspace871_cancel)).assertIsDisplayed()
        assertTrue(cancel.fetchSemanticsNode().boundsInRoot.height >= theme.metric(MetricRole.ACTION))
        val label = text(R.string.workspace_follow) + ": " + text(R.string.panels_on)
        val follow = ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        assertTrue(follow.fetchSemanticsNode().boundsInRoot.height >= theme.metric(MetricRole.ACTION))
        follow.performClick()
        ui.onNodeWithText(text(R.string.workspace871_actions)).assertDoesNotExist()
        ui.runOnIdle { assertEquals(1, toggles); assertEquals(0, closes) }
    }

    /** Galaxy S25 landscape (2026-11-25): the book choices join the compact row instead of costing a row of their own. */
    @Test fun shortWideManualCarriesTheBookChoicesInTheCompactRow() {
        assertTrue(inlinesManualBookActions(theme, 683.dp, 300.dp, 1f))
        assertFalse(inlinesManualBookActions(theme, 683.dp, 600.dp, 1f))
        assertFalse(inlinesManualBookActions(theme, 400.dp, 300.dp, 1f))
        assertTrue(inlinesManualBookActions(theme, 900.dp, 600.dp, 1f))
        var chosen: Boolean? = null
        mount { ManualBookActions(theme, resources = false) { chosen = it } }
        val more = ui.onNodeWithText(ui.activity.getString(R.string.workspace871_more, text(R.string.panels_on)))
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val help = ui.onNodeWithText(text(R.string.help_resources)).assertIsDisplayed()
        assertTrue(help.fetchSemanticsNode().boundsInRoot.top < more.bottom)
        help.performClick()
        ui.runOnIdle { assertEquals(true, chosen); assertEquals(0, toggles); assertEquals(0, closes) }
    }

    @Test fun fourThreeBookPlacementUsesTheSafeWindowAcrossTheToolbarHeightBoundary() {
        val width = 635.dp
        // The two page allocations straddle the old breakpoint as a row of controls wraps.
        assertTrue(inlinesManualBookActions(theme, width, 307.dp, 1f))
        assertFalse(inlinesManualBookActions(theme, width, 336.dp, 1f))
        fun inlineForWindow(height: Int, keyboard: Boolean = false) =
            inlinesManualBookActions(theme, width, manualBookArea(theme, height.dp, keyboard), 1f)
        // 1024 x 768 at 1.5 density, with 24 dp above and below the app.
        assertTrue(inlineForWindow(464))
        assertTrue(inlineForWindow(360))
        assertFalse(inlineForWindow(800))
        assertTrue(inlineForWindow(800, keyboard = true))
        assertFalse(inlineForWindow(800))
        assertFalse(inlinesManualBookActions(theme, 400.dp, manualBookArea(theme, 800.dp, true), 1f))
    }

    private fun text(id: Int) = ui.activity.getString(id)
    private fun open() {
        ui.onNodeWithText(ui.activity.getString(R.string.workspace871_more, text(R.string.panels_on))).performClick()
        ui.waitUntil(5_000) { ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
            it.hasWindowFocus() &&
                (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
        } } }
    }

    private fun mount(scale: Float = 1f, extras: @Composable () -> Unit = {}) {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                Box(Modifier.requiredSize(683.dp, 300.dp)) {
                    ManualToolbar871(theme, state, view, { id -> if (id === view.id) toggles++ }, { closes++ },
                        compactExtras = extras) {
                        error("This fixture must exercise the compact bar")
                    }
                }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }
}
