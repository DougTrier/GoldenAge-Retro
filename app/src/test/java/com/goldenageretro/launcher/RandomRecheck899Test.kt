/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import com.goldenageretro.launcher.launch.platformLaunchProblem
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Current exclusion state and platform-wide Play evidence (INV-889, INV-899, INV-900). */
class RandomRecheck899Test {
    private fun games(count: Int, system: String = "nes", from: Int = 0) =
        (from until from + count).map {
            ReelGame("6f1c2a52-0000-4000-8000-%012d".format(8990 + it), "Game $it", system, 1)
        }


    @Test fun anAcceptedPlatformExclusionAppearsWithoutChangingTheLandedGame() = runBlocking {
        val pool = games(7)
        val machine = SlotMachine(pool, genreOf = { null }, random = Random(1))
        val state = RandomGamePanelState()
        state.ready(LibraryCensus(pool, mapOf("nes" to SystemCount(7, 0)), 0), machine)
        val landed = (machine.pull() as SpinResult.Landed).also(machine::settle)
        assertEquals(ReelStatus.OnReels, state.statuses["nes"])

        state.exclusions = mapOf("nes" to PlatformLaunchProblem.CoreMissing)
        assertEquals(ReelStatus.CoreMissing, state.statuses["nes"])
        assertEquals(0, state.systemsOn(emptySet()))
        assertEquals(landed, state.landed())

        state.exclusions = emptyMap()
        assertEquals(ReelStatus.OnReels, state.statuses["nes"])
        assertEquals(1, state.systemsOn(emptySet()))
    }

    @Test fun onlyConfirmedLackOfAPlatformRouteProducesAnExclusion() {
        fun problem(usable: Boolean = false, unresolved: Boolean = false, coreMissing: Boolean = false,
            declared: Boolean = true): PlatformLaunchProblem? =
            platformLaunchProblem(usable, unresolved, coreMissing, declared)

        assertEquals(PlatformLaunchProblem.NoEmulator, problem())
        assertEquals(PlatformLaunchProblem.CoreMissing, problem(coreMissing = true))
        assertEquals(PlatformLaunchProblem.NoRoute, problem(declared = false))
        assertNull("a route that could play another game protects the platform", problem(usable = true, coreMissing = true))
        assertNull("an installed entry point we could not check protects the platform", problem(unresolved = true))
        assertNull("unknown core access wins over another known missing core", problem(unresolved = true, coreMissing = true))
    }

    @Test fun savedExclusionsRestoreExactReasonsAndUnreadableDataIsRejected() {
        val text = "nes\tCoreMissing\nsuper-nintendo\tNoEmulator\npsp\tNoRoute"
        assertEquals(mapOf("nes" to PlatformLaunchProblem.CoreMissing, "super-nintendo" to PlatformLaunchProblem.NoEmulator,
            "psp" to PlatformLaunchProblem.NoRoute), ReelExclusions.decode(text))
        assertEquals(emptyMap<String, PlatformLaunchProblem>(), ReelExclusions.decode(""))
        for (bad in listOf("nes", "../nes\tCoreMissing", "nes\tCoreUnknown", "nes\tNoEmulator\nnes\tCoreMissing",
            "nes\tNoRoute\npsp\t")) {
            assertNull(bad, ReelExclusions.decode(bad))
        }
    }

    @Test fun aSpinReadsOnlyTheSelectedGamesGenreEvenWithManyExcludedSystems() = runBlocking {
        val asked = mutableListOf<String>()
        val systems = (0 until 10).map { "system-$it" }
        val pool = systems.flatMapIndexed { index, system -> games(12, system, from = index * 100) } +
            games(12, "nes", from = 2_000)
        val machine = SlotMachine(pool, genreOf = { asked += it.id; null }, random = Random(3))
        machine.excluded = systems.toSet()
        val shown = machine.pull() as SpinResult.Landed
        assertEquals("nes", shown.game.platformId)
        assertEquals(listOf(shown.game.id), asked)
    }

    @Test fun aSpinBegunOrTheSystemsPanelRetiresAnOlderPlayAtOnce() = runBlocking {
        val pool = games(3)
        val state = RandomGamePanelState()
        val machine = SlotMachine(pool, genreOf = { null }, random = Random(4))
        state.ready(LibraryCensus(pool, emptyMap(), 0), machine)
        val landed = machine.pull() as SpinResult.Landed
        machine.settle(landed)
        val at = state.playTurn
        assertTrue(state.owns(landed, at))
        state.systemsOpen = true
        assertFalse("the Systems panel open retires it", state.owns(landed, at))
        state.systemsOpen = false
        state.spinBegun()
        assertFalse("a spin begun retires it before its pull starts", state.owns(landed, at))
    }
    @Test fun systemsAndForegroundLossRetirePlayEvenWhenNeitherWasPolledWhileAway() = runBlocking {
        val pool = games(1)
        val state = RandomGamePanelState()
        val slot = SlotMachine(pool, genreOf = { null })
        state.ready(LibraryCensus(pool, mapOf("nes" to SystemCount(1, 0)), 0), slot)
        val picked = requireNotNull(slot.pull()) as SpinResult.Landed
        slot.settle(picked)
        val beforeSystems = state.playTurn
        state.systemsOpen = true
        state.systemsOpen = false
        assertFalse(state.owns(picked, beforeSystems))
        val beforePause = state.playTurn
        state.retirePlay()
        assertFalse(state.owns(picked, beforePause))
        assertTrue(state.owns(picked, state.playTurn))
    }

    @Test fun reenableClearsAnOldNoSelectionNoticeWhileKeepingLandedResults() = runBlocking {
        val pool = games(1)
        val slot = SlotMachine(pool, genreOf = { null })
        slot.excluded = setOf("nes")
        slot.settle(requireNotNull(slot.pull()))
        assertEquals(SpinResult.AllExcluded, slot.result)
        slot.excluded = emptySet()
        slot.clearExhaustedSelection()
        assertNull(slot.result)
        val selected = requireNotNull(slot.pull())
        slot.settle(selected)
        slot.clearExhaustedSelection()
        assertEquals(selected, slot.result)
    }
}
