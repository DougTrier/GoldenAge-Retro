/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T85 (INV-85, baseline 651): an animated background moves only while its screen is in front with Android's animations
 * on; with Reduce motion, in the background or during a game (Goldenage not in front) it is a still. A still picture
 * never moves.
 */
class BackdropMotionTest {
    @Test fun anAnimatedPictureMovesOnlyInFrontWithAnimationsOn() {
        assertTrue(BackdropMotion.plays(animated = true, animatorScale = 1f, inFront = true))
        assertTrue(BackdropMotion.plays(animated = true, animatorScale = 0.5f, inFront = true))
    }

    @Test fun reduceMotionTheBackgroundAndAStillPictureNeverMove() {
        assertFalse("Reduce motion", BackdropMotion.plays(animated = true, animatorScale = 0f, inFront = true))
        assertFalse("not in front, as during a game", BackdropMotion.plays(animated = true, animatorScale = 1f, inFront = false))
        assertFalse("a still picture", BackdropMotion.plays(animated = false, animatorScale = 1f, inFront = true))
        assertFalse("an unreadable setting is not permission to move", BackdropMotion.plays(true, Float.NaN, true))
    }
}
