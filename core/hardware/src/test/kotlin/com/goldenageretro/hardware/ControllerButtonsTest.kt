/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import com.goldenageretro.hardware.ControllerButtons.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

/** Learning a controller's Y button once (Doug's "Ask once", INV-179). Codes are Android's BUTTON_X (99) and BUTTON_Y (100). */
class ControllerButtonsTest {
    private val x = 99
    private val y = 100
    private val buttons = ControllerButtons(x, y)

    @Test
    fun `an unknown controller is asked once, on its first X or Y press`() {
        assertEquals(Decision.Ask("odin"), buttons.decide("odin", x, down = true, known = null, asking = null, declined = false))
        assertEquals("its release is part of the question", Decision.Swallow, buttons.decide("odin", x, false, null, null, false))
    }

    @Test
    fun `the press made while asked is the answer, taken on release`() {
        assertEquals(Decision.Swallow, buttons.decide("odin", x, true, null, asking = "odin", declined = false))
        assertEquals(Decision.Learned("odin", x), buttons.decide("odin", x, false, null, asking = "odin", declined = false))
    }

    @Test
    fun `a controller whose Y sends X has the two swapped everywhere`() {
        assertEquals(Decision.Pass(y), buttons.decide("odin", x, true, known = x, asking = null, declined = false))
        assertEquals(Decision.Pass(x), buttons.decide("odin", y, true, known = x, asking = null, declined = false))
    }

    @Test
    fun `a controller whose Y sends Y is passed unchanged`() {
        assertEquals(Decision.Pass(y), buttons.decide("pad", y, true, known = y, asking = null, declined = false))
        assertEquals(Decision.Pass(x), buttons.decide("pad", x, true, known = y, asking = null, declined = false))
    }

    @Test
    fun `other keys, keyboards and a declined question are never changed`() {
        assertEquals(Decision.Pass(96), buttons.decide("odin", 96, true, known = x, asking = null, declined = false))
        assertEquals("not from a controller", Decision.Pass(x), buttons.decide(null, x, true, null, null, false))
        assertEquals("Not now this session", Decision.Pass(x), buttons.decide("odin", x, true, null, null, declined = true))
    }

    @Test
    fun `while one controller is asked, another controller's X and Y do nothing`() {
        assertEquals(Decision.Swallow, buttons.decide("pad", y, true, known = y, asking = "odin", declined = false))
    }
}
