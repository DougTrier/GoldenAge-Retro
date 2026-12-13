/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** No installer or network. Exercise a press spanning two admissions of the same version at the same path. */
class UpdateChoiceActionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun heldInstallCannotAuthorizeReplacementAndNextTapUsesCurrentAdmission() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        fun ready() = FriendUpdateState.Ready("1.0", File("candidate.apk"), Admission.Admitted(2, "a".repeat(64), 1))
        val current = mutableStateOf(ready())
        val second = ready()
        val chosen = mutableListOf<FriendUpdateState.Ready>()
        ui.setContent {
            UpdateChoiceAction(current.value, "Install", theme, primary = true) { chosen.add(it) }
        }
        val install = ui.onNodeWithText("Install")
        install.performTouchInput { down(center) }
        ui.runOnIdle { current.value = second }
        install.performTouchInput { up() }
        ui.runOnIdle { assertTrue(chosen.isEmpty()) }
        install.performTouchInput { down(center); up() }
        ui.runOnIdle { assertEquals(listOf(second), chosen) }
    }
}
