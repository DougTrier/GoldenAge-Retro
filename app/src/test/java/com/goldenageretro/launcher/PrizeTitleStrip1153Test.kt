/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-840: the title strip sits where Doug marked it, on the base bar, clear of the buttons, the logo and the tray. */
class PrizeTitleStrip1153Test {
    private val strip = CabinetArt.titleStrip

    @Test fun theStripIsOnTheBaseBarClearOfEverythingLive() {
        assertTrue("inside the picture", strip.left >= 0f && strip.right <= CabinetArt.WIDTH && strip.bottom <= CabinetArt.HEIGHT)
        assertTrue("under the buttons", strip.top >= CabinetArt.deck.bottom)
        assertTrue("under the logo", strip.top >= CabinetArt.logo.bottom)
        assertTrue("left of the tray", strip.right <= CabinetArt.tray.left)
        assertTrue("wide enough for a long name", strip.width >= CabinetArt.WIDTH * 0.45f)
        assertTrue("tall enough for letters a picture-pixel 30 high", strip.height >= 40f)
    }
}
