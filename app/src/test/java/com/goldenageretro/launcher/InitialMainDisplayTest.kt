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

    @Test fun confirmedSetupMovesOnlyTheLibraryAndSupportsEitherSource() {
        val one = display(0, 800, 600).copy(name = Observed.Known("one"))
        val two = display(7, 800, 600).copy(name = Observed.Known("two"))
        val screens = observation(two, one)
        val labels = mapOf(Label.One to DisplaySignature.of(one), Label.Two to DisplaySignature.of(two))
        val top = ArrangementChoices.build(labels, LayoutChoice.TwoOnTop, libraryOn = Label.Two)
        val single = ArrangementChoices.build(labels, LayoutChoice.OneScreen)
        assertEquals(7, setupLibraryDisplay(screens, 0, top))
        assertNull(setupLibraryDisplay(screens, 7, top))
        assertEquals(0, setupLibraryDisplay(screens, 7, single))
        assertNull(setupLibraryDisplay(screens, 0, single))
        assertNull(setupLibraryDisplay(screens, 9, top))
        assertTrue(sameSetupScreens(screens) { observation(one, two) })
    }

    @Test fun aReturningLibraryPanelCannotBecomeTheDeckWhileMainIsOnTheFallback() {
        val bottom = display(0, 640, 480).copy(name = Observed.Known("bottom"))
        val top = display(2, 640, 480).copy(name = Observed.Known("top"))
        val labels = mapOf(Label.One to DisplaySignature.of(bottom), Label.Two to DisplaySignature.of(top))
        val saved = ArrangementChoices.build(labels, LayoutChoice.TwoOnTop, libraryOn = Label.Two)
        val returned = observation(top.copy(sessionId = 9), bottom)
        assertEquals(CompanionUse.Local, companionUse(returned, 0, 9, saved))
        assertEquals(9, setupLibraryDisplay(returned, 0, saved))
        assertEquals(CompanionUse.Deck, companionUse(returned, 9, 0, saved))
        val split = ArrangementChoices.build(labels, LayoutChoice.TwoOnTop, gamesOn = Label.One, libraryOn = Label.Two)
        assertEquals(CompanionUse.Local, companionUse(returned, 0, 9, split))
        assertEquals(CompanionUse.Games, companionUse(returned, 9, 0, split))
    }

    @Test fun unresolvedAndSingleScreenChoicesStayLocalWhileAnUnsavedPairCanStillOfferSetup() {
        val one = display(0, 640, 480).copy(name = Observed.Known("one"))
        val two = display(2, 640, 480).copy(name = Observed.Known("two"))
        val labels = mapOf(Label.One to DisplaySignature.of(one), Label.Two to DisplaySignature.of(two))
        val single = ArrangementChoices.build(labels, LayoutChoice.OneScreen)
        val saved = ArrangementChoices.build(labels, LayoutChoice.OneOnTop, libraryOn = Label.One)
        assertEquals(CompanionUse.Deck, companionUse(observation(one, two), 0, 2, null))
        assertEquals(CompanionUse.Local, companionUse(observation(one, two), 0, 2, single))
        val ambiguous = observation(one, two.copy(name = one.name))
        assertEquals(CompanionUse.Local, companionUse(ambiguous, 0, 2, saved))
    }

    @Test fun changedUnavailableAndIndistinguishablePairsCannotReuseConsent() {
        val one = display(0, 800, 600).copy(name = Observed.Known("one"))
        val two = display(7, 800, 600).copy(name = Observed.Known("two"))
        val screens = observation(one, two)
        val labels = mapOf(Label.One to DisplaySignature.of(one), Label.Two to DisplaySignature.of(two))
        val saved = ArrangementChoices.build(labels, LayoutChoice.TwoOnTop, libraryOn = Label.Two)
        val changed = listOf(
            observation(one), observation(one, two.copy(state = Observed.Known(DisplayState.Doze))),
            observation(one, two.copy(name = one.name)), observation(one, two.copy(name = Observed.Known("new"))),
            observation(one, two, two.copy(sessionId = 8)), screens.copy(displayOverflow = 1),
        )
        for (next in changed) {
            assertFalse(sameSetupScreens(screens) { next })
            assertNull(setupLibraryDisplay(next, 0, saved))
        }
        assertFalse(sameSetupScreens(screens) { observation(one, two.copy(sessionId = 8)) })
        assertFalse(sameSetupScreens(screens) { throw SecurityException() })
    }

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
