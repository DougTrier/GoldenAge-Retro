/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.hardware.*
import org.junit.Assert.*
import org.junit.Test

/**406: incomplete geometry or observation must never manufacture a display role. */
class InitialMainDisplayTest {
    private val unknown = Observed.Unknown(UnknownReason.NotExposed)
    private val device = DeviceFields(unknown, unknown, unknown, unknown, unknown, unknown)
    private fun display(id: Int, width: Int, height: Int) = DisplayObservation(id, id == 0, true, unknown,
        Observed.Known(DisplayState.On), false, id != 0, false, unknown, unknown,
        Observed.Known(DisplayMode(width, height, 60f)), unknown, unknown, unknown, unknown)
    private fun observation(vararg displays: DisplayObservation) = CapabilityObservation(device, displays.toList(), 0,
        InputObservation(0, 0, false, unknown))

    @Test fun largerAreaIsIndependentOfEnumerationDefaultIdAndRotation() {
        val small = display(0, 1240, 1080)
        val large = display(7, 1920, 1080)
        assertEquals(7, initialLargerMain(observation(small, large), 0))
        assertEquals(7, initialLargerMain(observation(large, small), 0))
        assertEquals(7, initialLargerMain(observation(small, display(7, 1080, 1920)), 0))
        assertNull(initialLargerMain(observation(small, large), 7))
    }

    @Test fun tiedUnknownAndNonPositiveDimensionsRetainTheWorkingScreen() {
        val small = display(0, 1080, 1240)
        assertNull(initialLargerMain(observation(small, display(7, 1240, 1080)), 0))
        assertNull(initialLargerMain(observation(small, display(7, 1920, 1080).copy(currentMode = unknown)), 0))
        assertNull(initialLargerMain(observation(small, display(7, 0, 1080)), 0))
        assertNull(initialLargerMain(observation(small, display(7, -1, 1080)), 0))
    }

    @Test fun inaccessibleSleepingOrUncertainDestinationsCannotBeChosen() {
        val small = display(0, 1240, 1080)
        val large = display(7, 1920, 1080)
        listOf(large.copy(private = true), large.copy(valid = false),
            large.copy(state = Observed.Known(DisplayState.Off)), large.copy(state = Observed.Known(DisplayState.Doze)),
            large.copy(state = unknown)).forEach {
            assertNull(initialLargerMain(observation(small, it), 0))
        }
    }

    @Test fun absentSourceSingleScreenAndMoreThanTwoScreensAreNotAnInitialPair() {
        val small = display(0, 1240, 1080)
        val large = display(7, 1920, 1080)
        assertNull(initialLargerMain(observation(small), 0))
        assertNull(initialLargerMain(observation(small, large), 4))
        assertNull(initialLargerMain(observation(small, large, display(9, 2400, 1800)), 0))
    }

    @Test fun truncatedDisplayInventoryCannotProveExactlyTwoUsableScreens() {
        val partial = observation(display(0, 1240, 1080), display(7, 1920, 1080)).copy(displayOverflow = 1)
        assertNull(initialLargerMain(partial, 0))
    }

    @Test fun areaArithmeticDoesNotOverflowAnInt() {
        assertEquals(7, initialLargerMain(observation(display(0, 100_000, 100_000), display(7, 100_001, 100_000)), 0))
    }
}
