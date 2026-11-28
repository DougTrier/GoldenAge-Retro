/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * INV-820, baseline 1137: a wide list of choices takes as many columns as keep 200 dp each, at most three; any other list
 * one. On the Thor the seven Settings groups fit whole in three columns; in two, the last was under the fade.
 */
class ChoiceColumns1137Test {
    @Test fun aWideListTakesUpToThreeColumnsThatKeepTheirWidth1137() {
        assertEquals(3, choiceColumns(700.dp, wide = true))
        assertEquals(3, choiceColumns(1200.dp, wide = true))
        assertEquals(2, choiceColumns(450.dp, wide = true))
        assertEquals(1, choiceColumns(320.dp, wide = true))
        assertEquals(1, choiceColumns(80.dp, wide = true))
    }

    @Test fun aListThatIsNotWideIsOneColumn1137() {
        assertEquals(1, choiceColumns(1200.dp, wide = false))
    }
}
