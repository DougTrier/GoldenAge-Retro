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

/** Pure JVM unit tests for [RandomGameViewModel] exclusion readiness and write tracking. */
class RandomGameViewModelTest {
    @Test fun spinRequiresExclusionsLoadedAndZeroPendingWrites() {
        val vm = RandomGameViewModel()
        assertFalse(vm.current.canSpinExclusions)

        vm.onExclusionsLoaded(readable = true)
        assertTrue(vm.current.exclusionsReady)
        assertFalse(vm.current.exclusionsWarning)
        assertTrue(vm.current.canSpinExclusions)

        vm.beginExclusionWrite()
        assertEquals(1, vm.current.pendingExclusionWrites)
        assertFalse(vm.current.canSpinExclusions)

        vm.finishExclusionWrite(saved = false)
        assertEquals(0, vm.current.pendingExclusionWrites)
        assertTrue(vm.current.exclusionsWarning)
        assertTrue(vm.current.canSpinExclusions)

        // Extra finish clamps cleanly at zero rather than going negative.
        vm.finishExclusionWrite(saved = true)
        assertEquals(0, vm.current.pendingExclusionWrites)
        assertFalse(vm.current.exclusionsWarning)
    }

    @Test fun recheckExclusionsIncrementsAttemptAndSpinClearsRecovery() {
        val vm = RandomGameViewModel()
        assertEquals(0, vm.current.exclusionsAttempt)
        vm.recheckExclusions()
        assertEquals(1, vm.current.exclusionsAttempt)

        val game = ReelGame(
            id = "g1", title = "Chrono Trigger", platformId = "snes", identityLinkRevision = 1L, preview = null,
        )
        vm.showRecovery(game)
        assertEquals(game, vm.current.recovery)

        vm.onSpinBegun()
        assertNull(vm.current.recovery)
    }
}
