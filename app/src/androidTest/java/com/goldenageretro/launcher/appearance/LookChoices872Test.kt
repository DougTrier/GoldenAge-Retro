/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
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
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Pure selector counters/identities; no preference, package, picker, network or device-state writes. */
@RunWith(AndroidJUnit4::class)
class LookChoices872Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val first = Any()
    private var owner by mutableStateOf(first)
    private val options = (0..21).map { LookOption872("stable-$it", "Property $it") }
    private val picked = mutableListOf<String>()

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    @Test fun initiallyFocusedKeyboardCancelNeverDispatchesAnOption() {
        mount()
        open()
        ui.onNodeWithText(ui.activity.getString(R.string.look872_cancel)).assertIsFocused().performKeyInput {
            keyDown(Key.Enter)
            keyUp(Key.Enter)
        }
        ui.onNodeWithText("Property 0").assertDoesNotExist()
        ui.runOnIdle { assertTrue(picked.isEmpty()) }
    }

    @Test fun ownerReplacementAndAbaCannotReviveAnOldOpening() {
        mount()
        open()
        ui.runOnIdle { owner = Any() }
        ui.onNodeWithText("Property 0").assertDoesNotExist()
        ui.runOnIdle { owner = first }
        ui.onNodeWithText("Property 0").assertDoesNotExist()
        val opening = LookOpening872(first, options, null) { picked.add(it) }
        assertFalse(opening.accepts(opening, Any()))
        opening.retire()
        assertFalse(opening.accepts(opening, first))
        ui.runOnIdle { assertTrue(picked.isEmpty()) }
    }

    @Test fun enlargedTextKeepsCancelPinnedAndLastExactIdentityReachable() {
        mount(1.5f)
        open()
        requireRenderedDialogFont1002(ui.onNodeWithText(ui.activity.getString(R.string.look872_cancel),
            useUnmergedTree = true), 1.5f, "chooser872")
        val cancel = ui.onNodeWithText(ui.activity.getString(R.string.look872_cancel)).assertIsDisplayed()
        assertTrue(cancel.fetchSemanticsNode().boundsInRoot.height >= theme.metric(MetricRole.ACTION))
        ui.onNodeWithText("Property 21").performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(listOf("stable-21"), picked) }
        ui.onNodeWithText("Property 0").assertDoesNotExist()
    }

    private fun open() {
        ui.onNodeWithText("Selector ▾").performClick()
        ui.waitUntil(5_000) { ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
            it.hasWindowFocus() &&
                (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
        } } }
    }

    private fun mount(scale: Float = 1f) {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                Box(Modifier.requiredSize(785.dp, 300.dp)) {
                    LookDropdown872(theme, "Selector", options, null, owner) { picked.add(it) }
                }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }
}
