/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ShellFocusGroupTest {
    @get:Rule val ui = createComposeRule()

    @Test fun emptyShellCannotTakeFocusBeforeCardsAppear() {
        val entry = FocusRequester()
        val ready = mutableStateOf(false)
        ui.setContent {
            Column(Modifier.fillMaxSize().focusRequester(entry).shellFocusGroup(cinemaOpen = false)) {
                if (ready.value) {
                    Box(Modifier.size(48.dp).testTag("first").focusable())
                    Box(Modifier.size(48.dp).testTag("next").focusable())
                }
            }
        }
        ui.runOnIdle {
            assertFalse(entry.requestFocus())
            ready.value = true
        }
        ui.runOnIdle { assertTrue(entry.requestFocus()) }
        ui.onNodeWithTag("first").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        ui.onNodeWithTag("next").assertIsFocused()
    }

    @Test fun cinemaBlocksEntryUntilDismissed() {
        val card = FocusRequester()
        val cinema = mutableStateOf(true)
        ui.setContent {
            Box(Modifier.fillMaxSize().shellFocusGroup(cinema.value)) {
                Box(Modifier.size(48.dp).focusRequester(card).testTag("card").focusable())
            }
        }
        ui.runOnIdle {
            assertFalse(card.requestFocus())
            cinema.value = false
        }
        ui.runOnIdle { assertTrue(card.requestFocus()) }
        ui.onNodeWithTag("card").assertIsFocused()
    }
}
