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
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869: the Random game panel's state and the decisions both cabinet layouts share. */
class RandomGamePanelStateTest {
    private val pool = listOf(
        ReelGame("6f1c2a52-0000-4000-8000-000000000001", "Kirby Super Star (USA).sfc", "super-nintendo", 1),
        ReelGame("6f1c2a52-0000-4000-8000-000000000002", "Sonic the Hedgehog (USA).md", "mega-drive", 1),
    )

    private fun census(games: List<ReelGame>) = LibraryCensus(games, emptyMap(), 0)

    private fun machine(games: List<ReelGame>) = SlotMachine(games, genreOf = { null }, random = Random(5))

    private fun sheet(): SlotPlayWith {
        val absent = LaunchPreference(null, null, null, 0)
        val snapshot = LaunchChoiceSnapshot(UUID(1, 1), 1, pool[0].id, "super-nintendo", UUID(2, 2), 1, absent, absent)
        return SlotPlayWith(pool[0], RouteChoices(snapshot, emptyList(), RouteChoiceReason.Unchosen))
    }

    @Test
    fun theNoticeFollowsTheReadAndTheLastResult() {
        val state = RandomGamePanelState()
        assertEquals(R.string.reel_reading, state.notice)
        state.ready(census(emptyList()), machine(emptyList()))
        assertEquals(R.string.reel_empty, state.notice)
        val slot = machine(pool)
        state.ready(census(pool), slot)
        assertNull("a read library with no result says nothing", state.notice)
        slot.settle(SpinResult.AllExcluded)
        assertEquals(R.string.reel_all_excluded, state.notice)
        slot.settle(SpinResult.AllOff)
        assertEquals(R.string.reel_all_off, state.notice)
        slot.settle(SpinResult.Landed(pool[0], R.string.reel_gen_16bit, null))
        assertNull("a landed game needs no notice", state.notice)
    }

    @Test
    fun theSystemsCountIsOnlyTheSystemsOnTheReels() {
        val state = RandomGamePanelState()
        assertNull("unknown until the library is read", state.systemsOn(emptySet()))
        val counts = pool.associate { it.platformId to SystemCount(1, 0) } + ("gameboy-advance" to SystemCount(0, 1))
        state.ready(LibraryCensus(pool, counts, 0), machine(pool))
        state.exclusions = mapOf("gameboy-advance" to PlatformLaunchProblem.NoRoute)
        assertEquals(2, state.systemsOn(emptySet()))
        assertEquals(1, state.systemsOn(setOf("mega-drive")))
        state.exclusions = emptyMap()
        assertEquals("re-enable affects only the excluded platform", 2, state.systemsOn(setOf("mega-drive")))
    }

    @Test
    fun aPullWaitsForTheLibraryAndTheSwitches() {
        val state = RandomGamePanelState()
        assertSame(SpinGate.NotReady, state.spinGate(switchesRead = true))
        val slot = machine(pool)
        state.ready(census(pool), slot)
        assertSame("the switches still being read", SpinGate.NotReady, state.spinGate(switchesRead = null))
        assertEquals(SpinGate.Go(slot), state.spinGate(switchesRead = true))
        val unreadable = state.spinGate(switchesRead = false)
        assertEquals("unreadable switches leave every system on", SpinGate.Go(slot), unreadable)
    }

    @Test
    fun aPullWhileTurningOrWithNoGamesOnlyBounces() = runBlocking {
        val state = RandomGamePanelState()
        state.ready(census(emptyList()), machine(emptyList()))
        assertSame(SpinGate.Bounce, state.spinGate(switchesRead = true))
        val slot = machine(pool)
        state.ready(census(pool), slot)
        val shown = slot.pull()
        assertTrue(slot.spinning)
        assertSame("the reels are turning", SpinGate.Bounce, state.spinGate(switchesRead = true))
        slot.settle(requireNotNull(shown))
        assertEquals(SpinGate.Go(slot), state.spinGate(switchesRead = true))
    }

    @Test
    fun theChooserClosesOnlyForTheSheetStillOpen() {
        val state = RandomGamePanelState()
        state.status = "No emulator for Super Nintendo"
        val first = sheet()
        state.showPlayWith(first)
        assertSame(first, state.playWith)
        assertNull("opening the chooser clears the last message", state.status)
        assertFalse("a launch from another sheet closes nothing", state.finishPlayWith(sheet()))
        assertSame(first, state.playWith)
        assertTrue(state.finishPlayWith(first))
        assertNull(state.playWith)
        assertFalse("finished once only", state.finishPlayWith(first))
    }

    @Test
    fun closingTheChooserStopsItsLaunch() {
        val state = RandomGamePanelState()
        val open = sheet()
        val launch = Job()
        open.job = launch
        state.showPlayWith(open)
        state.closePlayWith()
        assertNull(state.playWith)
        assertTrue("its launch is cancelled", launch.isCancelled)
    }
}
