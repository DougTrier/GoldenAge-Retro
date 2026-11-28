/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.workspace
import com.goldenageretro.persistence.ManualPlace
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Which key leaves the Manual's focused search field (baseline 190 C3; INV-19/23/307), on the actual shell and Manual
 * page, the field focused by a real tap. Compose's text field keeps a keyboard's arrow as text navigation, and moves
 * focus out of itself only for a D-pad key from a real D-pad device (pinned foundation 1.12.1
 * `interceptDPadAndMoveFocus`): a keyboard's `DPAD_DOWN` stays in the field, and a controller's moves focus out of it.
 * Without a D-pad device on the image, 02 is BLOCKED and names the devices.
 */
@RunWith(AndroidJUnit4::class)
class ManualDpadDeliveryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val input = ManualRevealInput(ui) { manual.reading }

    @After fun dispose() = manual.dispose()

    private fun fieldFocused() = manual.field().config.getOrNull(SemanticsProperties.Focused) == true

    /** The Manual shown on the case's own slot and keeper, its search field focused by one real finger tap. */
    private fun focusedField(name: String) {
        val slot = workspace(name)
        manual.show(place = ManualPlace(), keeper = manual.keeper(slot), workspace = slot)
        manual.await("the Manual's search field is shown") { runCatching { manual.field() }.isSuccess }
        input.tap(manual.field())
        manual.await("a touch focuses the field") { fieldFocused() }
    }

    // 01
    @Test fun aKeyboardsArrowKeyStaysInTheFocusedSearchField() {
        focusedField("dpad190.01")
        input.key(KeyEvent.KEYCODE_DPAD_DOWN)
        ui.waitForIdle()
        assertTrue("a keyboard's arrow key stays in the focused search field as text navigation", fieldFocused())
    }

    // 02
    @Test fun aControllersDpadMovesFocusOutOfTheFocusedSearchField() {
        focusedField("dpad190.02")
        val device = input.dpad(KeyEvent.KEYCODE_DPAD_DOWN)
        ui.waitForIdle()
        assertTrue("a controller's D-pad moves focus out of the focused search field (device $device)",
            !fieldFocused())
    }
}
