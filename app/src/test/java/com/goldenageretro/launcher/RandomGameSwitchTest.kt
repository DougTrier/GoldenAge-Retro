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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The user's switch is independent of a platform's temporary exclusion (INV-585, INV-907). */
class RandomGameSwitchTest {
    private fun library(vararg systems: String): List<ReelGame> {
        var n = 0
        return systems.flatMap { system ->
            (0 until 6).map { ReelGame("6f1c2a52-0000-4000-8000-%012d".format(n++), "Game $n", system, 1) }
        }
    }

    /** Forced red: a switched-off system is never dealt, through every round, and switching it back on returns it. */
    @Test fun aSwitchedOffSystemIsNeverDealt() = runBlocking {
        for (seed in 1..20) {
            val machine = SlotMachine(library("nintendo-3ds", "switch", "nes", "gamecube"), genreOf = { null },
                random = Random(seed))
            machine.off = setOf("nintendo-3ds", "switch")
            val landed = (1..40).map { machine.settle(machine.pull()!!); machine.playable()!!.platformId }
            assertEquals("only the systems left on (seed $seed)", setOf("nes", "gamecube"), landed.toSet())
            machine.off = emptySet()
            val again = (1..8).map { machine.settle(machine.pull()!!); machine.playable()!!.platformId }
            assertEquals("all four come back (seed $seed)", 4, again.toSet().size)
        }
    }


    @Test fun manualOffAndTemporaryExclusionHaveDifferentTerminalResults() = runBlocking {
        val machine = SlotMachine(library("nes", "switch", "gamecube"), genreOf = { null })
        machine.off = setOf("nes", "switch")
        machine.excluded = setOf("gamecube")
        assertEquals(SpinResult.AllExcluded, machine.pull())
        machine.settle(SpinResult.AllExcluded)
        assertEquals(null, machine.playable())

        machine.off = setOf("nes", "switch", "gamecube")
        assertEquals(SpinResult.AllOff, machine.pull().also { machine.settle(it!!) })
        machine.excluded = emptySet()
        assertEquals("clearing the exclusion does not turn a manual switch on", SpinResult.AllOff, machine.pull())
    }

    /** A manual switch does not hide the confirmed reason for a temporary exclusion. */
    @Test fun thePanelShowsTheSwitchOnlyWhereItDecides() {
        val statuses = mapOf("nes" to ReelStatus.OnReels, "switch" to ReelStatus.NoEmulator, "wii" to ReelStatus.OnReels,
            "xbox" to ReelStatus.CoreMissing)
        val shown = shown(statuses, setOf("nes", "switch", "xbox"))
        assertEquals(mapOf("nes" to ReelStatus.SwitchedOff, "switch" to ReelStatus.NoEmulator, "wii" to ReelStatus.OnReels,
            "xbox" to ReelStatus.CoreMissing), shown)
        assertEquals(statuses, shown(statuses, emptySet()))
        assertEquals("the glass counts only systems on the reels", 1, shown.values.count { it == ReelStatus.OnReels })
    }

    /** Every failure has the person's words, and an uncertain outcome never says it was not kept. */
    @Test fun everyFailureHasWords() {
        com.goldenageretro.persistence.ReelSystemsFailure.entries.forEach { assertTrue(switchFailure(it) != 0) }
        assertEquals(R.string.reels_failed_unknown, switchFailure(com.goldenageretro.persistence.ReelSystemsFailure.Unknown))
        assertEquals(R.string.reels_failed_unknown, switchFailure(null))
    }
}
