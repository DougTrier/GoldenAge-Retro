/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spin exclusion, admission, cancellation and ownership (INV-907–909). */
class RandomRecheck907Test {
    private fun games(count: Int, system: String = "nes", from: Int = 0) = (from until from + count).map {
        ReelGame("6f1c2a52-0000-4000-8000-%012d".format(9070 + it), "Game $it", system, 1)
    }


    @Test fun reEnablingAnExcludedSystemDoesNotChangeManualChoices() = runBlocking {
        val pool = games(10, "super-nintendo") + games(1, "nes", from = 100)
        val machine = SlotMachine(pool, genreOf = { null }, random = Random(1))
        machine.off = setOf("nes")
        machine.excluded = setOf("super-nintendo")
        assertEquals(SpinResult.AllExcluded, machine.pull().also { machine.settle(it!!) })

        machine.excluded = emptySet()
        assertEquals("super-nintendo", (machine.pull() as SpinResult.Landed).game.platformId)
        assertEquals(setOf("nes"), machine.off)
    }

    @Test fun onePullIsAdmittedAtATimeOnThePressingThread() = runBlocking {
        val machine = SlotMachine(games(3), genreOf = { null }, random = Random(2))
        assertTrue(machine.claim())
        assertFalse("a second press while the first turns is refused", machine.claim())
        val shown = machine.pull(claimed = true)
        assertTrue(shown is SpinResult.Landed)
        machine.settle(shown!!)
        assertTrue(machine.claim())
    }


    @Test fun aCancelledSelectionReleasesThePullAndKeepsThePreviousLanding() = runBlocking {
        var cancel = false
        val machine = SlotMachine(games(2), genreOf = {
            if (cancel) throw CancellationException("test cancelled selection")
            null
        }, random = Random(3))
        val first = (machine.pull() as SpinResult.Landed).also(machine::settle)
        cancel = true
        try {
            machine.pull()
            error("expected cancellation")
        } catch (_: CancellationException) {
            assertFalse(machine.spinning)
            assertEquals(first, machine.result)
        }
        cancel = false
        assertTrue(machine.pull() is SpinResult.Landed)
    }

    @Test fun aCancelledAnimationRestoresThePreviouslySettledGame() = runBlocking {
        val machine = SlotMachine(games(2), genreOf = { null }, random = Random(4))
        val first = (machine.pull() as SpinResult.Landed).also(machine::settle)
        assertTrue(machine.pull() is SpinResult.Landed)
        assertNull(machine.playable())
        machine.cancelSpin()
        assertEquals(first.game, machine.playable())
        assertTrue(machine.claim())
    }

    @Test fun ownershipOnceLostStaysLost() {
        var current = true
        val owns = stickyOwnership { current }
        assertTrue(owns())
        current = false
        assertFalse(owns())
        current = true
        assertFalse("closing Systems or coming back never revives an older press", owns())
    }
}
