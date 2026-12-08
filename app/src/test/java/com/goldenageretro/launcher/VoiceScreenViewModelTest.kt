/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [VoiceScreenViewModel] lifecycle, scope, and restore transitions. */
class VoiceScreenViewModelTest {
    @Test fun onStoppedClearsTransientCaptureAndIncrementsRestoringEpoch() {
        val vm = VoiceScreenViewModel(initialVoiceOn = true)
        vm.setHolding(true)
        vm.setLaunchMessage("Could not start game")
        val beforeEpoch = vm.current.restoring

        vm.onStopped()

        assertFalse(vm.current.holding)
        assertNull(vm.current.playWith)
        assertEquals(beforeEpoch + 1, vm.current.restoring)
    }

    @Test fun disconnectMicrophoneEndsHoldAndRevokesChoice() {
        val vm = VoiceScreenViewModel(initialVoiceOn = true)
        vm.setHolding(true)
        vm.beginChoice(session = 7L, shown = null)

        vm.disconnectMicrophone()

        assertFalse(vm.current.holding)
        assertNull(vm.current.choice.captured)
    }

    @Test fun onScopeChangedClearsOutcomePlayWithAndLaunchMessage() {
        val vm = VoiceScreenViewModel()
        vm.setHolding(true)
        vm.setLaunchMessage("No route")
        vm.publishSearch(emptyList(), VoiceOutcome.NoLibrary)
        val beforeEpoch = vm.current.restoring

        vm.onScopeChanged()

        assertFalse(vm.current.holding)
        assertNull(vm.current.outcome)
        assertNull(vm.current.playWith)
        assertNull(vm.current.launchMessage)
        assertEquals(beforeEpoch + 1, vm.current.restoring)
    }

    @Test fun publishSearchClearsLaunchMessageOnlyWhenOutcomeChanges() {
        val vm = VoiceScreenViewModel()
        val first = VoiceOutcome.NoLibrary
        vm.publishSearch(emptyList(), first)
        vm.setLaunchMessage("Check emulator")

        // Same outcome keeps launchMessage; different outcome clears it.
        vm.publishSearch(emptyList(), first)
        assertEquals("Check emulator", vm.current.launchMessage)

        vm.publishSearch(emptyList(), VoiceOutcome.Unavailable)
        assertNull(vm.current.launchMessage)
    }

    @Test fun onRestoreAppliedRecordsOriginAndResetsTransientState() {
        val vm = VoiceScreenViewModel()
        vm.setHolding(true)
        vm.setLaunchMessage("Error")
        val origin = LocalReturn(
            page = "voice", section = "", query = "sonic", heard = true, scope = LocalSearchScope.GAMES,
        )

        vm.onRestoreApplied(origin)

        assertFalse(vm.current.holding)
        assertNull(vm.current.outcome)
        assertNull(vm.current.launchMessage)
        assertEquals(origin, vm.current.restoreTaken)
        assertTrue(vm.current.restoring >= 1)
    }
}
