/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Exercise the real composition dependency without mounting a library or creating any game data. */
class HeaderUnitsInvalidationTest {
    @get:Rule val ui = createComposeRule()

    @Test fun equalFootersDoNotRecomposeButTallerAndRetiredFootersDo() {
        val units = HeaderUnits()
        val commits = mutableListOf<Int>()
        ui.setContent {
            val required = units.tallest
            SideEffect { commits.add(required) }
        }
        // Give each change a separate frame so batching cannot mask an unnecessary recomposition.
        fun change(expected: Int, update: HeaderUnits.() -> Unit) {
            ui.runOnIdle {
                units.update()
                assertEquals(expected, units.tallest)
            }
            ui.waitForIdle()
        }
        change(56) { report("first", 56) }
        change(56) { report("second", 56) }
        change(56) { retire("first") }
        change(56) { report("third", 42) }
        change(94) { report("third", 94) }
        change(94) { report("second", 60) }
        change(60) { retire("third") }
        change(0) { retire("second") }
        ui.runOnIdle { assertEquals(listOf(0, 56, 94, 60, 0), commits) }
    }
}
